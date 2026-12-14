use std::path::PathBuf;

fn main() {
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").expect("manifest dir"));
    let native_dir = manifest_dir.parent().expect("native directory");

    cxx_build::bridge("src/ffi.rs")
        .file(native_dir.join("ipc/VpnMetricsClient.cpp"))
        .file(native_dir.join("ipc/PacketFraming.cpp"))
        .include(native_dir)
        .std("c++20")
        .flag_if_supported("-fvisibility=hidden")
        .compile("vpn_core_cxx");

    println!("cargo:rerun-if-changed=src/ffi.rs");
    println!("cargo:rerun-if-changed=../ipc/VpnMetricsClient.hpp");
    println!("cargo:rerun-if-changed=../ipc/VpnMetricsClient.cpp");
    println!("cargo:rerun-if-changed=../ipc/PacketFraming.cpp");
    println!("cargo:rerun-if-changed=../ipc/PacketFraming.hpp");
}
