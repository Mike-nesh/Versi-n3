use crate::adb::error::AdbError;
use crate::adb::spake2::{
    build_pairing_secret, build_rsa_peer_info, decode_pairing_header, encode_pairing_packet,
    parse_guid_peer_info, PairingCipher, Spake2Context, PACKET_PEER_INFO, PACKET_SPAKE2_MSG,
    PAIRING_HEADER_LEN, TLS_EXPORTER_LABEL, TLS_EXPORTER_LEN,
};
use crate::adb::transport::{build_adb_tls_client_config, connect_loopback_tcp};
use rustls::ProtocolVersion;
use rustls_pki_types::ServerName;
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWriteExt};
use tokio::time::timeout;
use tokio_rustls::TlsConnector;
use zeroize::Zeroizing;

pub(crate) const DEFAULT_PAIRING_TIMEOUT: Duration = Duration::from_secs(12);

/// Performs wireless ADB TLS 1.3 + SPAKE2 pairing against `127.0.0.1:port` and returns the
/// server's verified ADB device GUID.
pub(crate) async fn pair_wireless_adb(
    port: u16,
    six_digit_code: &str,
    cert_der: &[u8],
    pkcs8_der: &[u8],
    adb_public_key_cstr: &[u8],
    pairing_timeout: Duration,
) -> Result<String, AdbError> {
    if six_digit_code.len() != 6 || !six_digit_code.bytes().all(|b| b.is_ascii_digit()) {
        return Err(AdbError::InvalidInput("pairing code must be 6 ASCII digits"));
    }

    timeout(pairing_timeout, async {
        let tcp = connect_loopback_tcp(port, pairing_timeout).await?;
        let (tls_config, _verifier) = build_adb_tls_client_config(cert_der, pkcs8_der, None)?;
        let connector = TlsConnector::from(tls_config);
        let server_name = ServerName::try_from("localhost")
            .map_err(|_| AdbError::TlsHandshake("invalid localhost SNI".to_string()))?;

        let mut tls = connector
            .connect(server_name, tcp)
            .await
            .map_err(|err| AdbError::TlsHandshake(err.to_string()))?;

        if tls.get_ref().1.protocol_version() != Some(ProtocolVersion::TLSv1_3) {
            return Err(AdbError::TlsHandshake("ADB pairing requires TLS 1.3".to_string()));
        }

        let exporter = Zeroizing::new(
            tls.get_ref()
                .1
                .export_keying_material([0u8; TLS_EXPORTER_LEN], TLS_EXPORTER_LABEL, None)
                .map_err(|_| AdbError::TlsExporterUnavailable)?,
        );
        let secret = build_pairing_secret(six_digit_code, &exporter)?;

        let mut spake = Spake2Context::new_adb_client();
        let client_msg = spake.generate_message(&secret)?;
        let spake_wire = encode_pairing_packet(PACKET_SPAKE2_MSG, &client_msg)?;
        tls.write_all(&spake_wire).await.map_err(AdbError::from)?;
        tls.flush().await.map_err(AdbError::from)?;

        let peer_msg = read_pairing_packet(&mut tls, PACKET_SPAKE2_MSG).await?;
        if peer_msg.len() != 32 {
            return Err(AdbError::Spake2Failed("invalid peer SPAKE2 message size"));
        }
        let shared = spake.process_message(&peer_msg)?;

        let mut cipher = PairingCipher::from_shared_secret(shared.as_ref())?;
        let client_peer_info = build_rsa_peer_info(adb_public_key_cstr)?;
        let encrypted_pub = cipher.encrypt(client_peer_info.as_ref())?;
        let peer_wire = encode_pairing_packet(PACKET_PEER_INFO, &encrypted_pub)?;
        tls.write_all(&peer_wire).await.map_err(AdbError::from)?;
        tls.flush().await.map_err(AdbError::from)?;

        let encrypted_guid = read_pairing_packet(&mut tls, PACKET_PEER_INFO).await?;
        let decrypted_guid = cipher.decrypt(&encrypted_guid)?;
        let guid = parse_guid_peer_info(&decrypted_guid)?;

        let _ = tls.shutdown().await;
        Ok(guid)
    })
    .await
    .map_err(|_| AdbError::Timeout)?
}

async fn read_pairing_packet<R: AsyncRead + Unpin>(
    reader: &mut R,
    expected_type: u8,
) -> Result<Vec<u8>, AdbError> {
    let mut header = [0u8; PAIRING_HEADER_LEN];
    reader.read_exact(&mut header).await.map_err(AdbError::from)?;
    let payload_len = decode_pairing_header(&header, expected_type)?;
    let mut payload = vec![0u8; payload_len];
    reader.read_exact(&mut payload).await.map_err(AdbError::from)?;
    Ok(payload)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::adb::identity::{AdbIdentityVault, VAULT_KEK_LEN};
    use crate::adb::spake2::{
        ADB_CLIENT_NAME, ADB_SERVER_NAME, PEER_ADB_DEVICE_GUID, PEER_ADB_RSA_PUB_KEY,
        PEER_INFO_SIZE, Spake2Role,
    };
    use rustls::ServerConfig;
    use rustls_pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
    use std::sync::Arc;
    use std::time::{SystemTime, UNIX_EPOCH};
    use tokio::net::TcpListener;
    use tokio_rustls::TlsAcceptor;

    fn temp_vault_path(tag: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("gb_adb_pair_{tag}_{nanos}.vault"))
    }

    #[tokio::test]
    async fn loopback_tls13_spake2_pairing_succeeds() {
        let client_path = temp_vault_path("client");
        let server_path = temp_vault_path("server");
        let kek = [0x33u8; VAULT_KEK_LEN];

        let client_vault = AdbIdentityVault::open_or_create(&client_path, &kek).unwrap();
        let server_vault = AdbIdentityVault::open_or_create(&server_path, &kek).unwrap();

        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let server_cfg = ServerConfig::builder_with_provider(provider)
            .with_protocol_versions(&[&rustls::version::TLS13])
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(
                vec![CertificateDer::from(server_vault.cert_der().to_vec())],
                PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(server_vault.pkcs8_der().to_vec())),
            )
            .unwrap();
        let acceptor = TlsAcceptor::from(Arc::new(server_cfg));

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let expected_pub = client_vault.public_key_cstr().unwrap();

        let server_task = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let mut tls = acceptor.accept(tcp).await.unwrap();
            let exporter = tls
                .get_ref()
                .1
                .export_keying_material([0u8; TLS_EXPORTER_LEN], TLS_EXPORTER_LABEL, None)
                .unwrap();
            let secret = build_pairing_secret("748291", &exporter).unwrap();
            let mut bob = Spake2Context::new(Spake2Role::Bob, ADB_SERVER_NAME, ADB_CLIENT_NAME);
            let bob_msg = bob.generate_message(&secret).unwrap();

            let alice_msg = read_pairing_packet(&mut tls, PACKET_SPAKE2_MSG).await.unwrap();
            let bob_wire = encode_pairing_packet(PACKET_SPAKE2_MSG, &bob_msg).unwrap();
            tls.write_all(&bob_wire).await.unwrap();
            tls.flush().await.unwrap();

            let shared = bob.process_message(&alice_msg).unwrap();
            let mut cipher = PairingCipher::from_shared_secret(shared.as_ref()).unwrap();

            let enc_pub = read_pairing_packet(&mut tls, PACKET_PEER_INFO).await.unwrap();
            let dec_pub = cipher.decrypt(&enc_pub).unwrap();
            assert_eq!(dec_pub[0], PEER_ADB_RSA_PUB_KEY);
            assert!(dec_pub[1..].starts_with(&expected_pub));

            let mut guid_peer = [0u8; PEER_INFO_SIZE];
            guid_peer[0] = PEER_ADB_DEVICE_GUID;
            let guid = b"adb-test-guid-987654";
            guid_peer[1..1 + guid.len()].copy_from_slice(guid);
            let enc_guid = cipher.encrypt(&guid_peer).unwrap();
            let guid_wire = encode_pairing_packet(PACKET_PEER_INFO, &enc_guid).unwrap();
            tls.write_all(&guid_wire).await.unwrap();
            tls.flush().await.unwrap();
            let _ = tls.shutdown().await;
        });

        let guid = pair_wireless_adb(
            port,
            "748291",
            client_vault.cert_der(),
            client_vault.pkcs8_der(),
            &client_vault.public_key_cstr().unwrap(),
            Duration::from_secs(5),
        )
        .await
        .expect("pairing should succeed");
        server_task.await.unwrap();
        assert_eq!(guid, "adb-test-guid-987654");

        let _ = std::fs::remove_file(&client_path);
        let _ = std::fs::remove_file(&server_path);
    }
}
