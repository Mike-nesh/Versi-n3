use base64::engine::general_purpose::STANDARD_NO_PAD;
use base64::Engine as _;
use std::collections::HashSet;

pub const PROFILE_MAGIC: [u8; 4] = *b"GBP1";
pub const PROFILE_VERSION: u8 = 1;

pub const SNAPSHOT_MAGIC: [u8; 4] = *b"GBPS";
pub const SNAPSHOT_VERSION: u8 = 1;

pub const CRC_BYTES: usize = 4;
pub const MAX_PROFILES: usize = 256;
pub const MAX_SNAPSHOT_BYTES: usize = 262_144;
pub const MAX_PACKAGE_BYTES: usize = 160;
pub const MAX_DISPLAY_NAME_BYTES: usize = 160;
pub const MAX_RESOLUTION_BYTES: usize = 64;
pub const MAX_DNS_BYTES: usize = 128;

pub const MIN_TARGET_FPS: u16 = 30;
pub const MAX_TARGET_FPS: u16 = 240;
pub const MIN_REFRESH_RATE_HZ: f32 = 30.0;
pub const MAX_REFRESH_RATE_HZ: f32 = 360.0;

pub const FLAG_HAS_TARGET_FPS: u8 = 1 << 0;
pub const FLAG_HAS_REFRESH_RATE: u8 = 1 << 1;
pub const FLAG_HAS_RESOLUTION: u8 = 1 << 2;
pub const FLAG_HAS_DNS: u8 = 1 << 3;
pub const FLAG_DND_ENABLED: u8 = 1 << 4;
const PROFILE_VALID_FLAGS_MASK: u8 = 0x1F;

const SNAPSHOT_FLAG_HAS_SELECTED: u8 = 1 << 0;

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThermalMode {
    SystemDefault = 0,
    Balanced = 1,
    Performance = 2,
}

impl ThermalMode {
    #[inline]
    pub const fn from_u8(value: u8) -> Option<Self> {
        match value {
            0 => Some(Self::SystemDefault),
            1 => Some(Self::Balanced),
            2 => Some(Self::Performance),
            _ => None,
        }
    }
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GameMode {
    Performance = 2,
    Battery = 3,
}

impl GameMode {
    #[inline]
    pub const fn from_u8(value: u8) -> Option<Self> {
        match value {
            2 => Some(Self::Performance),
            3 => Some(Self::Battery),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PersistenceError {
    InvalidMagicOrVersion,
    ChecksumMismatch,
    Truncated,
    TrailingBytes,
    InvalidField,
    DuplicateKey,
    LimitExceeded,
    InvalidUtf8,
    InvalidBase64,
    BufferTooSmall,
}

#[derive(Debug, Clone, PartialEq)]
pub struct GameProfileRecord {
    pub package_name: String,
    pub display_name: String,
    pub target_fps: Option<u16>,
    pub preferred_refresh_rate_hz: Option<f32>,
    pub preferred_resolution: Option<String>,
    pub thermal_mode: ThermalMode,
    pub preferred_dns: Option<String>,
    pub do_not_disturb_enabled: bool,
    pub game_mode: GameMode,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ProfileSnapshotRecord {
    pub selected_package: Option<String>,
    pub profiles: Vec<GameProfileRecord>,
}

/// Validates Android package syntax: `[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+`.
pub fn is_valid_package_name(name: &str) -> bool {
    if name.is_empty() || name.len() > MAX_PACKAGE_BYTES {
        return false;
    }
    let mut segment_count = 0usize;
    for segment in name.split('.') {
        let bytes = segment.as_bytes();
        let Some(&first) = bytes.first() else {
            return false;
        };
        if !first.is_ascii_alphabetic() {
            return false;
        }
        if !bytes[1..]
            .iter()
            .all(|&b| b.is_ascii_alphanumeric() || b == b'_')
        {
            return false;
        }
        segment_count += 1;
    }
    segment_count >= 2
}

fn validate_optional_text(value: Option<&str>, max_len: usize) -> Result<(), PersistenceError> {
    if let Some(text) = value {
        if text.is_empty() || text.len() > max_len || text.as_bytes().contains(&0) {
            return Err(PersistenceError::InvalidField);
        }
    }
    Ok(())
}

pub fn validate_profile(profile: &GameProfileRecord) -> Result<(), PersistenceError> {
    if !is_valid_package_name(&profile.package_name) {
        return Err(PersistenceError::InvalidField);
    }
    if profile.display_name.trim().is_empty()
        || profile.display_name.len() > MAX_DISPLAY_NAME_BYTES
        || profile.display_name.as_bytes().contains(&0)
    {
        return Err(PersistenceError::InvalidField);
    }
    if let Some(fps) = profile.target_fps {
        if !(MIN_TARGET_FPS..=MAX_TARGET_FPS).contains(&fps) {
            return Err(PersistenceError::InvalidField);
        }
    }
    if let Some(hz) = profile.preferred_refresh_rate_hz {
        if !hz.is_finite() || !(MIN_REFRESH_RATE_HZ..=MAX_REFRESH_RATE_HZ).contains(&hz) {
            return Err(PersistenceError::InvalidField);
        }
    }
    validate_optional_text(profile.preferred_resolution.as_deref(), MAX_RESOLUTION_BYTES)?;
    validate_optional_text(profile.preferred_dns.as_deref(), MAX_DNS_BYTES)?;
    Ok(())
}

fn push_len_str(out: &mut Vec<u8>, text: &str) -> Result<(), PersistenceError> {
    let len = u16::try_from(text.len()).map_err(|_| PersistenceError::LimitExceeded)?;
    out.extend_from_slice(&len.to_le_bytes());
    out.extend_from_slice(text.as_bytes());
    Ok(())
}

fn read_u8(input: &[u8], cursor: &mut usize) -> Result<u8, PersistenceError> {
    let &b = input.get(*cursor).ok_or(PersistenceError::Truncated)?;
    *cursor += 1;
    Ok(b)
}

fn read_u16_le(input: &[u8], cursor: &mut usize) -> Result<u16, PersistenceError> {
    let end = cursor.checked_add(2).ok_or(PersistenceError::Truncated)?;
    let slice = input.get(*cursor..end).ok_or(PersistenceError::Truncated)?;
    *cursor = end;
    Ok(u16::from_le_bytes([slice[0], slice[1]]))
}

fn read_u32_le(input: &[u8], cursor: &mut usize) -> Result<u32, PersistenceError> {
    let end = cursor.checked_add(4).ok_or(PersistenceError::Truncated)?;
    let slice = input.get(*cursor..end).ok_or(PersistenceError::Truncated)?;
    *cursor = end;
    Ok(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

fn read_len_str(
    input: &[u8],
    cursor: &mut usize,
    max_len: usize,
) -> Result<String, PersistenceError> {
    let len = usize::from(read_u16_le(input, cursor)?);
    if len > max_len {
        return Err(PersistenceError::LimitExceeded);
    }
    let end = cursor.checked_add(len).ok_or(PersistenceError::Truncated)?;
    let slice = input.get(*cursor..end).ok_or(PersistenceError::Truncated)?;
    *cursor = end;
    let text = std::str::from_utf8(slice).map_err(|_| PersistenceError::InvalidUtf8)?;
    if text.as_bytes().contains(&0) {
        return Err(PersistenceError::InvalidField);
    }
    Ok(text.to_string())
}

pub(crate) fn encode_profile_body(
    profile: &GameProfileRecord,
    out: &mut Vec<u8>,
) -> Result<(), PersistenceError> {
    validate_profile(profile)?;

    let mut flags = 0u8;
    if profile.target_fps.is_some() {
        flags |= FLAG_HAS_TARGET_FPS;
    }
    if profile.preferred_refresh_rate_hz.is_some() {
        flags |= FLAG_HAS_REFRESH_RATE;
    }
    if profile.preferred_resolution.is_some() {
        flags |= FLAG_HAS_RESOLUTION;
    }
    if profile.preferred_dns.is_some() {
        flags |= FLAG_HAS_DNS;
    }
    if profile.do_not_disturb_enabled {
        flags |= FLAG_DND_ENABLED;
    }

    out.push(flags);
    out.push(profile.thermal_mode as u8);
    out.push(profile.game_mode as u8);
    out.extend_from_slice(&profile.target_fps.unwrap_or(0).to_le_bytes());
    out.extend_from_slice(
        &profile
            .preferred_refresh_rate_hz
            .map(f32::to_bits)
            .unwrap_or(0)
            .to_le_bytes(),
    );

    push_len_str(out, &profile.package_name)?;
    push_len_str(out, &profile.display_name)?;
    push_len_str(out, profile.preferred_resolution.as_deref().unwrap_or(""))?;
    push_len_str(out, profile.preferred_dns.as_deref().unwrap_or(""))?;
    Ok(())
}

pub(crate) fn decode_profile_body(
    input: &[u8],
    cursor: &mut usize,
) -> Result<GameProfileRecord, PersistenceError> {
    let flags = read_u8(input, cursor)?;
    if flags & !PROFILE_VALID_FLAGS_MASK != 0 {
        return Err(PersistenceError::InvalidField);
    }
    let thermal_mode =
        ThermalMode::from_u8(read_u8(input, cursor)?).ok_or(PersistenceError::InvalidField)?;
    let game_mode =
        GameMode::from_u8(read_u8(input, cursor)?).ok_or(PersistenceError::InvalidField)?;
    let raw_fps = read_u16_le(input, cursor)?;
    let raw_hz_bits = read_u32_le(input, cursor)?;

    let target_fps = if flags & FLAG_HAS_TARGET_FPS != 0 {
        Some(raw_fps)
    } else if raw_fps == 0 {
        None
    } else {
        return Err(PersistenceError::InvalidField);
    };

    let preferred_refresh_rate_hz = if flags & FLAG_HAS_REFRESH_RATE != 0 {
        Some(f32::from_bits(raw_hz_bits))
    } else if raw_hz_bits == 0 {
        None
    } else {
        return Err(PersistenceError::InvalidField);
    };

    let package_name = read_len_str(input, cursor, MAX_PACKAGE_BYTES)?;
    let display_name = read_len_str(input, cursor, MAX_DISPLAY_NAME_BYTES)?;
    let raw_res = read_len_str(input, cursor, MAX_RESOLUTION_BYTES)?;
    let raw_dns = read_len_str(input, cursor, MAX_DNS_BYTES)?;

    let preferred_resolution = if flags & FLAG_HAS_RESOLUTION != 0 {
        Some(raw_res)
    } else if raw_res.is_empty() {
        None
    } else {
        return Err(PersistenceError::InvalidField);
    };

    let preferred_dns = if flags & FLAG_HAS_DNS != 0 {
        Some(raw_dns)
    } else if raw_dns.is_empty() {
        None
    } else {
        return Err(PersistenceError::InvalidField);
    };

    let record = GameProfileRecord {
        package_name,
        display_name,
        target_fps,
        preferred_refresh_rate_hz,
        preferred_resolution,
        thermal_mode,
        preferred_dns,
        do_not_disturb_enabled: flags & FLAG_DND_ENABLED != 0,
        game_mode,
    };
    validate_profile(&record)?;
    Ok(record)
}

fn verify_and_strip_crc<'a>(
    raw: &'a [u8],
    expected_magic: [u8; 4],
    expected_version: u8,
) -> Result<&'a [u8], PersistenceError> {
    if raw.len() > MAX_SNAPSHOT_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    if raw.len() < 5 + CRC_BYTES {
        return Err(PersistenceError::Truncated);
    }
    if raw[0..4] != expected_magic || raw[4] != expected_version {
        return Err(PersistenceError::InvalidMagicOrVersion);
    }
    let body_end = raw.len() - CRC_BYTES;
    let expected_crc = u32::from_le_bytes([
        raw[body_end],
        raw[body_end + 1],
        raw[body_end + 2],
        raw[body_end + 3],
    ]);
    let actual_crc = crc32fast::hash(&raw[..body_end]);
    if actual_crc != expected_crc {
        return Err(PersistenceError::ChecksumMismatch);
    }
    Ok(&raw[5..body_end])
}

/// Validates raw profile body bytes (without header/CRC) and seals them into canonical `GBP1` + CRC32.
pub fn seal_profile_body(raw_body: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let mut cursor = 0usize;
    let record = decode_profile_body(raw_body, &mut cursor)?;
    if cursor != raw_body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    encode_profile(&record)
}

/// Verifies `GBP1` magic, version, CRC32, and all profile invariants, returning the validated body bytes.
pub fn open_profile_to_body(sealed: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let body = verify_and_strip_crc(sealed, PROFILE_MAGIC, PROFILE_VERSION)?;
    let mut cursor = 0usize;
    let record = decode_profile_body(body, &mut cursor)?;
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    let mut out = Vec::with_capacity(body.len());
    encode_profile_body(&record, &mut out)?;
    Ok(out)
}

pub fn encode_profile(profile: &GameProfileRecord) -> Result<Vec<u8>, PersistenceError> {
    let mut out = Vec::with_capacity(64);
    out.extend_from_slice(&PROFILE_MAGIC);
    out.push(PROFILE_VERSION);
    encode_profile_body(profile, &mut out)?;
    let crc = crc32fast::hash(&out);
    out.extend_from_slice(&crc.to_le_bytes());
    Ok(out)
}

pub fn decode_profile(sealed: &[u8]) -> Result<GameProfileRecord, PersistenceError> {
    let body = verify_and_strip_crc(sealed, PROFILE_MAGIC, PROFILE_VERSION)?;
    let mut cursor = 0usize;
    let record = decode_profile_body(body, &mut cursor)?;
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    Ok(record)
}

pub fn seal_profile_body_base64(raw_body: &[u8]) -> Result<String, PersistenceError> {
    let sealed = seal_profile_body(raw_body)?;
    Ok(STANDARD_NO_PAD.encode(sealed))
}

pub fn open_profile_base64_to_body(encoded: &str) -> Result<Vec<u8>, PersistenceError> {
    if encoded.len() > MAX_SNAPSHOT_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    let sealed = STANDARD_NO_PAD
        .decode(encoded.as_bytes())
        .map_err(|_| PersistenceError::InvalidBase64)?;
    open_profile_to_body(&sealed)
}

pub fn encode_snapshot(snapshot: &ProfileSnapshotRecord) -> Result<Vec<u8>, PersistenceError> {
    if snapshot.profiles.len() > MAX_PROFILES {
        return Err(PersistenceError::LimitExceeded);
    }
    if let Some(selected) = snapshot.selected_package.as_deref() {
        if !is_valid_package_name(selected) {
            return Err(PersistenceError::InvalidField);
        }
    }

    let mut out = Vec::with_capacity(32 + snapshot.profiles.len() * 64);
    out.extend_from_slice(&SNAPSHOT_MAGIC);
    out.push(SNAPSHOT_VERSION);
    encode_snapshot_body(snapshot, &mut out)?;

    if out.len() + CRC_BYTES > MAX_SNAPSHOT_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    let crc = crc32fast::hash(&out);
    out.extend_from_slice(&crc.to_le_bytes());
    Ok(out)
}

fn encode_snapshot_body(
    snapshot: &ProfileSnapshotRecord,
    out: &mut Vec<u8>,
) -> Result<(), PersistenceError> {
    if snapshot.profiles.len() > MAX_PROFILES {
        return Err(PersistenceError::LimitExceeded);
    }
    let flags = if snapshot.selected_package.is_some() {
        SNAPSHOT_FLAG_HAS_SELECTED
    } else {
        0u8
    };
    out.push(flags);
    out.extend_from_slice(&(snapshot.profiles.len() as u16).to_le_bytes());
    push_len_str(out, snapshot.selected_package.as_deref().unwrap_or(""))?;

    let mut seen = HashSet::with_capacity(snapshot.profiles.len());
    for profile in &snapshot.profiles {
        if !seen.insert(profile.package_name.as_str()) {
            return Err(PersistenceError::DuplicateKey);
        }
        encode_profile_body(profile, out)?;
    }
    Ok(())
}

fn decode_snapshot_body(
    input: &[u8],
    cursor: &mut usize,
) -> Result<ProfileSnapshotRecord, PersistenceError> {
    let flags = read_u8(input, cursor)?;
    if flags & !SNAPSHOT_FLAG_HAS_SELECTED != 0 {
        return Err(PersistenceError::InvalidField);
    }
    let count = usize::from(read_u16_le(input, cursor)?);
    if count > MAX_PROFILES {
        return Err(PersistenceError::LimitExceeded);
    }
    let raw_selected = read_len_str(input, cursor, MAX_PACKAGE_BYTES)?;
    let selected_package = if flags & SNAPSHOT_FLAG_HAS_SELECTED != 0 {
        if !is_valid_package_name(&raw_selected) {
            return Err(PersistenceError::InvalidField);
        }
        Some(raw_selected)
    } else if raw_selected.is_empty() {
        None
    } else {
        return Err(PersistenceError::InvalidField);
    };

    let mut profiles = Vec::with_capacity(count);
    let mut seen = HashSet::with_capacity(count);
    for _ in 0..count {
        let profile = decode_profile_body(input, cursor)?;
        if !seen.insert(profile.package_name.clone()) {
            return Err(PersistenceError::DuplicateKey);
        }
        profiles.push(profile);
    }

    Ok(ProfileSnapshotRecord {
        selected_package,
        profiles,
    })
}

pub fn decode_snapshot(sealed: &[u8]) -> Result<ProfileSnapshotRecord, PersistenceError> {
    let body = verify_and_strip_crc(sealed, SNAPSHOT_MAGIC, SNAPSHOT_VERSION)?;
    let mut cursor = 0usize;
    let snapshot = decode_snapshot_body(body, &mut cursor)?;
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    Ok(snapshot)
}

pub fn seal_snapshot_body(raw_body: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let mut cursor = 0usize;
    let snapshot = decode_snapshot_body(raw_body, &mut cursor)?;
    if cursor != raw_body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    encode_snapshot(&snapshot)
}

pub fn open_snapshot_to_body(sealed: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let body = verify_and_strip_crc(sealed, SNAPSHOT_MAGIC, SNAPSHOT_VERSION)?;
    let mut cursor = 0usize;
    let snapshot = decode_snapshot_body(body, &mut cursor)?;
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    let mut out = Vec::with_capacity(body.len());
    encode_snapshot_body(&snapshot, &mut out)?;
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_profile(pkg: &str) -> GameProfileRecord {
        GameProfileRecord {
            package_name: pkg.to_string(),
            display_name: "Sample Game".to_string(),
            target_fps: Some(120),
            preferred_refresh_rate_hz: Some(120.0),
            preferred_resolution: Some("1080p".to_string()),
            thermal_mode: ThermalMode::Performance,
            preferred_dns: Some("1.1.1.1".to_string()),
            do_not_disturb_enabled: true,
            game_mode: GameMode::Performance,
        }
    }

    #[test]
    fn profile_roundtrip_and_crc_tamper_detection() {
        let profile = sample_profile("com.example.shooter");
        let encoded = encode_profile(&profile).expect("encode");
        let decoded = decode_profile(&encoded).expect("decode");
        assert_eq!(decoded, profile);

        let mut body = Vec::new();
        encode_profile_body(&profile, &mut body).expect("body");
        let b64 = seal_profile_body_base64(&body).expect("b64");
        let reopened = open_profile_base64_to_body(&b64).expect("reopen");
        assert_eq!(reopened, body);

        let mut corrupted = encoded;
        let idx = corrupted.len() - 6;
        corrupted[idx] ^= 0x01;
        assert_eq!(
            decode_profile(&corrupted),
            Err(PersistenceError::ChecksumMismatch)
        );
    }

    #[test]
    fn snapshot_roundtrip_and_duplicate_package_rejection() {
        let snap = ProfileSnapshotRecord {
            selected_package: Some("com.example.a".to_string()),
            profiles: vec![
                sample_profile("com.example.a"),
                GameProfileRecord {
                    package_name: "com.example.b".to_string(),
                    display_name: "Game B".to_string(),
                    target_fps: None,
                    preferred_refresh_rate_hz: None,
                    preferred_resolution: None,
                    thermal_mode: ThermalMode::Balanced,
                    preferred_dns: None,
                    do_not_disturb_enabled: false,
                    game_mode: GameMode::Battery,
                },
            ],
        };
        let sealed = encode_snapshot(&snap).expect("encode snapshot");
        let decoded = decode_snapshot(&sealed).expect("decode snapshot");
        assert_eq!(decoded, snap);

        let dup = ProfileSnapshotRecord {
            selected_package: None,
            profiles: vec![
                sample_profile("com.example.a"),
                sample_profile("com.example.a"),
            ],
        };
        assert_eq!(encode_snapshot(&dup), Err(PersistenceError::DuplicateKey));
    }

    #[test]
    fn rejects_invalid_fps_refresh_rate_and_package_names() {
        let mut bad_fps = sample_profile("com.example.ok");
        bad_fps.target_fps = Some(15);
        assert_eq!(encode_profile(&bad_fps), Err(PersistenceError::InvalidField));

        let mut bad_hz = sample_profile("com.example.ok");
        bad_hz.preferred_refresh_rate_hz = Some(f32::NAN);
        assert_eq!(encode_profile(&bad_hz), Err(PersistenceError::InvalidField));

        let mut bad_pkg = sample_profile("invalid_single_segment");
        bad_pkg.display_name = "Valid".to_string();
        assert_eq!(encode_profile(&bad_pkg), Err(PersistenceError::InvalidField));
    }
}
