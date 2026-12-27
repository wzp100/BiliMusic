import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application") version "8.10.1"
    id("org.jetbrains.kotlin.android") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}

// Resolve the exact Android image via Gradle as well. This keeps the JVM
// runner offline after the standard dependency cache has been prepared.
val hostImages by configurations.creating
val stageHostImages by tasks.registering(Sync::class) {
    from(hostImages)
    into(layout.buildDirectory.dir("host-images"))
}

// The full extended collection contributes tens of thousands of unused
// methods, even to debug builds. Select only icons referenced by native UI.
val extendedIcons by configurations.creating { isTransitive = false }
val iconsJar = layout.buildDirectory.file("icons/rounded.jar")
val collectIcons by tasks.registering {
    val sources = fileTree("../ui") { include("**/*.kt") }
    inputs.files(sources, extendedIcons)
    outputs.file(iconsJar)
    doLast {
        val symbols = Regex("Icons\\.(AutoMirrored\\.)?Rounded\\.(\\w+)")
        val names = sources.files.flatMap { source ->
            symbols.findAll(source.readText()).map {
                "androidx/compose/material/icons/" +
                    (if (it.groupValues[1].isEmpty()) "" else "automirrored/") +
                    "rounded/" + it.groupValues[2] + "Kt.class"
            }
        }.toSet()
        val output = iconsJar.get().asFile
        output.parentFile.mkdirs()
        ZipFile(extendedIcons.singleFile).use { aar ->
            ZipInputStream(aar.getInputStream(aar.getEntry("classes.jar")).buffered()).use { input ->
                JarOutputStream(output.outputStream().buffered()).use { jar ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        if (entry.name in names || entry.name.startsWith("META-INF/")) {
                            jar.putNextEntry(JarEntry(entry.name).apply { time = 0 })
                            input.copyTo(jar)
                            jar.closeEntry()
                        }
                    }
                }
            }
        }
    }
}

// Derive the public version from the same Cargo package as the in-app updater.
val nativeVersion = providers.fileContents(rootProject.layout.projectDirectory.file("../../Cargo.toml"))
    .asText.map { it.substringAfter("[workspace.package]").lineSequence()
        .first { line -> line.startsWith("version = ") }.substringAfter('=').trim().trim('"') }.get()
val preview = nativeVersion.contains("-preview.")

android {
    namespace = "music.bili.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "com.hanversion.bilimusic"
        minSdk = 26
        ndk { abiFilters += setOf("x86_64", "arm64-v8a") }
        targetSdk = 35
        versionCode = 20001
        versionName = nativeVersion
        manifestPlaceholders["appLabel"] = if (preview) "BiliMusic 预览版" else "BiliMusic"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        getByName("debug") { applicationIdSuffix = ".debug" }
        getByName("release") {
            if (preview) applicationIdSuffix = ".preview"
        }
    }
    sourceSets {
        getByName("main") {
            java.srcDirs("../ui", "../platform", "../../../build/bindings/kotlin", "../../../build/design/android")
            jniLibs.srcDirs("../../../build/android/jniLibs")
            res.srcDir("../../../build/android/res")
        }
        getByName("androidTest") {
            if (providers.gradleProperty("bilimusic.benchmark").orNull == "true") {
                java.srcDir("src/device/java")
            }
            java.srcDirs("src/qa/java", "../../../build/ui-tests/android")
            assets.srcDirs("../../../build/ui-tests/fixtures", "../../../build/ui-tests/assets")
        }
        getByName("test") { java.srcDirs("src/qa/java", "../../../build/ui-tests/android-host") }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        animationsDisabled = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            // API 35 android.system.SystemCleaner delegates to the JDK cleaner.
            it.jvmArgs("--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED")
            it.systemProperty("jna.library.path", System.getenv("BILIMUSIC_LIB_DIR") ?: file("../../../target/debug").absolutePath)
            it.systemProperty("fixture.dir", file("../../../tests/fixtures").absolutePath)
            it.systemProperty("actions.file", file("../../../tests/scenarios/ui.json").absolutePath)
            it.systemProperty("screenshots.dir", file("../../../build/screenshots/android-host").absolutePath)
            it.systemProperty("visual.baseline", file("../../../tests/screenshots/android").absolutePath)
            it.systemProperty("scenario.dir", file("../../../build/ui-tests/fixtures").absolutePath)
            it.dependsOn(stageHostImages)
            it.systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("host-images").get().asFile.absolutePath)
            it.systemProperty("robolectric.offline", "true")
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val compose = platform("androidx.compose:compose-bom:2025.05.01")
    implementation(compose)
    androidTestImplementation(compose)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    extendedIcons("androidx.compose.material:material-icons-extended-android:1.7.8@aar")
    implementation(files(iconsJar).builtBy(collectIcons))
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation(compose)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    hostImages("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7@jar")
    testRuntimeOnly("net.java.dev.jna:jna:5.17.0@jar")
}

// Lock app, device tests, host tests and the two build inputs independently.
configurations.configureEach {
    if (name in setOf("extendedIcons", "hostImages") ||
        name.matches(Regex("(debug|release)(AndroidTest|UnitTest)?(Compile|Runtime)Classpath"))) {
        resolutionStrategy.activateDependencyLocking()
    }
}

// The APK must be mmap-compatible on Android devices with 16 KiB pages.
// ZIP alignment and the ELF program headers are two independent checks.
fun verifyAndroidLibrary(name: String, bytes: ByteArray) {
    val elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    check(bytes.size >= 64 && elf.getInt(0) == 0x464c457f && bytes[4].toInt() == 2 &&
        bytes[5].toInt() == 1) { "$name is not a little-endian ELF64 shared library" }
    val abi = name.split('/')[1]
    val machine = when (abi) {
        "x86_64" -> 62
        "arm64-v8a" -> 183
        else -> error("Unexpected Android ABI $abi")
    }
    check(elf.getShort(18).toInt() == machine && elf.getShort(16).toInt() == 3) {
        "Wrong binary type or architecture in $name"
    }
    val table = elf.getLong(32)
    val stride = elf.getShort(54).toInt()
    val count = elf.getShort(56).toInt()
    check(table in 64..bytes.size.toLong() && count > 0 && stride >= 56 &&
        table + count.toLong() * stride <= bytes.size) { "Invalid program headers in $name" }
    var segments = 0
    repeat(count) { index ->
        val start = table.toInt() + index * stride
        if (elf.getInt(start) == 1) { // PT_LOAD
            val offset = elf.getLong(start + 8)
            val address = elf.getLong(start + 16)
            val alignment = elf.getLong(start + 48)
            check(alignment >= 16384L && alignment.countOneBits() == 1 &&
                offset % 16384L == address % 16384L) { "$name cannot load on 16 KiB Android devices" }
            segments++
        }
    }
    check(segments > 0) { "Missing loadable segments in $name" }
}

listOf("debug", "release").forEach { variant ->
    val suffix = variant.replaceFirstChar { it.uppercase() }
    val directory = layout.buildDirectory.dir("outputs/apk/$variant")
    val sdk = androidComponents.sdkComponents.sdkDirectory
    val buildTools = android.buildToolsVersion
    tasks.register("verify" + suffix + "NativeLibraries") {
        dependsOn("assemble" + suffix)
        inputs.dir(directory)
        doLast {
            val apk = directory.get().asFile.listFiles().orEmpty().single { it.extension == "apk" }
            val tool = if (System.getProperty("os.name").startsWith("Windows")) "zipalign.exe" else "zipalign"
            val align = sdk.get().asFile.resolve("build-tools/$buildTools/$tool")
            check(ProcessBuilder(align.absolutePath, "-c", "-P", "16", "4", apk.absolutePath)
                .inheritIO().start().waitFor() == 0) { "Misaligned native entries in $apk" }
            ZipFile(apk).use { zip ->
                val libraries = zip.entries().asSequence().filter { it.name.startsWith("lib/") && it.name.endsWith(".so") }.toList()
                for (abi in listOf("arm64-v8a", "x86_64")) {
                    for (lib in listOf("libbilimusic_core.so", "libjnidispatch.so")) {
                        check(libraries.count { it.name == "lib/$abi/$lib" } == 1) { "Missing $lib for $abi" }
                    }
                }
                for (entry in libraries) {
                    val header = zip.getInputStream(entry).use { it.readNBytes(1024 * 1024) }
                    verifyAndroidLibrary(entry.name, header)
                }
                check(zip.entries().asSequence().none {
                    it.name.substringAfterLast('/') in setOf("track_a.wav", "offline.test", "legacy.json")
                }) { "UI test data found in the app" }
                logger.lifecycle("Checked " + libraries.size + " native libraries and 16 KiB ZIP alignment in " + apk.name)
            }
        }
    }
}
