//! Keep packaging available to developers on a single host. Only the final
//! verification job may combine packages and test evidence across hosts.
use super::*;
use std::collections::BTreeMap;

const LOCKS: &[&str] = &[
    "Cargo.lock",
    "rust-toolchain.toml",
    "global.json",
    "platforms/android/app/gradle.lockfile",
    "platforms/windows/App/packages.lock.json",
    "platforms/windows/Tests/packages.lock.json",
    "tests/bindings/kotlin/gradle.lockfile",
];
const PRODUCTS: &[(&str, &str)] = &[
    ("android", "app-release-unsigned.apk"),
    ("windows", "BiliMusic-x64-unsigned.msix"),
    ("ios", "BiliMusic-ios-unsigned.zip"),
    ("macos", "BiliMusic-macos-unsigned.zip"),
];

fn digest(path: &str) -> Result<String> {
    let mut file = fs::File::open(path).with_context(|| format!("missing file {path}"))?;
    ensure!(file.metadata()?.len() > 0, "empty file {path}");
    let mut sha = Sha256::new();
    std::io::copy(&mut file, &mut sha)?;
    Ok(format!("{:x}", sha.finalize()))
}

fn locks() -> Result<Value> {
    let mut locks = BTreeMap::new();
    for &file in LOCKS {
        locks.insert(file, digest(file)?);
    }
    Ok(json!(locks))
}

pub fn sdk_versions() -> Value {
    let mut sdk = BTreeMap::new();
    if let Some(home) = env::var_os("ANDROID_HOME").map(PathBuf::from) {
        for (key, dir) in [
            ("androidPlatform", home.join("platforms/android-35")),
            ("androidBuildTools", home.join("build-tools/35.0.0")),
            (
                "androidNdk",
                native::ndk()
                    .ok()
                    .and_then(|p| p.ancestors().nth(5).map(Path::to_path_buf))
                    .unwrap_or_else(|| home.join("ndk/27.2.12479018")),
            ),
        ] {
            if let Ok(text) = fs::read_to_string(dir.join("source.properties")) {
                let wanted = [
                    "AndroidVersion.ApiLevel",
                    "Pkg.Revision",
                    "Platform.Version",
                ];
                let properties = text
                    .lines()
                    .filter_map(|s| s.split_once('='))
                    .filter(|(k, _)| wanted.contains(&k.trim()))
                    .map(|(k, v)| (k.trim(), v.trim()))
                    .collect::<BTreeMap<_, _>>();
                sdk.insert(key, json!(properties));
            }
        }
    }
    if cfg!(target_os = "macos") {
        for key in ["iphoneos", "iphonesimulator", "macosx"] {
            if let Ok(v) = capture(Command::new("xcrun").args(["--sdk", key, "--show-sdk-version"]))
            {
                sdk.insert(key, json!(v.trim()));
            }
        }
    }
    if let Some(home) = env::var_os("ProgramFiles(x86)") {
        let mut versions = vec![];
        if let Ok(dirs) = fs::read_dir(Path::new(&home).join("Windows Kits/10/bin")) {
            for d in dirs.flatten() {
                if d.path().join("x64/makeappx.exe").is_file() {
                    versions.push(d.file_name().to_string_lossy().to_string());
                }
            }
        }
        versions.sort();
        sdk.insert("windowsKits", json!(versions));
    }
    json!(sdk)
}

fn report(key: &str) -> Result<Value> {
    let path = format!("build/reports/{key}.json");
    let data = fs::read(&path).with_context(|| format!("missing {path}"))?;
    Ok(serde_json::from_slice(&data)?)
}

pub fn bindings() -> Result<()> {
    let source = fingerprint()?;
    let revision_id = revision()?;
    let path = "build/reports/bindings.json";
    write_json(
        path,
        &json!({"ok":false,"source":source,"revision":revision_id}),
    )?;
    test_bindings()?;
    ensure!(
        source == fingerprint()? && revision_id == revision()?,
        "binding sources changed under test"
    );
    write_json(
        path,
        &json!({"ok":true,"source":source,"revision":revision_id,
        "languages":["swift","kotlin","csharp"],"toolchains":doctor()}),
    )
}

pub fn begin(platform: &str) -> Result<(String, String)> {
    let path = format!("build/packages/{platform}/manifest.json");
    if Path::new(&path).is_file() {
        fs::remove_file(&path)?;
    }
    Ok((revision()?, fingerprint()?))
}

pub fn finish(platform: &str, start: (String, String)) -> Result<()> {
    let (rev, source) = start;
    let &(_, name) = PRODUCTS
        .iter()
        .find(|(p, _)| *p == platform)
        .context("no package target")?;
    let path = format!("build/packages/{platform}/{name}");
    let checksum = digest(&path)?;
    let run = report(platform).ok().filter(|r| {
        r["revision"] == rev
            && r["source"] == source
            && r["runner"] == platform
            && r["state"] == "completed"
    });
    let state = match run {
        Some(r) if r["ok"] == true => "passed",
        Some(_) => "failed",
        None => "unverified",
    };
    let tools = doctor();
    ensure!(
        rev == revision()? && source == fingerprint()?,
        "{platform}: source changed during build"
    );
    write_json(
        &format!("build/packages/{platform}/manifest.json"),
        &json!({
            "platform":platform,"configuration":"Release","signed":false,
            "revision":rev,"source":source,"toolchains":tools,"locks":locks()?,
            "testAtBuild":state,"sha256":{(name):checksum},
        }),
    )
}

fn validate_product(
    manifest: &Value,
    platform: &str,
    name: &str,
    rev: &str,
    source: &str,
    locks: &Value,
    hash: &str,
) -> Result<()> {
    ensure!(
        manifest["platform"] == platform
            && manifest["configuration"] == "Release"
            && manifest["revision"] == rev
            && manifest["source"] == source
            && &manifest["locks"] == locks
            && manifest["sha256"][name] == hash
            && manifest["toolchains"]["tools"]["rustc"].is_string()
            && manifest["toolchains"]["sdks"]
                .as_object()
                .is_some_and(|v| !v.is_empty()),
        "{platform}: product checksum, build identity or SDK record does not match"
    );
    Ok(())
}

pub fn verify() -> Result<Value> {
    let output = "build/reports/release.json";
    write_json(output, &json!({"ok":false}))?;
    let parity = parity::report(true)?;
    ensure!(
        parity["complete"] == true,
        "package verification requires full platform parity"
    );
    let rev = revision()?;
    let source = fingerprint()?;
    let locks = locks()?;
    let mut manifests = BTreeMap::new();
    let mut tests = BTreeMap::new();
    for key in [
        "core",
        "contracts",
        "bindings",
        "performance",
        "android-host",
        "android",
        "ios",
        "ipados",
        "macos",
        "windows",
    ] {
        let r = report(key)?;
        ensure!(
            r["ok"] == true && r["source"] == source && r["revision"] == rev,
            "missing or stale {key} test evidence"
        );
        tests.insert(key, r);
    }
    for &(platform, name) in PRODUCTS {
        let path = format!("build/packages/{platform}");
        let manifest: Value = serde_json::from_slice(&fs::read(format!("{path}/manifest.json"))?)?;
        let hash = digest(&format!("{path}/{name}"))?;
        validate_product(&manifest, platform, name, &rev, &source, &locks, &hash)?;
        manifests.insert(platform, manifest);
    }
    let data = json!({"ok":true,"revision":rev,"source":source,"packages":manifests,
        "checks":tests,"parity":parity,"locks":locks});
    write_json(output, &data)?;
    Ok(json!({"ok":true,"revision":rev,"report":output,"packages":manifests.len()}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_wrong_package_or_checkout() {
        let m = json!({"platform":"android","configuration":"Release","revision":"rev",
            "source":"src","locks":{},"sha256":{"app.apk":"hash"},
            "toolchains":{"tools":{"rustc":"1.93.1"},"sdks":{"androidPlatform":35}}});
        let check = |source, hash| {
            validate_product(&m, "android", "app.apk", "rev", source, &json!({}), hash)
        };
        assert!(check("src", "hash").is_ok());
        assert!(check("stale", "hash").is_err());
        assert!(check("src", "tampered").is_err());
    }
}
