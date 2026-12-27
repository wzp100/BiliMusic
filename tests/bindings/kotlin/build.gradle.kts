plugins {
    kotlin("jvm") version "2.1.21"
    application
}
repositories { mavenCentral() }
dependencies { implementation("net.java.dev.jna:jna:5.17.0"); implementation("org.json:json:20250107") }
val root = projectDir.resolve("../../..").canonicalFile
sourceSets.main { kotlin.srcDirs("src", root.resolve("build/bindings/jvm")) }
application { mainClass.set("MainKt") }
// Use the same host library as Cargo, including checkouts with an external target directory.
val cargoTarget = root.resolve(providers.environmentVariable("CARGO_TARGET_DIR").getOrElse("target"))
tasks.named<JavaExec>("run") {
    workingDir(root)
    systemProperty("jna.library.path", cargoTarget.resolve("debug"))
}

dependencyLocking { lockAllConfigurations() }
