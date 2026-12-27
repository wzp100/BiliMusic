use super::*;
use std::time::{SystemTime, UNIX_EPOCH};
use walkdir::WalkDir;

pub fn ndk() -> Result<PathBuf> {
    let ndk = env::var_os("ANDROID_NDK_HOME")
        .or_else(|| env::var_os("ANDROID_NDK_ROOT"))
        .map(PathBuf::from)
        .or_else(|| env::var_os("ANDROID_HOME").map(|s| PathBuf::from(s).join("ndk/27.2.12479018")))
        .context("set ANDROID_HOME and install NDK 27.2.12479018")?;
    let host = match env::consts::OS {
        "windows" => "windows-x86_64",
        "macos" => "darwin-x86_64",
        _ => "linux-x86_64",
    };
    let bin = ndk.join(format!("toolchains/llvm/prebuilt/{host}/bin"));
    ensure!(bin.is_dir(), "NDK toolchain missing: {}", bin.display());
    Ok(bin)
}
fn files(dir: impl AsRef<Path>, ext: &str) -> Result<Vec<PathBuf>> {
    let mut paths = vec![];
    for entry in WalkDir::new(dir) {
        let file = entry?;
        if file.file_type().is_file() && file.path().extension().is_some_and(|s| s == ext) {
            paths.push(file.into_path());
        }
    }
    Ok(paths)
}
fn profile(release: bool) -> &'static str {
    if release {
        "release"
    } else {
        "debug"
    }
}
fn lib_build(release: bool, testing: bool) -> Command {
    let mut c = cargo();
    c.args(["build", "-p", "bilimusic-core", "--locked"]);
    if testing {
        c.args(["--features", "test-transport"]);
    }
    if release {
        c.arg("--release");
    }
    c
}
fn android_libraries(release: bool, testing: bool) -> Result<()> {
    let bin = ndk()?;
    for (target, abi) in [
        ("aarch64-linux-android", "arm64-v8a"),
        ("x86_64-linux-android", "x86_64"),
    ] {
        let key = target.replace('-', "_");
        let clang = bin.join(format!(
            "{target}26-clang{}",
            if cfg!(windows) { ".cmd" } else { "" }
        ));
        let output = Path::new("build/android/jniLibs").join(abi);
        fs::create_dir_all(&output)?;
        run(lib_build(release, testing)
            .args(["--target", target])
            .env(
                format!("CARGO_TARGET_{}_LINKER", key.to_uppercase()),
                &clang,
            )
            .env(format!("CC_{key}"), clang)
            .env(format!("AR_{key}"), bin.join(exe("llvm-ar"))))?;
        let name = "libbilimusic_core.so";
        fs::copy(
            target_dir().join(target).join(profile(release)).join(name),
            output.join(name),
        )?;
        run(Command::new(bin.join(exe("llvm-strip")))
            .arg("--strip-debug")
            .arg(output.join(name)))?;
    }
    Ok(())
}

/// Keep the runner arguments and test APK identical to the Gradle runner.
/// A direct instrumentation session avoids the test platform's fixed install
/// timeouts on software-only emulators. Only target the named test device.
fn direct_android(serial: &str, timeout: u64) -> Result<()> {
    let adb = || {
        let mut cmd = Command::new("adb");
        cmd.args(["-s", serial]);
        cmd
    };
    ensure!(
        capture(adb().arg("get-state"))?.trim() == "device",
        "device {serial} is unavailable"
    );
    for apk in [
        "debug/app-debug.apk",
        "androidTest/debug/app-debug-androidTest.apk",
    ] {
        let file = Path::new("platforms/android/app/build/outputs/apk").join(apk);
        ensure!(file.is_file(), "APK missing: {}", file.display());
        // Avoid holding a package-manager pipe while an unaccelerated
        // emulator transfers a large native APK over adb.
        run(adb()
            .args(["install", "--no-streaming", "-r", "-t"])
            .arg(file))?;
    }
    fs::create_dir_all("build/results/android")?;
    let path = "build/results/android/instrumentation.txt";
    let output = fs::File::create(path)?;
    eprintln!("> adb -s {serial} shell am instrument (live results in {path})");
    let status = adb()
        .args([
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "timeoutMs",
            &timeout.to_string(),
            "-e",
            "timeout_msec",
            &(timeout * 10).to_string(),
            "com.hanversion.bilimusic.debug.test/androidx.test.runner.AndroidJUnitRunner",
        ])
        .stdout(output)
        .status()?;
    let log = fs::read_to_string(path)?;
    eprint!("{log}");
    parity::android_end(status.success(), &log)
}

fn android(op: &str) -> Result<()> {
    let release = op == "package";
    android_libraries(release, op == "test")?;
    let mut cmd = gradle();
    cmd.args(["-p", "platforms/android", "--console=plain"]);
    if op == "test" {
        run_host_checks()?;
        let mut step_ms = 30_000;
        if let Some(text) = env::var_os("BILIMUSIC_ANDROID_TIMEOUT_MS") {
            let timeout = text.to_string_lossy().parse::<u64>()?;
            ensure!(
                (1_000..=600_000).contains(&timeout),
                "invalid Android step timeout"
            );
            step_ms = timeout;
            cmd.arg(format!(
                "-Pandroid.testInstrumentationRunnerArguments.timeoutMs={timeout}"
            ));
            cmd.arg(format!(
                "-Pandroid.testInstrumentationRunnerArguments.timeout_msec={}",
                timeout * 10
            ));
        }
        match env::var("BILIMUSIC_ANDROID_RUNNER").as_deref() {
            Ok("adb") => {
                let serial = env::var("ANDROID_SERIAL")
                    .context("set ANDROID_SERIAL to the dedicated test device")?;
                ensure!(!serial.trim().is_empty(), "empty ANDROID_SERIAL");
                run(cmd.args([
                    ":app:verifyDebugNativeLibraries",
                    ":app:assembleDebugAndroidTest",
                ]))?;
                return direct_android(&serial, step_ms);
            }
            Ok("gradle") | Err(env::VarError::NotPresent) => (),
            _ => bail!("BILIMUSIC_ANDROID_RUNNER must be gradle or adb"),
        }
        let start = SystemTime::now();
        let result = run(cmd.args([
            ":app:verifyDebugNativeLibraries",
            ":app:connectedDebugAndroidTest",
            "--rerun",
            "--continue",
        ]));
        let folder = "platforms/android/app/build/outputs/androidTest-results/connected";
        let reports = files(folder, "xml")
            .unwrap_or_default()
            .into_iter()
            .filter(|f| {
                f.metadata()
                    .and_then(|m| m.modified())
                    .is_ok_and(|t| t >= start)
            })
            .collect::<Vec<_>>();
        return parity::native_end("android", result, &reports);
    }
    run(cmd.arg(if release {
        ":app:verifyReleaseNativeLibraries"
    } else {
        ":app:verifyDebugNativeLibraries"
    }))?;
    let apks = files(
        format!(
            "platforms/android/app/build/outputs/apk/{}",
            profile(release)
        ),
        "apk",
    )?;
    ensure!(!apks.is_empty(), "Gradle did not produce an APK");
    if release {
        for file in apks {
            copy_product(&file, "android")?;
        }
    }
    Ok(())
}
fn copy_product(file: &Path, platform: &str) -> Result<()> {
    let dir = Path::new("build/packages").join(platform);
    fs::create_dir_all(&dir)?;
    fs::copy(
        file,
        dir.join(file.file_name().context("missing filename")?),
    )?;
    Ok(())
}
fn windows(op: &str) -> Result<()> {
    let release = op == "package";
    run(&mut lib_build(release, op == "test"))?;
    fs::create_dir_all("build/windows")?;
    fs::copy(
        target_dir()
            .join(profile(release))
            .join("bilimusic_core.dll"),
        "build/windows/bilimusic_core.dll",
    )?;
    let config = if release { "Release" } else { "Debug" };
    let mut cmd = Command::new("dotnet");
    cmd.args([
        if release { "publish" } else { "build" },
        "platforms/windows/App/BiliMusic.csproj",
        "-c",
        config,
        "-p:Platform=x64",
        "-r",
        "win-x64",
    ]);
    if release {
        cmd.args([
            "--self-contained",
            "true",
            "-p:WindowsAppSDKSelfContained=true",
            "-o",
            "build/windows/publish",
        ]);
    }
    let debug = Path::new("build/windows/debug");
    if op == "test" {
        cmd.arg("-o").arg(debug);
    }
    run(&mut cmd)?;
    if op == "test" {
        let path = unique("windows");
        fs::create_dir_all(&path)?;
        let result = run(Command::new("dotnet")
            .env(
                "BILIMUSIC_TEST_APP",
                env::current_dir()?.join(debug).join("BiliMusic.exe"),
            )
            .env(
                "BILIMUSIC_TEST_ROOT",
                env::current_dir()?.join("build/ui-tests"),
            )
            .args([
                "test",
                "platforms/windows/Tests/UiTests.csproj",
                "-c",
                "Debug",
                "--logger",
                "trx;LogFileName=ui.trx",
                "--results-directory",
            ])
            .arg(&path));
        return parity::native_end("windows", result, &files(&path, "trx")?);
    }
    if release {
        run(Command::new("pwsh").args(["-NoProfile", "-File", "platforms/windows/package.ps1"]))?;
    }
    Ok(())
}
fn unique(p: &str) -> PathBuf {
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_nanos();
    PathBuf::from(format!("build/results/{p}-{timestamp}"))
}
// Never point the app target at the shared test data. A non-test build
// following a UI test must not inherit its simulator resources.
fn apple_fixtures(testing: bool) -> Result<()> {
    let destination = Path::new("build/apple/fixtures");
    if destination.exists() {
        fs::remove_dir_all(destination)?;
    }
    fs::create_dir_all(destination)?;
    if testing {
        fs::create_dir_all(destination.join("Downloads"))?;
        for name in ["legacy.json", "offline.test", "Downloads/track_a.wav"] {
            fs::copy(
                Path::new("build/ui-tests/fixtures").join(name),
                destination.join(name),
            )?;
        }
    }
    Ok(())
}

fn framework(release: bool, testing: bool) -> Result<()> {
    apple_fixtures(testing)?;
    let base = Path::new("build/apple");
    let headers = base.join("headers");
    fs::create_dir_all(&headers)?;
    fs::copy(
        "build/bindings/swift/BiliMusicCoreFFI.h",
        headers.join("BiliMusicCoreFFI.h"),
    )?;
    fs::copy(
        "build/bindings/swift/BiliMusicCoreFFI.modulemap",
        headers.join("module.modulemap"),
    )?;
    let xc = base.join("BiliMusicCore.xcframework");
    let mut create = Command::new("xcodebuild");
    create.arg("-create-xcframework");
    for (name, targets) in [
        ("ios", vec!["aarch64-apple-ios"]),
        ("sim", vec!["aarch64-apple-ios-sim", "x86_64-apple-ios"]),
        ("mac", vec!["aarch64-apple-darwin", "x86_64-apple-darwin"]),
    ] {
        let out = base.join(name);
        fs::create_dir_all(&out)?;
        let file = out.join("libbilimusic_core.a");
        let mut libs = vec![];
        for triple in targets {
            run(lib_build(release, testing)
                .args(["--target", triple])
                .env("IPHONEOS_DEPLOYMENT_TARGET", "17.0")
                .env("MACOSX_DEPLOYMENT_TARGET", "14.0"))?;
            libs.push(
                target_dir()
                    .join(triple)
                    .join(profile(release))
                    .join("libbilimusic_core.a"),
            );
        }
        if libs.len() == 1 {
            fs::copy(&libs[0], &file)?;
        } else {
            run(Command::new("lipo")
                .arg("-create")
                .args(&libs)
                .arg("-output")
                .arg(&file))?;
        }
        create
            .arg("-library")
            .arg(&file)
            .arg("-headers")
            .arg(&headers);
    }
    if xc.exists() {
        fs::remove_dir_all(&xc)?;
    }
    run(create.arg("-output").arg(xc))?;
    run(Command::new("xcodegen")
        .current_dir("platforms/apple")
        .arg("generate"))?;
    Ok(())
}
fn simulator_destination(platform: &str) -> Result<String> {
    let tablet = platform == "ipados";
    let name = if tablet { "iPad" } else { "iPhone" };
    let key = if tablet {
        "IPADOS_DESTINATION"
    } else {
        "IOS_DESTINATION"
    };
    let available: Value = serde_json::from_str(&capture(Command::new("xcrun").args([
        "simctl",
        "list",
        "devices",
        "available",
        "--json",
    ]))?)?;
    let mut options = vec![];
    for (runtime, devices) in available["devices"]
        .as_object()
        .context("no simulator list")?
    {
        let Some(version) = runtime.split("iOS-").nth(1) else {
            continue;
        };
        let parts: Vec<u32> = version.split('-').filter_map(|n| n.parse().ok()).collect();
        if parts.first().copied().unwrap_or(0) < 17 {
            continue;
        }
        for dev in devices.as_array().into_iter().flatten() {
            if dev["deviceTypeIdentifier"]
                .as_str()
                .unwrap_or("")
                .contains(name)
            {
                let id = dev["udid"].as_str().context("missing simulator id")?;
                let display = dev["name"].as_str().unwrap_or("");
                options.push((parts.clone(), display, id));
            }
        }
    }
    options.sort();
    let requested = env::var(key).ok();
    let (_, _, id) = options
        .into_iter()
        .rev()
        .find(|(_, display, id)| {
            requested.as_ref().is_none_or(|dest| {
                dest.split(',').map(str::trim).any(|s| {
                    s.strip_prefix("id=") == Some(id)
                        || s.strip_prefix("name=") == Some(display)
                        || s == *id
                })
            })
        })
        .with_context(|| format!("No available {name} simulator matching {key} (iOS 17+)"))?;
    Ok(format!("platform=iOS Simulator,id={id}"))
}
fn apple(op: &str, p: &str) -> Result<()> {
    let release = op == "package";
    framework(release, op == "test")?;
    let mobile = matches!(p, "ios" | "ipados");
    let scheme = if mobile {
        "BiliMusic-iOS"
    } else {
        "BiliMusic-macOS"
    };
    let destination = if mobile {
        if op == "test" {
            simulator_destination(p)?
        } else if release {
            "generic/platform=iOS".to_string()
        } else {
            "generic/platform=iOS Simulator".to_string()
        }
    } else {
        "platform=macOS".into()
    };
    let mut cmd = Command::new("xcodebuild");
    cmd.args([
        "-project",
        "platforms/apple/BiliMusic.xcodeproj",
        "-scheme",
        scheme,
        "-configuration",
        if release { "Release" } else { "Debug" },
        "-destination",
        &destination,
        "-derivedDataPath",
        "build/apple/DerivedData",
    ]);
    if op == "test" {
        let folder = unique(p);
        fs::create_dir_all(&folder)?;
        let path = folder.join("ui.xcresult");
        let runner = run(cmd.arg("test").arg("-resultBundlePath").arg(&path));
        let tree = capture(
            Command::new("xcrun")
                .args(["xcresulttool", "get", "test-results", "tests", "--path"])
                .arg(&path),
        )?;
        fs::write(folder.join("tests.json"), tree)?;
        return parity::native_end(p, runner, &[folder.join("tests.json")]);
    }
    run(cmd.args(["build", "CODE_SIGNING_ALLOWED=NO"]))?;
    if release {
        let suffix = if mobile { "-iphoneos" } else { "" };
        let product =
            format!("build/apple/DerivedData/Build/Products/Release{suffix}/BiliMusic.app");
        for entry in WalkDir::new(&product) {
            let entry = entry?;
            ensure!(
                !matches!(
                    entry.file_name().to_str(),
                    Some("offline.test" | "track_a.wav" | "legacy.json")
                ),
                "test data in application: {}",
                entry.path().display()
            );
        }
        let dir = format!("build/packages/{p}");
        fs::create_dir_all(&dir)?;
        run(Command::new("ditto").args([
            "-c",
            "-k",
            "--keepParent",
            &product,
            &format!("{dir}/BiliMusic-{p}-unsigned.zip"),
        ]))?;
    }
    Ok(())
}

pub fn perform(op: &str, p: &str) -> Result<()> {
    if op == "test" {
        return parity::run_suite(p, || {
            parity::validate_scenarios()?;
            perform_native(op, p)
        });
    }
    perform_native(op, p)
}

fn perform_native(op: &str, p: &str) -> Result<()> {
    match p {
        "macos" | "ios" | "ipados" => ensure!(
            cfg!(target_os = "macos"),
            "Apple targets need a macOS runner with Xcode and XcodeGen"
        ),
        "windows" => ensure!(
            cfg!(windows),
            "WinUI 3 requires Windows App SDK on Windows x64"
        ),
        "android" => {
            ndk()?;
        }
        _ => bail!("unsupported platform"),
    }
    let package = if op == "package" {
        Some(release::begin(p)?)
    } else {
        None
    };
    bindings()?;
    design::generate()?;
    if op == "test" {
        stage_fixtures()?;
    }
    if matches!(p, "ios" | "ipados" | "macos") {
        ui_tests(if p == "ipados" { "ipados" } else { "ios" })?;
        ui_tests("macos")?;
    } else {
        ui_tests(p)?;
    }
    match p {
        "windows" => windows(op)?,
        "android" => android(op)?,
        _ => apple(op, p)?,
    }
    if let Some(start) = package {
        release::finish(p, start)?;
    }
    Ok(())
}

// Generate named native runner cases from one behavior specification. Each
// platform still drives its own real UI and reports the outcome of each case.
pub fn ui_tests(p: &str) -> Result<()> {
    let dir = Path::new("build/ui-tests").join(if p == "ipados" { "ios" } else { p });
    fs::create_dir_all(&dir)?;
    let scenarios: Value = serde_json::from_str(&fs::read_to_string("tests/scenarios/ui.json")?)?;
    let schema = schema::read()?;
    let mut host = r#"package music.bili.app
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], qualifiers = "w420dp-h880dp")
class GeneratedHostScenarios : HostScenarios() {
"#
    .to_owned();
    let mut media_host = host.replace("HostScenarios", "MediaHostScenarios");
    let mut tests=match p{
        "android"=>"package music.bili.app\nclass GeneratedScenarios : ScenarioTest() {\n",
        "windows"=>"namespace BiliMusic.Tests;\n[Microsoft.VisualStudio.TestTools.UnitTesting.TestClass] public class GeneratedScenarios : ScenarioTest {\n",
        _=>"import XCTest\nfinal class GeneratedScenarios: ScenarioTest {\n"
    }.to_owned();
    for id in scenarios
        .as_object()
        .context("expected scenario map")?
        .keys()
    {
        let feature = schema
            .features
            .get(id)
            .context(format!("undeclared scenario {id}"))?;
        if !parity::applicable(feature, p) {
            continue;
        }
        let name = id.replace('.', "_");
        // Host tests supplement the device suite. They must never enter the
        // device coverage report, even if the scenario names are identical.
        if p == "android" {
            let needs_service = scenarios[id]
                .as_array()
                .context("missing steps")?
                .iter()
                .any(|s| {
                    s.get("platform").is_some()
                        || matches!(
                            s["tap"].as_str(),
                            Some(
                                "playback.resume"
                                    | "playback.next"
                                    | "playback.previous"
                                    | "playback.queue.select"
                                    | "playback.all"
                            )
                        )
                        || s["expect"] == "player.playing"
                });
            let suite = if needs_service {
                &mut media_host
            } else {
                &mut host
            };
            suite.push_str(&format!(
                "  @org.junit.Test fun compose_{name}() = exercise(\"{id}\")\n"
            ));
        }
        tests+=&match p{
            "android"=>format!("  @org.junit.Test fun bm_{name}() = scenario(\"{id}\")\n"),
            "windows"=>format!("  [Microsoft.VisualStudio.TestTools.UnitTesting.TestMethod] public void bm_{name}() => Scenario(\"{id}\");\n"),
            _=>format!("  @MainActor func test_bm_{name}() throws {{ try scenario(\"{id}\") }}\n")
        };
    }
    if p == "android" {
        let dir = Path::new("build/ui-tests/android-host");
        fs::create_dir_all(dir)?;
        fs::write(dir.join("GeneratedHostScenarios.kt"), host + "}\n")?;
        fs::write(
            dir.join("GeneratedMediaHostScenarios.kt"),
            media_host + "}\n",
        )?;
    }
    let ext = match p {
        "android" => "kt",
        "windows" => "cs",
        _ => "swift",
    };
    fs::write(dir.join(format!("GeneratedScenarios.{ext}")), tests + "}\n")?;
    Ok(())
}

/// A small deterministic PCM file exercises real native decoders. The three
/// clips share the bytes, while queue identities and callbacks remain distinct.
pub fn stage_fixtures() -> Result<()> {
    fs::create_dir_all("build/ui-tests/assets")?;
    fs::copy("tests/scenarios/ui.json", "build/ui-tests/assets/ui.json")?;
    let root = Path::new("build/ui-tests/fixtures");
    fs::create_dir_all(root.join("Downloads"))?;
    let library: Value = serde_json::from_str(&fs::read_to_string("tests/fixtures/library.json")?)?;
    let tracks = library["playlists"][0]["tracks"]
        .as_array()
        .context("missing tracks")?;
    let mut downloads: Vec<_> = tracks
        .iter()
        .map(|track| {
            json!({
                "track":track, "fileName":"track_a.wav", "audioMimeType":"audio/wav"
            })
        })
        .collect();
    downloads.push(
        json!({"track":{"id":"broken","title":"待恢复的下载","bvid":"BV1Rank00001","cid":"701"},
                          "fileName":"missing.wav", "audioMimeType":"audio/wav"}),
    );
    let data = json!({
        "bilimusic_playlists":library["playlists"],
        "bilimusic_recent":[tracks[2]],
        "bilimusic_downloads_v1":downloads,
        "bilimusic_player_state":{"currentTrack":tracks[0],"queue":tracks,"currentIndex":0,"progress":3.5,
            "duration":180,"volume":80,"wasPlaying":false},
        "bilimusic_settings":{"autoPlay":false,"showLyrics":true,"autoSync":false}
    });
    write_json("build/ui-tests/fixtures/legacy.json", &data)?;
    fs::write(root.join("offline.test"), "offline-v1\n")?;
    let rate: u32 = 8000;
    let samples: u32 = rate * 180;
    let mut wave = Vec::with_capacity(44 + samples as usize * 2);
    wave.extend(b"RIFF");
    wave.extend((36 + samples * 2).to_le_bytes());
    wave.extend(b"WAVEfmt ");
    wave.extend(16u32.to_le_bytes());
    wave.extend(1u16.to_le_bytes());
    wave.extend(1u16.to_le_bytes());
    wave.extend(rate.to_le_bytes());
    wave.extend((rate * 2).to_le_bytes());
    wave.extend(2u16.to_le_bytes());
    wave.extend(16u16.to_le_bytes());
    wave.extend(b"data");
    wave.extend((samples * 2).to_le_bytes());
    for i in 0..samples {
        // Quiet 200 Hz tone, exactly 40 samples per cycle.
        let angle = std::f64::consts::TAU * f64::from(i % 40) / 40.;
        wave.extend(((angle.sin() * 180.) as i16).to_le_bytes());
    }
    fs::write(root.join("Downloads/track_a.wav"), wave)?;
    Ok(())
}

pub fn host_android() -> Result<()> {
    bindings()?;
    design::generate()?;
    stage_fixtures()?;
    ui_tests("android")?;
    run_host_checks()
}

fn run_host_checks() -> Result<()> {
    parity::run_suite("android-host", || {
        run(&mut lib_build(false, true))?;
        let start = SystemTime::now();
        let result = run(gradle()
            .args([
                "-p",
                "platforms/android",
                "--console=plain",
                "-Pbilimusic.benchmark=true",
                ":app:compileDebugAndroidTestKotlin",
                ":app:testDebugUnitTest",
                "--rerun",
            ])
            .env(
                "BILIMUSIC_LIB_DIR",
                fs::canonicalize(target_dir().join("debug"))?,
            ));
        let folder = "platforms/android/app/build/test-results/testDebugUnitTest";
        let reports = files(folder, "xml")
            .unwrap_or_default()
            .into_iter()
            .filter(|path| {
                path.metadata()
                    .and_then(|m| m.modified())
                    .is_ok_and(|time| time >= start)
            })
            .collect::<Vec<_>>();
        parity::android_host_end(result, &reports)
    })
}

/// Deliberately separate from the emulator and from UI coverage. Use ADB's
/// sole connected hardware device so an install never fans out to other phones.
pub fn android_device(online: bool) -> Result<Value> {
    let file = if online {
        "build/reports/android-online.json"
    } else {
        "build/reports/android-device.json"
    };
    let rev = revision()?;
    let source = fingerprint()?;
    write_json(
        file,
        &json!({"ok":false,"revision":rev,"source":source,"state":"preflight"}),
    )?;
    let mut bench = Command::new("adb");
    bench.args(["shell", "am", "instrument", "-w", "-r"]);
    if online {
        let video = env::var("BILIMUSIC_BENCHMARK_BVID")
            .context("set BILIMUSIC_BENCHMARK_BVID to a public, playable video")?;
        ensure!(
            regex::Regex::new(r"^BV[0-9A-Za-z]{10}$")?.is_match(&video),
            "expected a public BVID, without a URL or parameters"
        );
        bench.args([
            "-e",
            "benchmarkBvid",
            &video,
            "-e",
            "class",
            "music.bili.app.OnlineStartup",
        ]);
    } else {
        bench.args(["-e", "class", "music.bili.app.DevicePerformance"]);
    }
    let devices = capture(Command::new("adb").arg("devices"))?;
    let devices: Vec<_> = devices
        .lines()
        .skip(1)
        .filter(|s| !s.trim().is_empty())
        .collect();
    ensure!(
        devices.len() == 1
            && devices[0].ends_with("\tdevice")
            && !devices[0].starts_with("emulator-"),
        "connect one authorized, dedicated physical Android test device"
    );
    let is_vm = capture(Command::new("adb").args(["shell", "getprop", "ro.kernel.qemu"]))?;
    ensure!(
        is_vm.trim() != "1",
        "emulator measurements cannot certify device performance"
    );
    bindings()?;
    design::generate()?;
    stage_fixtures()?;
    ui_tests("android")?;
    // The online binary cannot select a fixture transport.
    android_libraries(false, !online)?;
    run(gradle().args([
        "-p",
        "platforms/android",
        "--console=plain",
        "-Pbilimusic.benchmark=true",
        ":app:installDebug",
        ":app:installDebugAndroidTest",
    ]))?;
    let result = bench
        .arg("com.hanversion.bilimusic.debug.test/androidx.test.runner.AndroidJUnitRunner")
        .output()?;
    let log = String::from_utf8_lossy(&result.stdout);
    eprint!("{log}");
    let mut metrics: Value = log
        .lines()
        .find_map(|s| s.strip_prefix("INSTRUMENTATION_STATUS: BILIMUSIC_PERF="))
        .map(serde_json::from_str)
        .transpose()?
        .unwrap_or_else(|| json!({"ok":false}));
    metrics["source"] = json!(source);
    metrics["revision"] = json!(rev);
    metrics["state"] = json!("completed");
    if !result.status.success()
        || (online && !online_sample(&metrics))
        || !log.trim_end().ends_with("INSTRUMENTATION_CODE: -1")
        || !log.contains("OK (1 test)")
        || log.contains("FAILURES!!!")
        || source != fingerprint()?
        || rev != revision()?
    {
        metrics["ok"] = json!(false);
    }
    write_json(file, &metrics)?;
    ensure!(
        metrics["ok"] == true,
        "device benchmark failed or its measurements are incomplete, see {file}"
    );
    Ok(metrics)
}

// A fixture or a partial event trace must never be accepted as a network run.
fn online_sample(metrics: &Value) -> bool {
    let values = [
        "detailRequestMs",
        "playUrlRequestMs",
        "sourceSelectionMs",
        "sourceResolvedAtMs",
        "bufferingAtMs",
        "initialBufferMs",
        "decoderInitializationMs",
        "decoderReadyAtMs",
        "playerReadyAtMs",
        "playingAtMs",
        "networkStartupMs",
    ]
    .map(|key| metrics[key].as_f64().unwrap_or(-1.));
    let [detail, api, select, resolved, buffer, initial, decoder, decoded, ready, playing, output] =
        values;
    metrics["online"] == true
        && values.iter().all(|v| v.is_finite() && *v >= 0.)
        && detail + api + select <= resolved + 1.
        && resolved <= buffer
        && buffer <= ready
        && ready <= playing
        && (ready - buffer - initial).abs() < 0.001
        && decoder <= decoded
        && resolved <= decoded
        && decoded <= output
        && output > 0.
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn online_measurement_requires_all_native_milestones() {
        let sample = json!({
            "online":true,"detailRequestMs":12.5,"playUrlRequestMs":25.5,
            "sourceSelectionMs":0.02,"sourceResolvedAtMs":43,"bufferingAtMs":45,
            "initialBufferMs":150,"decoderInitializationMs":7,"decoderReadyAtMs":160,
            "playerReadyAtMs":195,"playingAtMs":200,"networkStartupMs":245
        });
        assert!(online_sample(&sample));
        for (name, value) in [
            ("online", json!(false)),
            ("decoderInitializationMs", Value::Null),
            ("networkStartupMs", json!(0)),
            ("sourceSelectionMs", json!(-1)),
            ("playerReadyAtMs", json!(30)),
            ("bufferingAtMs", json!(44)),
            ("playUrlRequestMs", json!(300)),
        ] {
            let mut invalid = sample.clone();
            invalid[name] = value;
            assert!(!online_sample(&invalid), "{name}");
        }
    }
}
