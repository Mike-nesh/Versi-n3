use crate::adb::error::AdbError;
use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use rand_core::OsRng;
use rcgen::{date_time_ymd, CertificateParams, DistinguishedName, DnType, KeyPair, PKCS_RSA_SHA256};
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::constant_time::verify_slices_are_equal;
use ring::digest::{digest, SHA256};
use ring::rand::{SecureRandom, SystemRandom};
use rsa::pkcs8::{DecodePrivateKey, DecodePublicKey, EncodePrivateKey};
use rsa::traits::PublicKeyParts;
use rsa::{BigUint, Pkcs1v15Sign, RsaPrivateKey, RsaPublicKey};
use rustls_pki_types::{PrivateKeyDer, PrivatePkcs8KeyDer};
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use zeroize::Zeroizing;

pub(crate) const MIN_ADB_PORT: u16 = 1_024;
pub(crate) const INITIAL_ENROLLMENT_WINDOW_MS: i64 = 120_000;
pub(crate) const MAX_BACKWARD_WALL_SKEW_MS: i64 = 5_000;
pub(crate) const VAULT_KEK_LEN: usize = 32;

const VAULT_MAGIC: &[u8; 4] = b"GBA1";
const VAULT_VERSION: u8 = 1;
const VAULT_AAD: &[u8] = b"com.thapp.gamebooster/adb-vault-v1";
const VAULT_NONCE_LEN: usize = 12;
const MAX_VAULT_FILE_BYTES: usize = 65_536;
const MAX_CERT_DER_BYTES: usize = 32_768;
const RSA_KEY_BITS: usize = 2048;
const RSA_PUB_EXPONENT: u32 = 65_537;
const ADB_PUBLIC_KEY_SUFFIX: &str = " gamebooster@android";

/// ASN.1 DER DigestInfo prefix for SHA-1 used by Android legacy ADB `AUTH` token signing.
const SHA1_DIGEST_INFO_PREFIX: [u8; 15] = [
    0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
];

#[derive(Debug, Clone)]
pub(crate) struct AdbVaultMetadata {
    pub(crate) paired_guid: Option<String>,
    pub(crate) pinned_server_sha256: Option<[u8; 32]>,
    pub(crate) last_verified_port: Option<u16>,
    pub(crate) enroll_issued_wall_ms: i64,
    pub(crate) enroll_boot_count: i32,
}

impl Default for AdbVaultMetadata {
    fn default() -> Self {
        Self {
            paired_guid: None,
            pinned_server_sha256: None,
            last_verified_port: None,
            enroll_issued_wall_ms: -1,
            enroll_boot_count: -1,
        }
    }
}

pub(crate) struct AdbIdentityVault {
    vault_path: PathBuf,
    kek: Zeroizing<[u8; VAULT_KEK_LEN]>,
    private_key: RsaPrivateKey,
    pkcs8_der: Zeroizing<Vec<u8>>,
    cert_der: Vec<u8>,
    meta: AdbVaultMetadata,
}

impl AdbIdentityVault {
    pub(crate) fn open_or_create(
        vault_path: impl AsRef<Path>,
        kek: &[u8; VAULT_KEK_LEN],
    ) -> Result<Self, AdbError> {
        let path = vault_path.as_ref().to_path_buf();
        if path.exists() {
            return Self::load(path, kek);
        }

        let (private_key, pkcs8_der, cert_der) = generate_rsa2048_identity()?;
        let vault = Self {
            vault_path: path,
            kek: Zeroizing::new(*kek),
            private_key,
            pkcs8_der,
            cert_der,
            meta: AdbVaultMetadata::default(),
        };
        vault.persist()?;
        Ok(vault)
    }

    fn load(path: PathBuf, kek: &[u8; VAULT_KEK_LEN]) -> Result<Self, AdbError> {
        let raw = fs::read(&path).map_err(|err| AdbError::VaultIo(err.to_string()))?;
        if raw.len() < 4 + 1 + VAULT_NONCE_LEN + 4 + AES_256_GCM.tag_len() + 4
            || raw.len() > MAX_VAULT_FILE_BYTES
        {
            return Err(AdbError::VaultCorrupt("vault file size out of range"));
        }
        if &raw[0..4] != VAULT_MAGIC || raw[4] != VAULT_VERSION {
            return Err(AdbError::VaultCorrupt("unrecognized vault header"));
        }

        let crc_offset = raw.len() - 4;
        let expected_crc = u32::from_le_bytes([
            raw[crc_offset],
            raw[crc_offset + 1],
            raw[crc_offset + 2],
            raw[crc_offset + 3],
        ]);
        if crc32fast::hash(&raw[..crc_offset]) != expected_crc {
            return Err(AdbError::VaultCorrupt("vault CRC32 integrity failure"));
        }

        let mut nonce_bytes = [0u8; VAULT_NONCE_LEN];
        nonce_bytes.copy_from_slice(&raw[5..17]);
        let ct_len = u32::from_le_bytes([raw[17], raw[18], raw[19], raw[20]]) as usize;
        if 21 + ct_len != crc_offset {
            return Err(AdbError::VaultCorrupt("vault ciphertext length mismatch"));
        }

        let unbound = UnboundKey::new(&AES_256_GCM, kek)
            .map_err(|_| AdbError::VaultCrypto("invalid vault KEK"))?;
        let key = LessSafeKey::new(unbound);
        let mut plaintext = Zeroizing::new(raw[21..21 + ct_len].to_vec());
        let plain_len = key
            .open_in_place(
                Nonce::assume_unique_for_key(nonce_bytes),
                Aad::from(VAULT_AAD),
                plaintext.as_mut(),
            )
            .map_err(|_| AdbError::VaultCrypto("vault AEAD authentication failed"))?
            .len();
        plaintext.truncate(plain_len);

        let (pkcs8_der, cert_der, meta) = decode_vault_payload(&plaintext)?;
        let private_key = RsaPrivateKey::from_pkcs8_der(pkcs8_der.as_slice())
            .map_err(|_| AdbError::VaultCorrupt("corrupt RSA PKCS#8 private key"))?;
        if private_key.n().bits() != RSA_KEY_BITS {
            return Err(AdbError::VaultCorrupt("stored RSA key is not 2048-bit"));
        }
        verify_cert_matches_private_key(&cert_der, &private_key)?;

        Ok(Self {
            vault_path: path,
            kek: Zeroizing::new(*kek),
            private_key,
            pkcs8_der,
            cert_der,
            meta,
        })
    }

    pub(crate) fn persist(&self) -> Result<(), AdbError> {
        let payload = encode_vault_payload(&self.pkcs8_der, &self.cert_der, &self.meta)?;

        let mut nonce_bytes = [0u8; VAULT_NONCE_LEN];
        SystemRandom::new()
            .fill(&mut nonce_bytes)
            .map_err(|_| AdbError::VaultCrypto("vault CSPRNG failure"))?;

        let unbound = UnboundKey::new(&AES_256_GCM, self.kek.as_ref())
            .map_err(|_| AdbError::VaultCrypto("invalid vault KEK"))?;
        let key = LessSafeKey::new(unbound);
        let mut ciphertext = payload.to_vec();
        key.seal_in_place_append_tag(
            Nonce::assume_unique_for_key(nonce_bytes),
            Aad::from(VAULT_AAD),
            &mut ciphertext,
        )
        .map_err(|_| AdbError::VaultCrypto("vault AEAD encryption failed"))?;

        let mut wire = Vec::with_capacity(21 + ciphertext.len() + 4);
        wire.extend_from_slice(VAULT_MAGIC);
        wire.push(VAULT_VERSION);
        wire.extend_from_slice(&nonce_bytes);
        wire.extend_from_slice(&(ciphertext.len() as u32).to_le_bytes());
        wire.extend_from_slice(&ciphertext);
        let crc = crc32fast::hash(&wire);
        wire.extend_from_slice(&crc.to_le_bytes());

        write_file_atomically(&self.vault_path, &wire)
    }

    pub(crate) fn cert_der(&self) -> &[u8] {
        &self.cert_der
    }

    pub(crate) fn pkcs8_der(&self) -> &[u8] {
        self.pkcs8_der.as_slice()
    }

    pub(crate) fn public_key_cstr(&self) -> Result<Vec<u8>, AdbError> {
        let pub_key = RsaPublicKey::from(&self.private_key);
        let mut text = encode_adb_public_key(&pub_key)?;
        text.push('\0');
        Ok(text.into_bytes())
    }

    pub(crate) fn sign_legacy_auth_token(&self, token20: &[u8]) -> Result<Vec<u8>, AdbError> {
        if token20.len() != 20 {
            return Err(AdbError::InvalidInput("legacy ADB AUTH token must be 20 bytes"));
        }
        let mut digest_info = Zeroizing::new([0u8; 35]);
        digest_info[0..15].copy_from_slice(&SHA1_DIGEST_INFO_PREFIX);
        digest_info[15..35].copy_from_slice(token20);
        self.private_key
            .sign(Pkcs1v15Sign::new_unprefixed(), digest_info.as_ref())
            .map_err(|_| AdbError::VaultCrypto("legacy ADB RSA signing failed"))
    }

    pub(crate) fn paired_guid(&self) -> Option<&str> {
        self.meta.paired_guid.as_deref()
    }

    pub(crate) fn pinned_server_sha256(&self) -> Option<[u8; 32]> {
        self.meta.pinned_server_sha256
    }

    pub(crate) fn last_verified_port(&self) -> Option<u16> {
        let port = self.meta.last_verified_port?;
        if port >= MIN_ADB_PORT
            && self.meta.paired_guid.is_some()
            && self.meta.pinned_server_sha256.is_some()
        {
            Some(port)
        } else {
            None
        }
    }

    pub(crate) fn clear_enrollment_window(&mut self) -> Result<(), AdbError> {
        self.meta.enroll_issued_wall_ms = -1;
        self.meta.enroll_boot_count = -1;
        self.persist()
    }

    pub(crate) fn is_enrollment_window_open(
        &mut self,
        now_wall_ms: i64,
        current_boot_count: i32,
    ) -> Result<bool, AdbError> {
        if self.meta.paired_guid.is_none() || self.meta.pinned_server_sha256.is_some() {
            return Ok(false);
        }
        if self.meta.enroll_issued_wall_ms <= 0 {
            return Ok(false);
        }
        if self.meta.enroll_boot_count >= 0
            && current_boot_count >= 0
            && self.meta.enroll_boot_count != current_boot_count
        {
            self.clear_enrollment_window()?;
            return Ok(false);
        }
        let delta = now_wall_ms.saturating_sub(self.meta.enroll_issued_wall_ms);
        let valid = (-MAX_BACKWARD_WALL_SKEW_MS..INITIAL_ENROLLMENT_WINDOW_MS).contains(&delta);
        if !valid {
            self.clear_enrollment_window()?;
        }
        Ok(valid)
    }

    pub(crate) fn complete_pairing(
        &mut self,
        guid: &str,
        now_wall_ms: i64,
        boot_count: i32,
    ) -> Result<(), AdbError> {
        validate_guid(guid)?;
        self.meta.paired_guid = Some(guid.to_string());
        self.meta.pinned_server_sha256 = None;
        self.meta.last_verified_port = None;
        self.meta.enroll_issued_wall_ms = now_wall_ms;
        self.meta.enroll_boot_count = boot_count;
        self.persist()
    }

    pub(crate) fn pin_verified_server(&mut self, fingerprint: [u8; 32]) -> Result<(), AdbError> {
        if self.meta.paired_guid.is_none() {
            return Err(AdbError::PairingRequired);
        }
        if let Some(existing) = self.meta.pinned_server_sha256 {
            if verify_slices_are_equal(&existing, &fingerprint).is_err() {
                return Err(AdbError::ServerIdentityChanged);
            }
            self.meta.enroll_issued_wall_ms = -1;
            self.meta.enroll_boot_count = -1;
            return self.persist();
        }
        self.meta.pinned_server_sha256 = Some(fingerprint);
        self.meta.enroll_issued_wall_ms = -1;
        self.meta.enroll_boot_count = -1;
        self.persist()
    }

    pub(crate) fn remember_verified_port(&mut self, port: u16) -> Result<(), AdbError> {
        if port < MIN_ADB_PORT {
            return Err(AdbError::InvalidInput("ADB port must be >= 1024"));
        }
        if self.meta.paired_guid.is_none() || self.meta.pinned_server_sha256.is_none() {
            return Err(AdbError::PairingRequired);
        }
        self.meta.last_verified_port = Some(port);
        self.persist()
    }
}

/// Encodes an RSA-2048 public key into AOSP ADB's 524-byte Montgomery representation + Base64.
pub(crate) fn encode_adb_public_key(key: &RsaPublicKey) -> Result<String, AdbError> {
    let n = key.n();
    if n.bits() != RSA_KEY_BITS || key.e() != &BigUint::from(RSA_PUB_EXPONENT) {
        return Err(AdbError::InvalidInput(
            "ADB host key must be RSA-2048 with exponent 65537",
        ));
    }

    let n_le = n.to_bytes_le();
    if n_le.len() > 256 || n_le.len() < 4 {
        return Err(AdbError::VaultCrypto("unexpected RSA modulus byte length"));
    }
    let n0 = u32::from_le_bytes([n_le[0], n_le[1], n_le[2], n_le[3]]);
    if (n0 & 1) == 0 {
        return Err(AdbError::VaultCrypto("RSA modulus must be odd"));
    }
    let n0inv = 0u32.wrapping_sub(mod_inv_2_32(n0));

    let rr = (BigUint::from(1u32) << 4096usize) % n;
    let rr_le = rr.to_bytes_le();
    if rr_le.len() > 256 {
        return Err(AdbError::VaultCrypto("unexpected Montgomery R^2 length"));
    }

    let mut out = [0u8; 524];
    out[0..4].copy_from_slice(&64u32.to_le_bytes());
    out[4..8].copy_from_slice(&n0inv.to_le_bytes());
    out[8..8 + n_le.len()].copy_from_slice(&n_le);
    out[264..264 + rr_le.len()].copy_from_slice(&rr_le);
    out[520..524].copy_from_slice(&RSA_PUB_EXPONENT.to_le_bytes());

    let mut encoded = BASE64_STANDARD.encode(out);
    encoded.push_str(ADB_PUBLIC_KEY_SUFFIX);
    Ok(encoded)
}

/// Verifies an ADB TLS server X.509 certificate DER: checks RSA >= 2048-bit key strength and
/// constant-time SHA-256 fingerprint pinning (ignoring expired self-signed adbd certs per AOSP).
pub(crate) fn verify_server_certificate_der(
    cert_der: &[u8],
    expected_sha256: Option<&[u8; 32]>,
) -> Result<[u8; 32], AdbError> {
    if cert_der.is_empty() || cert_der.len() > MAX_CERT_DER_BYTES {
        return Err(AdbError::TlsHandshake("invalid ADB server certificate size".to_string()));
    }
    let spki = extract_x509_spki_der(cert_der)
        .ok_or_else(|| AdbError::TlsHandshake("malformed X.509 server certificate".to_string()))?;
    let rsa_pub = RsaPublicKey::from_public_key_der(spki)
        .map_err(|_| AdbError::TlsHandshake("ADB server certificate must use RSA".to_string()))?;
    if rsa_pub.n().bits() < RSA_KEY_BITS {
        return Err(AdbError::TlsHandshake("ADB server RSA key weaker than 2048 bits".to_string()));
    }

    let sha = digest(&SHA256, cert_der);
    let mut actual = [0u8; 32];
    actual.copy_from_slice(sha.as_ref());
    if let Some(expected) = expected_sha256 {
        if verify_slices_are_equal(&actual, expected).is_err() {
            return Err(AdbError::ServerIdentityChanged);
        }
    }
    Ok(actual)
}

fn generate_rsa2048_identity() -> Result<(RsaPrivateKey, Zeroizing<Vec<u8>>, Vec<u8>), AdbError> {
    let mut rng = OsRng;
    let private_key = RsaPrivateKey::new(&mut rng, RSA_KEY_BITS)
        .map_err(|_| AdbError::VaultCrypto("RSA-2048 key generation failed"))?;
    let pkcs8_doc = private_key
        .to_pkcs8_der()
        .map_err(|_| AdbError::VaultCrypto("PKCS#8 encoding failed"))?;
    let pkcs8_der = Zeroizing::new(pkcs8_doc.as_bytes().to_vec());

    let priv_der = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(pkcs8_der.as_slice()));
    let rcgen_key = KeyPair::from_der_and_sign_algo(&priv_der, &PKCS_RSA_SHA256)
        .map_err(|_| AdbError::VaultCrypto("rcgen RSA key import failed"))?;

    let mut params = CertificateParams::default();
    let mut dn = DistinguishedName::new();
    dn.push(DnType::CommonName, "Gamebooster ADB TLS");
    dn.push(DnType::OrganizationName, "Android");
    params.distinguished_name = dn;
    params.not_before = date_time_ymd(2024, 1, 1);
    params.not_after = date_time_ymd(2039, 1, 1);

    let cert = params
        .self_signed(&rcgen_key)
        .map_err(|_| AdbError::VaultCrypto("X.509 self-signed certificate generation failed"))?;
    let cert_der = cert.der().as_ref().to_vec();
    Ok((private_key, pkcs8_der, cert_der))
}

fn verify_cert_matches_private_key(
    cert_der: &[u8],
    private_key: &RsaPrivateKey,
) -> Result<(), AdbError> {
    let spki = extract_x509_spki_der(cert_der)
        .ok_or(AdbError::VaultCorrupt("stored X.509 certificate is malformed"))?;
    let cert_pub = RsaPublicKey::from_public_key_der(spki)
        .map_err(|_| AdbError::VaultCorrupt("stored X.509 public key is not RSA"))?;
    let expected_pub = RsaPublicKey::from(private_key);
    if cert_pub.n() != expected_pub.n() || cert_pub.e() != expected_pub.e() {
        return Err(AdbError::VaultCorrupt("stored X.509 certificate does not match RSA key"));
    }
    Ok(())
}

fn validate_guid(guid: &str) -> Result<(), AdbError> {
    if !(8..=128).contains(&guid.len())
        || !guid
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
    {
        return Err(AdbError::InvalidInput("invalid ADB paired device GUID"));
    }
    Ok(())
}

fn mod_inv_2_32(n0: u32) -> u32 {
    let mut inv = 1u32;
    for _ in 0..5 {
        inv = inv.wrapping_mul(2u32.wrapping_sub(n0.wrapping_mul(inv)));
    }
    inv
}

fn encode_vault_payload(
    pkcs8_der: &[u8],
    cert_der: &[u8],
    meta: &AdbVaultMetadata,
) -> Result<Zeroizing<Vec<u8>>, AdbError> {
    let guid_bytes = meta.paired_guid.as_deref().unwrap_or("").as_bytes();
    if guid_bytes.len() > u16::MAX as usize {
        return Err(AdbError::InvalidInput("paired GUID too long"));
    }
    let mut out = Zeroizing::new(Vec::with_capacity(
        4 + pkcs8_der.len() + 4 + cert_der.len() + 2 + guid_bytes.len() + 1 + 32 + 2 + 8 + 4,
    ));
    out.extend_from_slice(&(pkcs8_der.len() as u32).to_le_bytes());
    out.extend_from_slice(pkcs8_der);
    out.extend_from_slice(&(cert_der.len() as u32).to_le_bytes());
    out.extend_from_slice(cert_der);
    out.extend_from_slice(&(guid_bytes.len() as u16).to_le_bytes());
    out.extend_from_slice(guid_bytes);
    match meta.pinned_server_sha256 {
        Some(pin) => {
            out.push(1);
            out.extend_from_slice(&pin);
        }
        None => out.push(0),
    }
    out.extend_from_slice(&meta.last_verified_port.unwrap_or(0).to_le_bytes());
    out.extend_from_slice(&meta.enroll_issued_wall_ms.to_le_bytes());
    out.extend_from_slice(&meta.enroll_boot_count.to_le_bytes());
    Ok(out)
}

fn decode_vault_payload(
    data: &[u8],
) -> Result<(Zeroizing<Vec<u8>>, Vec<u8>, AdbVaultMetadata), AdbError> {
    let mut cursor = 0usize;

    let pkcs8_len = take_u32(data, &mut cursor)? as usize;
    if pkcs8_len == 0 || pkcs8_len > 16_384 {
        return Err(AdbError::VaultCorrupt("invalid PKCS#8 length in vault"));
    }
    let pkcs8_der = Zeroizing::new(take_slice(data, &mut cursor, pkcs8_len)?.to_vec());

    let cert_len = take_u32(data, &mut cursor)? as usize;
    if cert_len == 0 || cert_len > MAX_CERT_DER_BYTES {
        return Err(AdbError::VaultCorrupt("invalid certificate length in vault"));
    }
    let cert_der = take_slice(data, &mut cursor, cert_len)?.to_vec();

    let guid_len = take_u16(data, &mut cursor)? as usize;
    let paired_guid = if guid_len == 0 {
        None
    } else {
        let raw_guid = take_slice(data, &mut cursor, guid_len)?;
        let guid = std::str::from_utf8(raw_guid)
            .map_err(|_| AdbError::VaultCorrupt("invalid UTF-8 GUID in vault"))?;
        validate_guid(guid).map_err(|_| AdbError::VaultCorrupt("malformed GUID in vault"))?;
        Some(guid.to_string())
    };

    let has_pin = take_u8(data, &mut cursor)?;
    let pinned_server_sha256 = match has_pin {
        0 => None,
        1 => {
            let pin_slice = take_slice(data, &mut cursor, 32)?;
            let mut pin = [0u8; 32];
            pin.copy_from_slice(pin_slice);
            Some(pin)
        }
        _ => return Err(AdbError::VaultCorrupt("invalid pin flag in vault")),
    };

    let raw_port = take_u16(data, &mut cursor)?;
    let last_verified_port = if raw_port >= MIN_ADB_PORT {
        Some(raw_port)
    } else {
        None
    };
    let enroll_issued_wall_ms = take_i64(data, &mut cursor)?;
    let enroll_boot_count = take_i32(data, &mut cursor)?;

    if cursor != data.len() {
        return Err(AdbError::VaultCorrupt("trailing bytes in vault payload"));
    }

    Ok((
        pkcs8_der,
        cert_der,
        AdbVaultMetadata {
            paired_guid,
            pinned_server_sha256,
            last_verified_port,
            enroll_issued_wall_ms,
            enroll_boot_count,
        },
    ))
}

fn take_slice<'a>(data: &'a [u8], cursor: &mut usize, len: usize) -> Result<&'a [u8], AdbError> {
    let end = cursor
        .checked_add(len)
        .ok_or(AdbError::VaultCorrupt("vault cursor overflow"))?;
    if end > data.len() {
        return Err(AdbError::VaultCorrupt("truncated vault payload"));
    }
    let slice = &data[*cursor..end];
    *cursor = end;
    Ok(slice)
}

fn take_u8(data: &[u8], cursor: &mut usize) -> Result<u8, AdbError> {
    Ok(take_slice(data, cursor, 1)?[0])
}

fn take_u16(data: &[u8], cursor: &mut usize) -> Result<u16, AdbError> {
    let b = take_slice(data, cursor, 2)?;
    Ok(u16::from_le_bytes([b[0], b[1]]))
}

fn take_u32(data: &[u8], cursor: &mut usize) -> Result<u32, AdbError> {
    let b = take_slice(data, cursor, 4)?;
    Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
}

fn take_i32(data: &[u8], cursor: &mut usize) -> Result<i32, AdbError> {
    let b = take_slice(data, cursor, 4)?;
    Ok(i32::from_le_bytes([b[0], b[1], b[2], b[3]]))
}

fn take_i64(data: &[u8], cursor: &mut usize) -> Result<i64, AdbError> {
    let b = take_slice(data, cursor, 8)?;
    Ok(i64::from_le_bytes([
        b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7],
    ]))
}

fn write_file_atomically(path: &Path, bytes: &[u8]) -> Result<(), AdbError> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|err| AdbError::VaultIo(err.to_string()))?;
    }
    let tmp_name = format!(
        ".{}.tmp",
        path.file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("adb_vault")
    );
    let tmp_path = path.with_file_name(tmp_name);

    let mut file = create_restricted_file(&tmp_path)?;
    file.write_all(bytes)
        .map_err(|err| AdbError::VaultIo(err.to_string()))?;
    file.sync_all()
        .map_err(|err| AdbError::VaultIo(err.to_string()))?;
    drop(file);

    fs::rename(&tmp_path, path).map_err(|err| {
        let _ = fs::remove_file(&tmp_path);
        AdbError::VaultIo(err.to_string())
    })
}

#[cfg(unix)]
fn create_restricted_file(path: &Path) -> Result<File, AdbError> {
    use std::os::unix::fs::OpenOptionsExt;
    OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(path)
        .map_err(|err| AdbError::VaultIo(err.to_string()))
}

#[cfg(not(unix))]
fn create_restricted_file(path: &Path) -> Result<File, AdbError> {
    OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(path)
        .map_err(|err| AdbError::VaultIo(err.to_string()))
}

/// Walks an X.509 Certificate DER SEQUENCE and returns the raw SubjectPublicKeyInfo TLV slice.
fn extract_x509_spki_der(cert_der: &[u8]) -> Option<&[u8]> {
    let (cert_tag, cert_val, cert_rest) = read_der_tlv(cert_der)?;
    if cert_tag != 0x30 || !cert_rest.is_empty() {
        return None;
    }
    let (tbs_tag, mut tbs_val, _) = read_der_tlv(cert_val)?;
    if tbs_tag != 0x30 {
        return None;
    }
    // Optional [0] EXPLICIT version
    let (first_tag, _, rest_after_first) = read_der_tlv(tbs_val)?;
    if first_tag == 0xa0 {
        tbs_val = rest_after_first;
    }
    // Skip: serialNumber, signature, issuer, validity, subject (5 elements)
    for _ in 0..5 {
        let (_, _, rest) = read_der_tlv(tbs_val)?;
        tbs_val = rest;
    }
    let (spki_tag, _, rest_after_spki) = read_der_tlv(tbs_val)?;
    if spki_tag != 0x30 {
        return None;
    }
    let spki_len = tbs_val.len().checked_sub(rest_after_spki.len())?;
    Some(&tbs_val[..spki_len])
}

fn read_der_tlv(input: &[u8]) -> Option<(u8, &[u8], &[u8])> {
    let &tag = input.first()?;
    let &len_byte = input.get(1)?;
    let (header_len, value_len) = if (len_byte & 0x80) == 0 {
        (2usize, usize::from(len_byte))
    } else {
        let num_octets = usize::from(len_byte & 0x7f);
        if num_octets == 0 || num_octets > 4 || input.len() < 2 + num_octets {
            return None;
        }
        let mut len = 0usize;
        for &b in &input[2..2 + num_octets] {
            len = (len << 8) | usize::from(b);
        }
        (2 + num_octets, len)
    };
    let end = header_len.checked_add(value_len)?;
    if end > input.len() {
        return None;
    }
    Some((tag, &input[header_len..end], &input[end..]))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_temp_vault(name: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("gb_adb_test_{name}_{nanos}.vault"))
    }

    #[test]
    fn generates_identity_encodes_adb_key_signs_legacy_and_persists_vault() {
        let path = unique_temp_vault("roundtrip");
        let kek = [0x5au8; VAULT_KEK_LEN];

        let mut vault = AdbIdentityVault::open_or_create(&path, &kek).expect("create vault");

        let pub_cstr = vault.public_key_cstr().expect("encode pub key");
        assert_eq!(pub_cstr.last(), Some(&0u8));
        let pub_str = std::str::from_utf8(&pub_cstr[..pub_cstr.len() - 1]).unwrap();
        assert!(pub_str.ends_with(ADB_PUBLIC_KEY_SUFFIX));
        let b64_part = pub_str.strip_suffix(ADB_PUBLIC_KEY_SUFFIX).unwrap();
        let raw_key = BASE64_STANDARD.decode(b64_part).unwrap();
        assert_eq!(raw_key.len(), 524);
        assert_eq!(u32::from_le_bytes([raw_key[0], raw_key[1], raw_key[2], raw_key[3]]), 64);
        assert_eq!(
            u32::from_le_bytes([raw_key[520], raw_key[521], raw_key[522], raw_key[523]]),
            65_537
        );

        // Verify legacy AUTH token signature with public key
        let token = [0xabu8; 20];
        let sig = vault.sign_legacy_auth_token(&token).expect("sign token");
        let mut digest_info = [0u8; 35];
        digest_info[0..15].copy_from_slice(&SHA1_DIGEST_INFO_PREFIX);
        digest_info[15..35].copy_from_slice(&token);
        let pub_key = RsaPublicKey::from(&vault.private_key);
        pub_key
            .verify(Pkcs1v15Sign::new_unprefixed(), &digest_info, &sig)
            .expect("legacy signature must verify");

        // Verify self-signed cert parses cleanly and matches SHA-256 pinning
        let fp = verify_server_certificate_der(vault.cert_der(), None).expect("cert valid");
        assert_eq!(
            verify_server_certificate_der(vault.cert_der(), Some(&fp)).unwrap(),
            fp
        );
        let mut wrong_fp = fp;
        wrong_fp[0] ^= 0xff;
        assert_eq!(
            verify_server_certificate_der(vault.cert_der(), Some(&wrong_fp)).unwrap_err(),
            AdbError::ServerIdentityChanged
        );

        // Pairing + TOFU pin + port persistence round-trip
        vault.complete_pairing("adb-device-guid-01", 1_000_000, 7).unwrap();
        assert!(vault.is_enrollment_window_open(1_010_000, 7).unwrap());
        vault.pin_verified_server(fp).unwrap();
        vault.remember_verified_port(41235).unwrap();

        let reloaded = AdbIdentityVault::open_or_create(&path, &kek).expect("reload vault");
        assert_eq!(reloaded.paired_guid(), Some("adb-device-guid-01"));
        assert_eq!(reloaded.pinned_server_sha256(), Some(fp));
        assert_eq!(reloaded.last_verified_port(), Some(41235));
        assert_eq!(reloaded.cert_der(), vault.cert_der());

        // Wrong KEK fails AEAD authentication
        let wrong_kek = [0x99u8; VAULT_KEK_LEN];
        assert!(matches!(
            AdbIdentityVault::open_or_create(&path, &wrong_kek),
            Err(AdbError::VaultCrypto(_))
        ));

        let _ = fs::remove_file(&path);
    }
}
