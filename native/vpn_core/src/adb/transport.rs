use crate::adb::error::AdbError;
use crate::adb::identity::{verify_server_certificate_der, MIN_ADB_PORT};
use crate::adb::wire::{
    AdbFrame, AdbFrameDecoder, ABSOLUTE_MAX_DATA, ADB_VERSION, ADB_VERSION_MIN, AUTH_RSAPUBLICKEY,
    AUTH_SIGNATURE, AUTH_TOKEN, CMD_AUTH, CMD_CNXN, CMD_STLS, LOCAL_MAX_DATA,
};
use bytes::{Bytes, BytesMut};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{verify_tls13_signature, WebPkiSupportedAlgorithms};
use rustls::{
    CertificateError, ClientConfig, DigitallySignedStruct, Error as TlsError, PeerIncompatible,
    ProtocolVersion, SignatureScheme,
};
use rustls_pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use std::io;
use std::net::{Ipv4Addr, SocketAddr};
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadBuf};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_rustls::client::TlsStream;
use tokio_rustls::TlsConnector;

pub(crate) const DEFAULT_CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_LEGACY_AUTH_ROUNDS: usize = 6;

pub(crate) enum AdbTransportIo {
    Tls(Box<TlsStream<TcpStream>>),
    Plain(TcpStream),
}

impl AsyncRead for AdbTransportIo {
    fn poll_read(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        match self.get_mut() {
            Self::Tls(stream) => Pin::new(stream.as_mut()).poll_read(cx, buf),
            Self::Plain(stream) => Pin::new(stream).poll_read(cx, buf),
        }
    }
}

impl AsyncWrite for AdbTransportIo {
    fn poll_write(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        match self.get_mut() {
            Self::Tls(stream) => Pin::new(stream.as_mut()).poll_write(cx, buf),
            Self::Plain(stream) => Pin::new(stream).poll_write(cx, buf),
        }
    }

    fn poll_flush(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match self.get_mut() {
            Self::Tls(stream) => Pin::new(stream.as_mut()).poll_flush(cx),
            Self::Plain(stream) => Pin::new(stream).poll_flush(cx),
        }
    }

    fn poll_shutdown(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        match self.get_mut() {
            Self::Tls(stream) => Pin::new(stream.as_mut()).poll_shutdown(cx),
            Self::Plain(stream) => Pin::new(stream).poll_shutdown(cx),
        }
    }
}

pub(crate) struct EstablishedTransport {
    pub(crate) io: AdbTransportIo,
    pub(crate) initial_rx: BytesMut,
    pub(crate) max_remote_data: usize,
    pub(crate) use_checksums: bool,
    pub(crate) server_sha256: Option<[u8; 32]>,
    pub(crate) is_tls: bool,
}

#[derive(Debug)]
pub(crate) struct AdbServerCertVerifier {
    expected_pin: Option<[u8; 32]>,
    observed_sha256: Mutex<Option<[u8; 32]>>,
    identity_changed: AtomicBool,
    algs: WebPkiSupportedAlgorithms,
}

impl AdbServerCertVerifier {
    pub(crate) fn new(expected_pin: Option<[u8; 32]>) -> Self {
        Self {
            expected_pin,
            observed_sha256: Mutex::new(None),
            identity_changed: AtomicBool::new(false),
            algs: rustls::crypto::ring::default_provider().signature_verification_algorithms,
        }
    }

    pub(crate) fn observed_sha256(&self) -> Option<[u8; 32]> {
        self.observed_sha256.lock().ok().and_then(|guard| *guard)
    }

    pub(crate) fn identity_changed(&self) -> bool {
        self.identity_changed.load(Ordering::Acquire)
    }
}

impl ServerCertVerifier for AdbServerCertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, TlsError> {
        match verify_server_certificate_der(end_entity.as_ref(), self.expected_pin.as_ref()) {
            Ok(fp) => {
                if let Ok(mut guard) = self.observed_sha256.lock() {
                    *guard = Some(fp);
                }
                Ok(ServerCertVerified::assertion())
            }
            Err(AdbError::ServerIdentityChanged) => {
                self.identity_changed.store(true, Ordering::Release);
                Err(TlsError::InvalidCertificate(CertificateError::BadSignature))
            }
            Err(_) => Err(TlsError::InvalidCertificate(CertificateError::BadEncoding)),
        }
    }

    fn verify_tls12_signature(
        &self,
        _message: &[u8],
        _cert: &CertificateDer<'_>,
        _dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        Err(TlsError::PeerIncompatible(
            PeerIncompatible::Tls12NotOffered,
        ))
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, TlsError> {
        verify_tls13_signature(message, cert, dss, &self.algs)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algs.supported_schemes()
    }
}

pub(crate) fn build_adb_tls_client_config(
    cert_der: &[u8],
    pkcs8_der: &[u8],
    expected_pin: Option<[u8; 32]>,
) -> Result<(Arc<ClientConfig>, Arc<AdbServerCertVerifier>), AdbError> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = Arc::new(AdbServerCertVerifier::new(expected_pin));
    let certs = vec![CertificateDer::from(cert_der.to_vec())];
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(pkcs8_der.to_vec()));

    let config = ClientConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13])
        .map_err(|err| AdbError::TlsHandshake(err.to_string()))?
        .dangerous()
        .with_custom_certificate_verifier(verifier.clone())
        .with_client_auth_cert(certs, key)
        .map_err(|err| AdbError::TlsHandshake(err.to_string()))?;

    Ok((Arc::new(config), verifier))
}

pub(crate) async fn connect_loopback_tcp(
    port: u16,
    connect_timeout: Duration,
) -> Result<TcpStream, AdbError> {
    if port < MIN_ADB_PORT {
        return Err(AdbError::InvalidInput("ADB port must be >= 1024"));
    }
    let addr = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    let stream = timeout(connect_timeout, TcpStream::connect(addr))
        .await
        .map_err(|_| AdbError::Timeout)?
        .map_err(AdbError::from)?;
    let _ = stream.set_nodelay(true);
    Ok(stream)
}

pub(crate) async fn connect_paired_tls(
    port: u16,
    cert_der: &[u8],
    pkcs8_der: &[u8],
    expected_pin: Option<[u8; 32]>,
    handshake_timeout: Duration,
) -> Result<EstablishedTransport, AdbError> {
    timeout(handshake_timeout, async {
        let mut tcp = connect_loopback_tcp(port, handshake_timeout).await?;

        write_handshake_frame(&mut tcp, &AdbFrame::cnxn_host(), true).await?;

        let mut decoder = AdbFrameDecoder::new();
        let mut rx_buf = BytesMut::with_capacity(1024);
        let invitation = read_handshake_frame(&mut tcp, &mut decoder, &mut rx_buf, false).await?;
        if invitation.command != CMD_STLS {
            return Err(AdbError::Protocol("endpoint is not a secure STLS ADB daemon"));
        }
        if !rx_buf.is_empty() {
            return Err(AdbError::Protocol("unexpected trailing bytes before STLS upgrade"));
        }

        write_handshake_frame(&mut tcp, &AdbFrame::stls(), false).await?;

        let (tls_config, verifier) = build_adb_tls_client_config(cert_der, pkcs8_der, expected_pin)?;
        let connector = TlsConnector::from(tls_config);
        let server_name = ServerName::try_from("localhost")
            .map_err(|_| AdbError::TlsHandshake("invalid localhost SNI".to_string()))?;

        let mut tls_stream = match connector.connect(server_name, tcp).await {
            Ok(stream) => stream,
            Err(err) => {
                if verifier.identity_changed() {
                    return Err(AdbError::ServerIdentityChanged);
                }
                return Err(AdbError::TlsHandshake(err.to_string()));
            }
        };

        if tls_stream.get_ref().1.protocol_version() != Some(ProtocolVersion::TLSv1_3) {
            return Err(AdbError::TlsHandshake("ADB requires TLS 1.3".to_string()));
        }
        let server_sha256 = verifier
            .observed_sha256()
            .ok_or_else(|| AdbError::TlsHandshake("missing ADB server certificate".to_string()))?;

        let mut tls_decoder = AdbFrameDecoder::new();
        let mut tls_rx = BytesMut::with_capacity(1024);
        let cnxn = read_handshake_frame(&mut tls_stream, &mut tls_decoder, &mut tls_rx, false).await?;
        if cnxn.command != CMD_CNXN {
            return Err(AdbError::Protocol("expected CNXN after STLS upgrade"));
        }
        let (max_remote_data, use_checksums) = parse_cnxn_params(&cnxn)?;

        Ok(EstablishedTransport {
            io: AdbTransportIo::Tls(Box::new(tls_stream)),
            initial_rx: tls_rx,
            max_remote_data,
            use_checksums,
            server_sha256: Some(server_sha256),
            is_tls: true,
        })
    })
    .await
    .map_err(|_| AdbError::Timeout)?
}

pub(crate) async fn connect_legacy_rsa<F>(
    port: u16,
    sign_token: F,
    public_key_cstr: &[u8],
    handshake_timeout: Duration,
) -> Result<EstablishedTransport, AdbError>
where
    F: Fn(&[u8]) -> Result<Vec<u8>, AdbError>,
{
    timeout(handshake_timeout, async {
        let mut tcp = connect_loopback_tcp(port, handshake_timeout).await?;
        write_handshake_frame(&mut tcp, &AdbFrame::cnxn_host(), true).await?;

        let mut decoder = AdbFrameDecoder::new();
        let mut rx_buf = BytesMut::with_capacity(1024);
        let mut signature_sent = false;
        let mut pubkey_sent = false;

        for _ in 0..MAX_LEGACY_AUTH_ROUNDS {
            let frame = read_handshake_frame(&mut tcp, &mut decoder, &mut rx_buf, false).await?;
            match frame.command {
                CMD_CNXN => {
                    let (max_remote_data, use_checksums) = parse_cnxn_params(&frame)?;
                    return Ok(EstablishedTransport {
                        io: AdbTransportIo::Plain(tcp),
                        initial_rx: rx_buf,
                        max_remote_data,
                        use_checksums,
                        server_sha256: None,
                        is_tls: false,
                    });
                }
                CMD_AUTH => {
                    if frame.arg0 != AUTH_TOKEN || frame.payload.len() != 20 {
                        return Err(AdbError::AuthRejected);
                    }
                    let (auth_type, payload) = if !signature_sent {
                        signature_sent = true;
                        (AUTH_SIGNATURE, Bytes::from(sign_token(&frame.payload)?))
                    } else if !pubkey_sent {
                        pubkey_sent = true;
                        (AUTH_RSAPUBLICKEY, Bytes::copy_from_slice(public_key_cstr))
                    } else {
                        return Err(AdbError::AuthRejected);
                    };
                    let reply = AdbFrame::new(CMD_AUTH, auth_type, 0, payload);
                    write_handshake_frame(&mut tcp, &reply, true).await?;
                }
                CMD_STLS => {
                    return Err(AdbError::Protocol(
                        "TLS ADB port cannot be downgraded to legacy RSA",
                    ));
                }
                _ => {
                    return Err(AdbError::Protocol("unexpected ADB handshake command"));
                }
            }
        }
        Err(AdbError::AuthRejected)
    })
    .await
    .map_err(|_| AdbError::Timeout)?
}

fn parse_cnxn_params(frame: &AdbFrame) -> Result<(usize, bool), AdbError> {
    let remote_version = frame.arg0;
    let remote_max = frame.arg1 as usize;
    if remote_version < ADB_VERSION_MIN || remote_max == 0 || remote_max > ABSOLUTE_MAX_DATA {
        return Err(AdbError::Protocol("invalid remote ADB version or maxdata"));
    }
    let effective_max = remote_max.min(LOCAL_MAX_DATA);
    let use_checksums = remote_version < ADB_VERSION;
    Ok((effective_max, use_checksums))
}

async fn write_handshake_frame<W: AsyncWrite + Unpin>(
    writer: &mut W,
    frame: &AdbFrame,
    include_checksum: bool,
) -> Result<(), AdbError> {
    let encoded = frame.encode(include_checksum)?;
    writer.write_all(&encoded).await.map_err(AdbError::from)?;
    writer.flush().await.map_err(AdbError::from)?;
    Ok(())
}

async fn read_handshake_frame<R: AsyncRead + Unpin>(
    reader: &mut R,
    decoder: &mut AdbFrameDecoder,
    rx_buf: &mut BytesMut,
    require_checksum: bool,
) -> Result<AdbFrame, AdbError> {
    let mut temp = [0u8; 4096];
    loop {
        if let Some(frame) = decoder.try_decode(rx_buf, require_checksum)? {
            return Ok(frame);
        }
        let n = reader.read(&mut temp).await.map_err(AdbError::from)?;
        if n == 0 {
            return Err(AdbError::StreamClosed);
        }
        rx_buf.extend_from_slice(&temp[..n]);
    }
}
