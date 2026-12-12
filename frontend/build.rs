use std::env;

fn main() {
    let os = env::var("CARGO_CFG_TARGET_OS").unwrap();
    if os != "ios" && os != "macos" {
        return;
    }
    println!("cargo:rerun-if-env-changed=VISIT_PRACTICE_DAY");
    let day = env::var("VISIT_PRACTICE_DAY")
        .unwrap_or_default()
        .to_ascii_lowercase();
    assert!(
        day.is_empty()
            || (day.len() == 36
                && day.bytes().enumerate().all(|(i, b)| {
                    if matches!(i, 8 | 13 | 18 | 23) {
                        b == b'-'
                    } else {
                        b.is_ascii_hexdigit()
                    }
                })),
        "VISIT_PRACTICE_DAY must be the UUID from the appointment link"
    );
    println!("cargo:rustc-env=REONIC_PRACTICE_DAY={day}");
    let suffix = if day.is_empty() {
        String::new()
    } else {
        format!(":{day}")
    };
    println!("cargo:rerun-if-changed=apple/VisitMedia.m");
    println!("cargo:rerun-if-changed=apple/VisitTalk.m");
    println!("cargo:rerun-if-changed=apple/VisitTranscription.m");
    cc::Build::new()
        .define("REONIC_VISIT_SUFFIX", format!(r#""{suffix}""#).as_str())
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
        println!("cargo:rustc-link-lib=framework=Quartz");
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
