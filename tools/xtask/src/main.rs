//! Reproducible, host-aware entry points for local work and CI.
mod boundary;
mod design;
mod icons;
mod native;
mod parity;
mod release;
mod schema;

use anyhow::{bail, ensure, Context, Result};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    env, fs,
    path::{Path, PathBuf},
    process::{Command, ExitCode, Stdio},
};

fn run(cmd: &mut Command) -> Result<()> {
    eprintln!("> {cmd:?}");
    let status = cmd
        .stdout(Stdio::from(std::io::stderr()))
        .status()
        .with_context(|| format!("start {cmd:?}"))?;
    ensure!(status.success(), "{cmd:?} returned {status}");
    Ok(())
}
fn capture(cmd: &mut Command) -> Result<String> {
    let output = cmd.output().with_context(|| format!("start {cmd:?}"))?;
    let text = String::from_utf8_lossy(&output.stdout).to_string();
    ensure!(
        output.status.success(),
        "{cmd:?} failed: {text}\n{}",
        String::from_utf8_lossy(&output.stderr)
    );
    Ok(text)
}
fn cargo() -> Command {
    Command::new(env::var_os("CARGO").unwrap_or_else(|| "cargo".into()))
}
fn exe(name: &str) -> String {
    format!("{name}{}", env::consts::EXE_SUFFIX)
}
fn gradle() -> Command {
    Command::new(if cfg!(windows) {
        "gradle.bat"
    } else {
        "gradle"
    })
}
fn target_dir() -> PathBuf {
    env::var_os("CARGO_TARGET_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("target"))
}
fn write_json(path: &str, value: &Value) -> Result<()> {
    let path = Path::new(path);
    fs::create_dir_all(path.parent().unwrap())?;
    fs::write(path, serde_json::to_string_pretty(value)? + "\n")?;
    Ok(())
}
fn fingerprint() -> Result<String> {
    // Include uncommitted source edits, ignore build products. Use repository-relative,
    // LF-normalized text to allow merging native reports across runner OSes.
    let files = capture(Command::new("git").args([
        "ls-files",
        "-z",
        "--cached",
        "--others",
        "--exclude-standard",
    ]))?;
    let mut names: Vec<_> = files.split_terminator('\0').collect();
    names.sort_unstable();
    let mut hash = Sha256::new();
    for name in names {
        if !Path::new(name).is_file() {
            continue;
        }
        hash.update(name);
        hash.update([0]);
        let data = fs::read(name)?;
        if let Ok(s) = std::str::from_utf8(&data) {
            hash.update(s.replace("\r\n", "\n"));
        } else {
            hash.update(data);
        }
        hash.update([0]);
    }
    Ok(format!("{:x}", hash.finalize()))
}
fn revision() -> Result<String> {
    Ok(capture(Command::new("git").args(["rev-parse", "HEAD"]))?
        .trim()
        .to_owned())
}
fn doctor() -> Value {
    let mut tools = serde_json::Map::new();
    for (key, args) in [
        ("rustc", vec!["--version"]),
        ("cargo", vec!["--version"]),
        ("java", vec!["-version"]),
        ("gradle", vec!["-v"]),
        ("dotnet", vec!["--version"]),
        ("swift", vec!["--version"]),
        ("adb", vec!["version"]),
        ("xcodegen", vec!["--version"]),
        ("xcodebuild", vec!["-version"]),
    ] {
        let mut cmd = if key == "gradle" {
            gradle()
        } else {
            Command::new(key)
        };
        let version = cmd
            .args(args)
            .output()
            .ok()
            .filter(|o| o.status.success())
            .and_then(|o| {
                let text = format!(
                    "{}\n{}",
                    String::from_utf8_lossy(&o.stdout),
                    String::from_utf8_lossy(&o.stderr)
                );
                text.lines()
                    .find(|s| !s.is_empty() && (key != "gradle" || s.starts_with("Gradle ")))
                    .map(ToOwned::to_owned)
            });
        tools.insert(key.into(), json!(version));
    }
    json!({"host":env::consts::OS,"tools":tools,"sdks":release::sdk_versions(),"androidSdk":env::var_os("ANDROID_HOME").is_some(),"androidNdk":native::ndk().is_ok(),
        "rustTargets":capture(Command::new("rustup").args(["target","list","--installed"])).unwrap_or_default().lines().collect::<Vec<_>>()})
}

fn bindings() -> Result<()> {
    // Building the entire workspace here may try to relink the currently
    // running xtask executable. Windows holds an exclusive lock on it.
    run(cargo().args([
        "build",
        "--locked",
        "-p",
        "bilimusic-core",
        "-p",
        "bm-bindgen",
    ]))?;
    let debug = target_dir().join("debug");
    let library = debug.join(format!(
        "{}bilimusic_core{}",
        env::consts::DLL_PREFIX,
        env::consts::DLL_SUFFIX
    ));
    for lang in ["kotlin", "swift", "jvm"] {
        let mut cmd = Command::new(debug.join(exe("bm-bindgen")));
        cmd.arg("generate")
            .arg(&library)
            .args([
                "--no-format",
                "--language",
                if lang == "jvm" { "kotlin" } else { lang },
                "--out-dir",
            ])
            .arg(format!("build/bindings/{lang}"));
        if lang == "jvm" {
            cmd.args(["--config", "bindings/uniffi/jvm.toml"]);
        }
        run(&mut cmd)?;
    }
    schema::generate()?;
    Ok(())
}
fn test_bindings() -> Result<()> {
    bindings()?;
    // The three consumers use the same offline transport and synthetic songs.
    // Generate the ABI from the production core before linking the test library.
    run(cargo().args([
        "build",
        "--locked",
        "-p",
        "bilimusic-core",
        "--features",
        "test-transport",
    ]))?;
    let debug = fs::canonicalize(target_dir().join("debug"))?;
    let swift = Path::new("build/bindings/swift");
    let mut compiler = Command::new("swiftc");
    // The Swift 6.2 Linux Observation shared object references an internal
    // runtime symbol. The matching static Swift runtime exports it. Rust
    // remains a dynamically loaded library on every host.
    if cfg!(target_os = "linux") {
        compiler.arg("-static-stdlib");
    }
    run(compiler
        .arg("-Xcc")
        .arg(format!(
            "-fmodule-map-file={}",
            swift.join("BiliMusicCoreFFI.modulemap").display()
        ))
        .arg("-I")
        .arg(swift)
        .arg(swift.join("BiliMusicCore.swift"))
        .arg("platforms/apple/App/MusicClient.swift")
        .arg("tests/bindings/swift/Projection.swift")
        .arg("tests/bindings/swift/main.swift")
        .arg("-L")
        .arg(&debug)
        .args(["-lbilimusic_core", "-Xlinker", "-rpath", "-Xlinker"])
        .arg(&debug)
        .args(["-o", "build/test-swift"]))?;
    run(&mut Command::new("build/test-swift"))?;
    run(gradle().args(["-p", "tests/bindings/kotlin", "run"]))?;
    let path = if cfg!(target_os = "macos") {
        "DYLD_LIBRARY_PATH"
    } else if cfg!(windows) {
        "PATH"
    } else {
        "LD_LIBRARY_PATH"
    };
    let previous = env::var_os(path).unwrap_or_default();
    let paths = env::join_paths(std::iter::once(debug).chain(env::split_paths(&previous)))?;
    run(Command::new("dotnet").env(path, paths).args([
        "run",
        "--project",
        "tests/bindings/dotnet",
    ]))?;
    Ok(())
}

fn performance() -> Result<Value> {
    let file = "build/reports/performance.json";
    fs::create_dir_all("build/reports")?;
    if Path::new(file).is_file() {
        fs::remove_file(file)?;
    }
    let source = fingerprint()?;
    let outcome = run(cargo()
        .args([
            "test",
            "-p",
            "bilimusic-core",
            "--locked",
            "--test",
            "performance",
            "--",
            "--nocapture",
        ])
        .env("BM_PERFORMANCE_OUTPUT", env::current_dir()?.join(file)));
    let mut report: Value = if Path::new(file).is_file() {
        serde_json::from_slice(&fs::read(file)?)?
    } else {
        json!({"ok":false})
    };
    report["revision"] = json!(revision()?);
    report["source"] = json!(source);
    if outcome.is_err() || fingerprint()? != source {
        report["ok"] = json!(false);
    }
    write_json(file, &report)?;
    outcome?;
    ensure!(
        report["ok"] == true,
        "missing measurements, changed source, or budget exceeded"
    );
    Ok(report)
}

fn execute(args: &[String]) -> Result<Value> {
    let op = args.first().map(String::as_str).unwrap_or("status");
    let param = args.get(1).map(String::as_str).unwrap_or("");
    ensure!(args.len() <= 2, "unexpected arguments");
    match (op,param) {
        ("doctor","")=>return Ok(doctor()),
        ("generate","bindings")=>bindings()?,
        ("generate","design")=>design::generate()?,
        ("generate","contracts")=>schema::generate()?,
        ("test","performance")=>return performance(),
        ("test","bindings")=>release::bindings()?,
        ("verify","packages")=>return release::verify(),
        ("test","android-host")=>native::host_android()?,
        ("test","android-device"|"android-online")=>return native::android_device(param == "android-online"),
        ("generate","scenarios")=>{
            parity::validate_scenarios()?;
            native::stage_fixtures()?;
            for platform in ["android","ios","macos","windows"] { native::ui_tests(platform)?; }
        }
        ("test","core"|"contracts")=>return parity::rust_tests(param),
        ("test","apple")=>{for p in ["ios","ipados","macos"] { native::perform("test",p)?; }}
        ("test","ipados")=>native::perform("test","ipados")?,
        ("build"|"test"|"package","android"|"windows"|"ios"|"macos")=>native::perform(op,param)?,
        ("status"|"parity","")=>return parity::report(op=="parity"),
        ("check","")=>{
            run(cargo().args(["fmt","--all","--","--check"]))?;
            run(cargo().args(["clippy","--workspace","--locked","--all-targets","--all-features","--","-D","warnings"]))?;
            parity::architecture()?;
            parity::validate_scenarios()?;
            schema::compatible()?;
            schema::generate()?;
            design::generate()?;
            parity::rust_tests("core")?;
            parity::rust_tests("contracts")?;
            run(cargo().args(["test","-p","xtask","--locked"]))?;
        }
        ("check","architecture")=>{parity::architecture()?;parity::validate_scenarios()?;schema::compatible()?;}
        ("baseline","")=>schema::baseline()?,
        _=>bail!("cargo xtask doctor | generate bindings|design|contracts|scenarios | test core|contracts|performance|bindings|android-host|android-device|android-online|android|windows|apple|ios|ipados|macos | build|package android|windows|ios|macos | verify packages | check [architecture] | status | parity [--json]"),
    }
    Ok(json!({"ok":true,"command":args.join(" ")}))
}
fn main() -> ExitCode {
    let mut args: Vec<_> = env::args().skip(1).collect();
    let json_output = args.iter().any(|s| s == "--json");
    args.retain(|v| v != "--json");
    let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../..");
    let result = env::set_current_dir(root)
        .map_err(anyhow::Error::from)
        .and_then(|_| execute(&args));
    let response = result.unwrap_or_else(|err| json!({"ok":false,"error":format!("{err:#}")}));
    if json_output {
        println!("{response}");
    } else if let Some(error) = response["error"].as_str() {
        eprintln!("{error}");
    } else if response.get("matrix").is_some() {
        parity::print(&response);
    } else {
        println!("{}", serde_json::to_string_pretty(&response).unwrap());
    }
    if response["ok"] == false {
        ExitCode::FAILURE
    } else {
        ExitCode::SUCCESS
    }
}
