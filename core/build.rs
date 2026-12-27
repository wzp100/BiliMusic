fn main() {
    // Keep NDK r27 builds loadable on both 4 KiB and 16 KiB Android kernels.
    // Limit the linker option to our final JNI library, not host build tools.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        println!("cargo::rustc-link-arg-cdylib=-Wl,-z,max-page-size=16384");
    }
    println!("cargo::rerun-if-changed=build.rs");
}
