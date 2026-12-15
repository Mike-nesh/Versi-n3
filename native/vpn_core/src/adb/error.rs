use std::fmt;
use std::io;

pub(crate) const ERR_OK: i32 = 0;
pub(crate) const ERR_INVALID_INPUT: i32 = -1;
pub(crate) const ERR_VAULT_IO: i32 = -2;
pub(crate) const ERR_VAULT_CRYPTO: i32 = -3;
pub(crate) const ERR_VAULT_CORRUPT: i32 = -4;
pub(crate) const ERR_PAIRING_REQUIRED: i32 = -5;
pub(crate) const ERR_ENROLLMENT_EXPIRED: i32 = -6;
pub(crate) const ERR_SERVER_IDENTITY_CHANGED: i32 = -7;
pub(crate) const ERR_RATE_LIMITED: i32 = -8;
pub(crate) const ERR_SPAKE2_FAILED: i32 = -9;
pub(crate) const ERR_TLS_HANDSHAKE: i32 = -10;
pub(crate) const ERR_TLS_EXPORTER: i32 = -11;
pub(crate) const ERR_PROTOCOL: i32 = -12;
pub(crate) const ERR_CHECKSUM: i32 = -13;
pub(crate) const ERR_AUTH_REJECTED: i32 = -14;
pub(crate) const ERR_STREAM_LIMIT: i32 = -15;
pub(crate) const ERR_STREAM_CLOSED: i32 = -16;
pub(crate) const ERR_TIMEOUT: i32 = -17;
pub(crate) const ERR_CONNECT_REFUSED: i32 = -18;
pub(crate) const ERR_IO: i32 = -19;
pub(crate) const ERR_OUTPUT_LIMIT: i32 = -20;
pub(crate) const ERR_SYNC_REJECTED: i32 = -21;
pub(crate) const ERR_DAEMON: i32 = -22;

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum AdbError {
    InvalidInput(&'static str),
    VaultIo(String),
    VaultCrypto(&'static str),
    VaultCorrupt(&'static str),
    PairingRequired,
    EnrollmentExpired,
    ServerIdentityChanged,
    RateLimited,
    Spake2Failed(&'static str),
    TlsHandshake(String),
    TlsExporterUnavailable,
    Protocol(&'static str),
    ChecksumMismatch,
    AuthRejected,
    StreamLimitReached,
    StreamClosed,
    Timeout,
    ConnectRefused(String),
    Io(String),
    OutputLimitExceeded,
    SyncRejected(String),
    DaemonError(String),
}

impl AdbError {
    pub(crate) fn code(&self) -> i32 {
        match self {
            Self::InvalidInput(_) => ERR_INVALID_INPUT,
            Self::VaultIo(_) => ERR_VAULT_IO,
            Self::VaultCrypto(_) => ERR_VAULT_CRYPTO,
            Self::VaultCorrupt(_) => ERR_VAULT_CORRUPT,
            Self::PairingRequired => ERR_PAIRING_REQUIRED,
            Self::EnrollmentExpired => ERR_ENROLLMENT_EXPIRED,
            Self::ServerIdentityChanged => ERR_SERVER_IDENTITY_CHANGED,
            Self::RateLimited => ERR_RATE_LIMITED,
            Self::Spake2Failed(_) => ERR_SPAKE2_FAILED,
            Self::TlsHandshake(_) => ERR_TLS_HANDSHAKE,
            Self::TlsExporterUnavailable => ERR_TLS_EXPORTER,
            Self::Protocol(_) => ERR_PROTOCOL,
            Self::ChecksumMismatch => ERR_CHECKSUM,
            Self::AuthRejected => ERR_AUTH_REJECTED,
            Self::StreamLimitReached => ERR_STREAM_LIMIT,
            Self::StreamClosed => ERR_STREAM_CLOSED,
            Self::Timeout => ERR_TIMEOUT,
            Self::ConnectRefused(_) => ERR_CONNECT_REFUSED,
            Self::Io(_) => ERR_IO,
            Self::OutputLimitExceeded => ERR_OUTPUT_LIMIT,
            Self::SyncRejected(_) => ERR_SYNC_REJECTED,
            Self::DaemonError(_) => ERR_DAEMON,
        }
    }
}

impl fmt::Display for AdbError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidInput(msg) => write!(f, "invalid input: {msg}"),
            Self::VaultIo(msg) => write!(f, "vault I/O error: {msg}"),
            Self::VaultCrypto(msg) => write!(f, "vault crypto error: {msg}"),
            Self::VaultCorrupt(msg) => write!(f, "vault integrity error: {msg}"),
            Self::PairingRequired => write!(f, "ADB pairing is required"),
            Self::EnrollmentExpired => write!(f, "ADB TLS enrollment window expired"),
            Self::ServerIdentityChanged => write!(f, "ADB TLS server identity changed"),
            Self::RateLimited => write!(f, "ADB pairing attempts are rate-limited"),
            Self::Spake2Failed(msg) => write!(f, "SPAKE2 pairing failed: {msg}"),
            Self::TlsHandshake(msg) => write!(f, "TLS 1.3 handshake failed: {msg}"),
            Self::TlsExporterUnavailable => write!(f, "TLS 1.3 keying material exporter unavailable"),
            Self::Protocol(msg) => write!(f, "ADB protocol error: {msg}"),
            Self::ChecksumMismatch => write!(f, "ADB frame checksum mismatch"),
            Self::AuthRejected => write!(f, "ADB authorization rejected"),
            Self::StreamLimitReached => write!(f, "ADB stream limit reached"),
            Self::StreamClosed => write!(f, "ADB stream closed"),
            Self::Timeout => write!(f, "ADB operation timed out"),
            Self::ConnectRefused(msg) => write!(f, "ADB connection refused: {msg}"),
            Self::Io(msg) => write!(f, "ADB I/O error: {msg}"),
            Self::OutputLimitExceeded => write!(f, "ADB shell output limit exceeded"),
            Self::SyncRejected(msg) => write!(f, "ADB sync rejected transfer: {msg}"),
            Self::DaemonError(msg) => write!(f, "daemon error: {msg}"),
        }
    }
}

impl std::error::Error for AdbError {}

impl From<io::Error> for AdbError {
    fn from(value: io::Error) -> Self {
        match value.kind() {
            io::ErrorKind::ConnectionRefused => Self::ConnectRefused(value.to_string()),
            io::ErrorKind::TimedOut => Self::Timeout,
            io::ErrorKind::UnexpectedEof
            | io::ErrorKind::BrokenPipe
            | io::ErrorKind::ConnectionReset
            | io::ErrorKind::ConnectionAborted => Self::StreamClosed,
            _ => Self::Io(value.to_string()),
        }
    }
}
