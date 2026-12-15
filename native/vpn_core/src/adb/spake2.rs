use crate::adb::error::AdbError;
use curve25519_dalek::constants::ED25519_BASEPOINT_POINT;
use curve25519_dalek::edwards::{CompressedEdwardsY, EdwardsPoint};
use curve25519_dalek::scalar::Scalar;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_128_GCM};
use ring::digest::{Context as DigestContext, SHA512};
use ring::hkdf::{KeyType, Salt, HKDF_SHA256};
use ring::rand::{SecureRandom, SystemRandom};
use zeroize::{Zeroize, Zeroizing};

pub(crate) const PAIRING_PROTOCOL_VERSION: u8 = 1;
pub(crate) const PAIRING_HEADER_LEN: usize = 6;
pub(crate) const PACKET_SPAKE2_MSG: u8 = 0;
pub(crate) const PACKET_PEER_INFO: u8 = 1;
pub(crate) const MAX_PAIRING_PAYLOAD: usize = 16_384;
pub(crate) const PEER_INFO_SIZE: usize = 8_192;
pub(crate) const PEER_ADB_RSA_PUB_KEY: u8 = 0;
pub(crate) const PEER_ADB_DEVICE_GUID: u8 = 1;
pub(crate) const TLS_EXPORTER_LABEL: &[u8] = b"adb-label\0";
pub(crate) const TLS_EXPORTER_LEN: usize = 64;

pub(crate) const ADB_CLIENT_NAME: &[u8] = b"adb pair client\0";
pub(crate) const ADB_SERVER_NAME: &[u8] = b"adb pair server\0";
const HKDF_INFO: &[u8] = b"adb pairing_auth aes-128-gcm key";

/// BoringSSL `SPAKE2_CTX` Ed25519 constant M (`spake25519.c`).
const POINT_M_BYTES: [u8; 32] = [
    0x5a, 0xda, 0x7e, 0x4b, 0xf6, 0xdd, 0xd9, 0xad, 0xb6, 0x62, 0x6d, 0x32, 0x13, 0x1c, 0x6b,
    0x5c, 0x51, 0xa1, 0xe3, 0x47, 0xa3, 0x47, 0x8f, 0x53, 0xcf, 0xcf, 0x44, 0x1b, 0x88, 0xee,
    0xd1, 0x2e,
];

/// BoringSSL `SPAKE2_CTX` Ed25519 constant N (`spake25519.c`).
const POINT_N_BYTES: [u8; 32] = [
    0x10, 0xe3, 0xdf, 0x0a, 0xe3, 0x7d, 0x8e, 0x7a, 0x99, 0xb5, 0xfe, 0x74, 0xb4, 0x46, 0x72,
    0x10, 0x3d, 0xbd, 0xdc, 0xbd, 0x06, 0xaf, 0x68, 0x0d, 0x71, 0x32, 0x9a, 0x11, 0x69, 0x3b,
    0xc7, 0x78,
];

#[allow(dead_code)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Spake2Role {
    Alice,
    Bob,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Spake2State {
    Init,
    MsgGenerated,
    KeyGenerated,
}

/// Constant-time Ed25519 SPAKE2 context bit-for-bit compatible with BoringSSL `SPAKE2_CTX`
/// used by AOSP `adbd` wireless pairing.
pub(crate) struct Spake2Context {
    role: Spake2Role,
    state: Spake2State,
    local_name: Vec<u8>,
    remote_name: Vec<u8>,
    private_scalar: Scalar,
    password_hash: [u8; 64],
    password_div8_scalar: Scalar,
    my_message: [u8; 32],
}

impl Drop for Spake2Context {
    fn drop(&mut self) {
        self.local_name.zeroize();
        self.remote_name.zeroize();
        self.private_scalar.zeroize();
        self.password_hash.zeroize();
        self.password_div8_scalar.zeroize();
        self.my_message.zeroize();
    }
}

impl Spake2Context {
    pub(crate) fn new(role: Spake2Role, my_name: &[u8], their_name: &[u8]) -> Self {
        Self {
            role,
            state: Spake2State::Init,
            local_name: my_name.to_vec(),
            remote_name: their_name.to_vec(),
            private_scalar: Scalar::ZERO,
            password_hash: [0u8; 64],
            password_div8_scalar: Scalar::ZERO,
            my_message: [0u8; 32],
        }
    }

    pub(crate) fn new_adb_client() -> Self {
        Self::new(Spake2Role::Alice, ADB_CLIENT_NAME, ADB_SERVER_NAME)
    }

    pub(crate) fn generate_message(&mut self, password: &[u8]) -> Result<[u8; 32], AdbError> {
        let mut random_wide = Zeroizing::new([0u8; 64]);
        SystemRandom::new()
            .fill(random_wide.as_mut())
            .map_err(|_| AdbError::Spake2Failed("CSPRNG failure"))?;
        self.generate_message_with_random(password, &random_wide)
    }

    pub(crate) fn generate_message_with_random(
        &mut self,
        password: &[u8],
        random_wide: &[u8; 64],
    ) -> Result<[u8; 32], AdbError> {
        if self.state != Spake2State::Init {
            return Err(AdbError::Spake2Failed("SPAKE2 message already generated"));
        }

        // BoringSSL reduces 64 random bytes mod L and shifts left by 3 (multiplies by cofactor 8).
        // Multiplying by cofactor is preserved by applying `.mul_by_cofactor()` to curve points.
        self.private_scalar = Scalar::from_bytes_mod_order_wide(random_wide);

        let mut sha = DigestContext::new(&SHA512);
        sha.update(password);
        let digest = sha.finish();
        self.password_hash.copy_from_slice(digest.as_ref());

        // BoringSSL clears the low 3 bits of `w` by adding multiples of L so that `w_int == 0 (mod 8)`
        // and `w_int == w (mod L)`. Writing `w_int = 8 * q` with `q = w * 8^-1 (mod L)`,
        // `[w_int] Q == (q * Q).mul_by_cofactor()` holds identically for all points Q on Ed25519.
        let pw_scalar = Scalar::from_bytes_mod_order_wide(&self.password_hash);
        let inv_8 = Scalar::from(8u8).invert();
        self.password_div8_scalar = pw_scalar * inv_8;

        let ephemeral = (ED25519_BASEPOINT_POINT * self.private_scalar).mul_by_cofactor();
        let mask_base = match self.role {
            Spake2Role::Alice => decode_canonical_point(&POINT_M_BYTES)?,
            Spake2Role::Bob => decode_canonical_point(&POINT_N_BYTES)?,
        };
        let mask_point = (mask_base * self.password_div8_scalar).mul_by_cofactor();
        let blinded = ephemeral + mask_point;
        self.my_message = blinded.compress().to_bytes();
        self.state = Spake2State::MsgGenerated;
        Ok(self.my_message)
    }

    pub(crate) fn process_message(
        &mut self,
        their_message: &[u8],
    ) -> Result<Zeroizing<[u8; 64]>, AdbError> {
        if self.state != Spake2State::MsgGenerated {
            return Err(AdbError::Spake2Failed("invalid SPAKE2 state transition"));
        }
        let their_bytes: [u8; 32] = their_message
            .try_into()
            .map_err(|_| AdbError::Spake2Failed("invalid peer SPAKE2 message length"))?;

        let peer_blinded = decode_canonical_point(&their_bytes)?;
        let peer_mask_base = match self.role {
            Spake2Role::Alice => decode_canonical_point(&POINT_N_BYTES)?,
            Spake2Role::Bob => decode_canonical_point(&POINT_M_BYTES)?,
        };
        let peer_mask = (peer_mask_base * self.password_div8_scalar).mul_by_cofactor();
        let unblinded = peer_blinded - peer_mask;
        let dh_point = (unblinded * self.private_scalar).mul_by_cofactor();
        let dh_encoded = Zeroizing::new(dh_point.compress().to_bytes());

        let mut sha = DigestContext::new(&SHA512);
        match self.role {
            Spake2Role::Alice => {
                update_with_len_prefix(&mut sha, &self.local_name);
                update_with_len_prefix(&mut sha, &self.remote_name);
                update_with_len_prefix(&mut sha, &self.my_message);
                update_with_len_prefix(&mut sha, &their_bytes);
            }
            Spake2Role::Bob => {
                update_with_len_prefix(&mut sha, &self.remote_name);
                update_with_len_prefix(&mut sha, &self.local_name);
                update_with_len_prefix(&mut sha, &their_bytes);
                update_with_len_prefix(&mut sha, &self.my_message);
            }
        }
        update_with_len_prefix(&mut sha, dh_encoded.as_ref());
        update_with_len_prefix(&mut sha, &self.password_hash);

        let digest = sha.finish();
        let mut out = Zeroizing::new([0u8; 64]);
        out.copy_from_slice(digest.as_ref());
        self.state = Spake2State::KeyGenerated;
        Ok(out)
    }
}

fn update_with_len_prefix(ctx: &mut DigestContext, data: &[u8]) {
    ctx.update(&(data.len() as u64).to_le_bytes());
    ctx.update(data);
}

/// Checks that the 255-bit y-coordinate in `encoded` is strictly less than `p = 2^255 - 19`.
fn is_canonical_y(encoded: &[u8; 32]) -> bool {
    if (encoded[31] & 0x7f) != 0x7f {
        return true;
    }
    for &byte in encoded[1..31].iter().rev() {
        if byte != 0xff {
            return true;
        }
    }
    encoded[0] < 0xed
}

fn decode_canonical_point(encoded: &[u8; 32]) -> Result<EdwardsPoint, AdbError> {
    if !is_canonical_y(encoded) {
        return Err(AdbError::Spake2Failed("non-canonical Ed25519 point"));
    }
    CompressedEdwardsY(*encoded)
        .decompress()
        .ok_or(AdbError::Spake2Failed("invalid Ed25519 curve point"))
}

struct Aes128KeyLen;

impl KeyType for Aes128KeyLen {
    fn len(&self) -> usize {
        16
    }
}

/// Derives the 16-byte AES-128-GCM pairing key via HKDF-SHA256 matching AOSP `pairing_auth`.
pub(crate) fn derive_pairing_aes_key(shared_secret: &[u8]) -> Result<Zeroizing<[u8; 16]>, AdbError> {
    let salt = Salt::new(HKDF_SHA256, &[0u8; 32]);
    let prk = salt.extract(shared_secret);
    let okm = prk
        .expand(&[HKDF_INFO], Aes128KeyLen)
        .map_err(|_| AdbError::Spake2Failed("HKDF expand failed"))?;
    let mut key = Zeroizing::new([0u8; 16]);
    okm.fill(key.as_mut())
        .map_err(|_| AdbError::Spake2Failed("HKDF fill failed"))?;
    Ok(key)
}

pub(crate) struct PairingCipher {
    key: LessSafeKey,
    tx_seq: u64,
    rx_seq: u64,
}

impl PairingCipher {
    pub(crate) fn from_shared_secret(shared_secret: &[u8]) -> Result<Self, AdbError> {
        let key_bytes = derive_pairing_aes_key(shared_secret)?;
        let unbound = UnboundKey::new(&AES_128_GCM, key_bytes.as_ref())
            .map_err(|_| AdbError::Spake2Failed("AES-128-GCM key init failed"))?;
        Ok(Self {
            key: LessSafeKey::new(unbound),
            tx_seq: 0,
            rx_seq: 0,
        })
    }

    pub(crate) fn encrypt(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, AdbError> {
        let nonce = seq_nonce(self.tx_seq);
        self.tx_seq = self
            .tx_seq
            .checked_add(1)
            .ok_or(AdbError::Spake2Failed("pairing TX nonce overflow"))?;
        let mut buf = Vec::with_capacity(plaintext.len() + AES_128_GCM.tag_len());
        buf.extend_from_slice(plaintext);
        self.key
            .seal_in_place_append_tag(nonce, Aad::empty(), &mut buf)
            .map_err(|_| AdbError::Spake2Failed("PeerInfo encryption failed"))?;
        Ok(buf)
    }

    pub(crate) fn decrypt(&mut self, ciphertext: &[u8]) -> Result<Zeroizing<Vec<u8>>, AdbError> {
        if ciphertext.len() < AES_128_GCM.tag_len() + 1 || ciphertext.len() > MAX_PAIRING_PAYLOAD {
            return Err(AdbError::Spake2Failed("invalid encrypted PeerInfo length"));
        }
        let nonce = seq_nonce(self.rx_seq);
        self.rx_seq = self
            .rx_seq
            .checked_add(1)
            .ok_or(AdbError::Spake2Failed("pairing RX nonce overflow"))?;
        let mut buf = Zeroizing::new(ciphertext.to_vec());
        let plain_len = self
            .key
            .open_in_place(nonce, Aad::empty(), buf.as_mut())
            .map_err(|_| AdbError::Spake2Failed("PeerInfo decryption failed (code mismatch)"))?
            .len();
        buf.truncate(plain_len);
        Ok(buf)
    }
}

fn seq_nonce(seq: u64) -> Nonce {
    let mut raw = [0u8; 12];
    raw[0..8].copy_from_slice(&seq.to_le_bytes());
    Nonce::assume_unique_for_key(raw)
}

pub(crate) fn build_pairing_secret(
    six_digit_code: &str,
    tls_exporter: &[u8; TLS_EXPORTER_LEN],
) -> Result<Zeroizing<Vec<u8>>, AdbError> {
    let code_bytes = six_digit_code.as_bytes();
    if code_bytes.len() != 6 || !code_bytes.iter().all(|b| b.is_ascii_digit()) {
        return Err(AdbError::InvalidInput("pairing code must be exactly 6 ASCII digits"));
    }
    let mut secret = Zeroizing::new(Vec::with_capacity(6 + TLS_EXPORTER_LEN));
    secret.extend_from_slice(code_bytes);
    secret.extend_from_slice(tls_exporter);
    Ok(secret)
}

pub(crate) fn encode_pairing_packet(packet_type: u8, payload: &[u8]) -> Result<Vec<u8>, AdbError> {
    if packet_type != PACKET_SPAKE2_MSG && packet_type != PACKET_PEER_INFO {
        return Err(AdbError::InvalidInput("unsupported ADB pairing packet type"));
    }
    if payload.is_empty() || payload.len() > MAX_PAIRING_PAYLOAD {
        return Err(AdbError::InvalidInput("invalid ADB pairing packet length"));
    }
    let mut out = Vec::with_capacity(PAIRING_HEADER_LEN + payload.len());
    out.push(PAIRING_PROTOCOL_VERSION);
    out.push(packet_type);
    out.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    out.extend_from_slice(payload);
    Ok(out)
}

pub(crate) fn decode_pairing_header(
    header: &[u8; PAIRING_HEADER_LEN],
    expected_type: u8,
) -> Result<usize, AdbError> {
    if header[0] != PAIRING_PROTOCOL_VERSION || header[1] != expected_type {
        return Err(AdbError::Protocol("unrecognized ADB pairing version or packet type"));
    }
    let length = u32::from_be_bytes([header[2], header[3], header[4], header[5]]) as usize;
    if length == 0 || length > MAX_PAIRING_PAYLOAD {
        return Err(AdbError::Protocol("invalid ADB pairing payload length"));
    }
    Ok(length)
}

pub(crate) fn build_rsa_peer_info(
    adb_public_key_with_nul: &[u8],
) -> Result<Zeroizing<[u8; PEER_INFO_SIZE]>, AdbError> {
    if adb_public_key_with_nul.is_empty() || adb_public_key_with_nul.len() > PEER_INFO_SIZE - 1 {
        return Err(AdbError::InvalidInput("invalid ADB public key size for PeerInfo"));
    }
    let mut buf = Zeroizing::new([0u8; PEER_INFO_SIZE]);
    buf[0] = PEER_ADB_RSA_PUB_KEY;
    buf[1..1 + adb_public_key_with_nul.len()].copy_from_slice(adb_public_key_with_nul);
    Ok(buf)
}

pub(crate) fn parse_guid_peer_info(decrypted: &[u8]) -> Result<String, AdbError> {
    if decrypted.len() != PEER_INFO_SIZE || decrypted[0] != PEER_ADB_DEVICE_GUID {
        return Err(AdbError::Protocol("unexpected ADB pairing PeerInfo identity"));
    }
    let nul_offset = decrypted[1..]
        .iter()
        .position(|&b| b == 0)
        .ok_or(AdbError::Protocol("ADB device GUID is not NUL-terminated"))?;
    if !(8..=128).contains(&nul_offset) {
        return Err(AdbError::Protocol("invalid ADB device GUID length"));
    }
    let guid_bytes = &decrypted[1..1 + nul_offset];
    if !guid_bytes
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
    {
        return Err(AdbError::Protocol("ADB device GUID contains disallowed characters"));
    }
    Ok(String::from_utf8_lossy(guid_bytes).into_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn boringssl_m_and_n_decompress_canonically() {
        let m = decode_canonical_point(&POINT_M_BYTES).expect("M valid");
        let n = decode_canonical_point(&POINT_N_BYTES).expect("N valid");
        assert_ne!(m, n);
        assert!(m.is_torsion_free());
        assert!(n.is_torsion_free());
    }

    #[test]
    fn alice_and_bob_derive_identical_shared_secret_and_exchange_peer_info() {
        let exporter = [0x42u8; TLS_EXPORTER_LEN];
        let secret = build_pairing_secret("123456", &exporter).unwrap();

        let mut alice = Spake2Context::new(Spake2Role::Alice, ADB_CLIENT_NAME, ADB_SERVER_NAME);
        let mut bob = Spake2Context::new(Spake2Role::Bob, ADB_SERVER_NAME, ADB_CLIENT_NAME);

        let alice_msg = alice.generate_message(&secret).unwrap();
        let bob_msg = bob.generate_message(&secret).unwrap();

        let alice_key = alice.process_message(&bob_msg).unwrap();
        let bob_key = bob.process_message(&alice_msg).unwrap();
        assert_eq!(alice_key.as_ref(), bob_key.as_ref());

        let mut alice_cipher = PairingCipher::from_shared_secret(alice_key.as_ref()).unwrap();
        let mut bob_cipher = PairingCipher::from_shared_secret(bob_key.as_ref()).unwrap();

        let peer_rsa = build_rsa_peer_info(b"AAAA gamebooster@android\0").unwrap();
        let ct = alice_cipher.encrypt(peer_rsa.as_ref()).unwrap();
        let pt = bob_cipher.decrypt(&ct).unwrap();
        assert_eq!(pt.as_slice(), peer_rsa.as_ref());

        let mut server_peer = [0u8; PEER_INFO_SIZE];
        server_peer[0] = PEER_ADB_DEVICE_GUID;
        let guid = b"adb-12345678-ABCDEF";
        server_peer[1..1 + guid.len()].copy_from_slice(guid);
        let server_ct = bob_cipher.encrypt(&server_peer).unwrap();
        let server_pt = alice_cipher.decrypt(&server_ct).unwrap();
        assert_eq!(parse_guid_peer_info(&server_pt).unwrap(), "adb-12345678-ABCDEF");
    }

    #[test]
    fn wrong_password_fails_aes_gcm_decryption() {
        let exporter = [0x11u8; TLS_EXPORTER_LEN];
        let secret_a = build_pairing_secret("123456", &exporter).unwrap();
        let secret_b = build_pairing_secret("654321", &exporter).unwrap();

        let mut alice = Spake2Context::new(Spake2Role::Alice, ADB_CLIENT_NAME, ADB_SERVER_NAME);
        let mut bob = Spake2Context::new(Spake2Role::Bob, ADB_SERVER_NAME, ADB_CLIENT_NAME);

        let m_a = alice.generate_message(&secret_a).unwrap();
        let m_b = bob.generate_message(&secret_b).unwrap();
        let k_a = alice.process_message(&m_b).unwrap();
        let k_b = bob.process_message(&m_a).unwrap();
        assert_ne!(k_a.as_ref(), k_b.as_ref());

        let mut c_a = PairingCipher::from_shared_secret(k_a.as_ref()).unwrap();
        let mut c_b = PairingCipher::from_shared_secret(k_b.as_ref()).unwrap();
        let ct = c_a.encrypt(&[0u8; PEER_INFO_SIZE]).unwrap();
        assert!(c_b.decrypt(&ct).is_err());
    }

    #[test]
    fn rejects_non_canonical_y_coordinate() {
        let mut bad = [0xffu8; 32];
        bad[0] = 0xed; // p = 2^255 - 19 -> non-canonical
        bad[31] = 0x7f;
        assert!(decode_canonical_point(&bad).is_err());
    }
}
