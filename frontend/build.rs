use std::env;

fn main() {
    let os = env::var("CARGO_CFG_TARGET_OS").unwrap();
    if os != "ios" && os != "macos" {
        return;
    }
    println!("cargo:rerun-if-changed=apple/VisitMedia.m");
    println!("cargo:rerun-if-changed=apple/VisitTalk.m");
    println!("cargo:rerun-if-changed=apple/VisitTranscription.m");
    cc::Build::new()
        .file("apple/VisitMedia.m")
        .file("apple/VisitTalk.m")
        .file("apple/VisitTranscription.m")
        .flag("-fobjc-arc")
        .flag("-fmodules")
        .flag(format!(
            "-fmodules-cache-path={}/clang-modules",
            env::var("OUT_DIR").unwrap()
        ))
        .compile("visit_media");
    let ui = if os == "ios" { "UIKit" } else { "AppKit" };
    for framework in [
        ui,
        "AVFoundation",
        "Speech",
        "ImageIO",
        "UniformTypeIdentifiers",
        "Foundation",
    ] {
        println!("cargo:rustc-link-lib=framework={framework}");
    }
    if os == "ios" {
        println!("cargo:rustc-link-lib=framework=PhotosUI");
    } else {
        let plist =
            std::path::PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("DesktopInfo.plist");
        std::fs::copy("apple/DesktopInfo.plist", &plist).expect("desktop application metadata");
        println!("cargo:rerun-if-changed=apple/DesktopInfo.plist");
        println!(
            "cargo:rustc-link-arg=-Wl,-sectcreate,__TEXT,__info_plist,{}",
            plist.display()
        );
    }
}
