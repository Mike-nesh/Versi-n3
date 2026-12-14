#[cxx::bridge(namespace = "gb::vpn")]
pub(crate) mod ffi {
    unsafe extern "C++" {
        include!("ipc/VpnMetricsClient.hpp");

        fn publish_vpn_metrics(
            packets: u64,
            bytes: u64,
            dropped: u64,
            refused: u64,
            upload_bytes: u64,
            download_bytes: u64,
        ) -> bool;
    }
}
