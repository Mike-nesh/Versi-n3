use std::fs;
use std::path::{Path, PathBuf};

fn copy_header(src: &Path, dst: &Path) {
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent).expect("create cxxbridge export directory");
    }
    fs::copy(src, dst).unwrap_or_else(|err| {
        panic!(
            "failed to export cxxbridge header {} -> {}: {err}",
            src.display(),
            dst.display()
        )
    });
}

fn main() {
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").expect("manifest dir"));
    let out_dir = PathBuf::from(std::env::var("OUT_DIR").expect("OUT_DIR"));

    cxx_build::bridge("src/ipc/cxx_bridge.rs")
        .std("c++20")
        .flag_if_supported("-fvisibility=hidden")
        .flag_if_supported("-ffunction-sections")
        .flag_if_supported("-fdata-sections")
        .compile("vpn_core_cxx");

    if let Ok(export_dir) = std::env::var("GB_VPN_CXX_EXPORT_DIR") {
        let export_root = PathBuf::from(export_dir);
        let generated_include = out_dir.join("cxxbridge").join("include");
        copy_header(
            &generated_include.join("rust").join("cxx.h"),
            &export_root.join("rust").join("cxx.h"),
        );
        copy_header(
            &generated_include
                .join("vpn_core")
                .join("src")
                .join("ipc")
                .join("cxx_bridge.rs.h"),
            &export_root
                .join("vpn_core")
                .join("src")
                .join("ipc")
                .join("cxx_bridge.rs.h"),
        );
    }

    println!("cargo:rerun-if-env-changed=GB_VPN_CXX_EXPORT_DIR");
    println!(
        "cargo:rerun-if-changed={}",
        manifest_dir.join("src/ipc/cxx_bridge.rs").display()
    );
}
