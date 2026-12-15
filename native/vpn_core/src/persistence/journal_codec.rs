use crate::persistence::profile_codec::{PersistenceError, CRC_BYTES};
use base64::engine::general_purpose::STANDARD_NO_PAD;
use base64::Engine as _;
use std::collections::HashSet;

pub const JOURNAL_MAGIC: [u8; 4] = *b"GBRJ";
pub const JOURNAL_VERSION: u8 = 1;
pub const JOURNAL_HEADER_BYTES: usize = 10;

pub const JOURNAL_KIND_TUNING: u8 = 1;
pub const JOURNAL_KIND_EXTENDED: u8 = 2;

pub const MAX_JOURNAL_ENTRIES: usize = 128;
pub const MAX_JOURNAL_BYTES: usize = 262_144;
pub const MAX_KEY_BYTES: usize = 256;
pub const MAX_KIND_BYTES: usize = 64;
pub const MAX_VALUE_BYTES: usize = 1_024;
pub const NO_OWNER_ACTION: i32 = -1;

pub const ANGLE_PKGS_KEY: &str = "angle_gl_driver_selection_pkgs";
pub const ANGLE_VALUES_KEY: &str = "angle_gl_driver_selection_values";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TuningJournalEntry {
    pub key: String,
    pub before: String,
    pub requested: String,
    pub boot: i32,
    pub owner_action_number: Option<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ExtendedRecoveryEntry {
    pub key: String,
    pub kind: String,
    pub previous_value: String,
    pub extra: String,
    pub owner_action_number: Option<i32>,
}

fn push_len_str(out: &mut Vec<u8>, text: &str, max_len: usize) -> Result<(), PersistenceError> {
    if text.len() > max_len || text.as_bytes().contains(&0) {
        return Err(PersistenceError::InvalidField);
    }
    let len = u16::try_from(text.len()).map_err(|_| PersistenceError::LimitExceeded)?;
    out.extend_from_slice(&len.to_le_bytes());
    out.extend_from_slice(text.as_bytes());
    Ok(())
}

fn read_u16_le(input: &[u8], cursor: &mut usize) -> Result<u16, PersistenceError> {
    let end = cursor.checked_add(2).ok_or(PersistenceError::Truncated)?;
    let slice = input.get(*cursor..end).ok_or(PersistenceError::Truncated)?;
    *cursor = end;
    Ok(u16::from_le_bytes([slice[0], slice[1]]))
}

fn read_i32_le(input: &[u8], cursor: &mut usize) -> Result<i32, PersistenceError> {
    let end = cursor.checked_add(4).ok_or(PersistenceError::Truncated)?;
    let slice = input.get(*cursor..end).ok_or(PersistenceError::Truncated)?;
    *cursor = end;
    Ok(i32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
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

fn decode_owner(raw: i32) -> Result<Option<i32>, PersistenceError> {
    if raw == NO_OWNER_ACTION {
        Ok(None)
    } else if raw > 0 {
        Ok(Some(raw))
    } else {
        Err(PersistenceError::InvalidField)
    }
}

fn encode_owner(owner: Option<i32>) -> Result<i32, PersistenceError> {
    match owner {
        None => Ok(NO_OWNER_ACTION),
        Some(v) if v > 0 => Ok(v),
        Some(_) => Err(PersistenceError::InvalidField),
    }
}

fn verify_journal_envelope<'a>(
    sealed: &'a [u8],
    expected_kind: u8,
) -> Result<(usize, &'a [u8]), PersistenceError> {
    if sealed.len() > MAX_JOURNAL_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    if sealed.len() < JOURNAL_HEADER_BYTES + CRC_BYTES {
        return Err(PersistenceError::Truncated);
    }
    if sealed[0..4] != JOURNAL_MAGIC
        || sealed[4] != JOURNAL_VERSION
        || sealed[5] != expected_kind
        || sealed[8] != 0
        || sealed[9] != 0
    {
        return Err(PersistenceError::InvalidMagicOrVersion);
    }
    let count = usize::from(u16::from_le_bytes([sealed[6], sealed[7]]));
    if count > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let body_end = sealed.len() - CRC_BYTES;
    let expected_crc = u32::from_le_bytes([
        sealed[body_end],
        sealed[body_end + 1],
        sealed[body_end + 2],
        sealed[body_end + 3],
    ]);
    let actual_crc = crc32fast::hash(&sealed[..body_end]);
    if actual_crc != expected_crc {
        return Err(PersistenceError::ChecksumMismatch);
    }
    Ok((count, &sealed[JOURNAL_HEADER_BYTES..body_end]))
}

pub fn encode_tuning_journal(entries: &[TuningJournalEntry]) -> Result<Vec<u8>, PersistenceError> {
    if entries.len() > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let mut out = Vec::with_capacity(JOURNAL_HEADER_BYTES + entries.len() * 48 + CRC_BYTES);
    out.extend_from_slice(&JOURNAL_MAGIC);
    out.push(JOURNAL_VERSION);
    out.push(JOURNAL_KIND_TUNING);
    out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());

    encode_tuning_entries_body(entries, &mut out)?;
    if out.len() + CRC_BYTES > MAX_JOURNAL_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    let crc = crc32fast::hash(&out);
    out.extend_from_slice(&crc.to_le_bytes());
    Ok(out)
}

fn encode_tuning_entries_body(
    entries: &[TuningJournalEntry],
    out: &mut Vec<u8>,
) -> Result<(), PersistenceError> {
    if entries.len() > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let mut seen = HashSet::with_capacity(entries.len());
    for entry in entries {
        if entry.key.is_empty() {
            return Err(PersistenceError::InvalidField);
        }
        if !seen.insert(entry.key.as_str()) {
            return Err(PersistenceError::DuplicateKey);
        }
        let owner = encode_owner(entry.owner_action_number)?;
        push_len_str(out, &entry.key, MAX_KEY_BYTES)?;
        push_len_str(out, &entry.before, MAX_VALUE_BYTES)?;
        push_len_str(out, &entry.requested, MAX_VALUE_BYTES)?;
        out.extend_from_slice(&entry.boot.to_le_bytes());
        out.extend_from_slice(&owner.to_le_bytes());
    }
    Ok(())
}

fn decode_tuning_entries_body(
    body: &[u8],
    count: usize,
) -> Result<Vec<TuningJournalEntry>, PersistenceError> {
    let mut cursor = 0usize;
    let mut entries = Vec::with_capacity(count);
    let mut seen = HashSet::with_capacity(count);
    for _ in 0..count {
        let key = read_len_str(body, &mut cursor, MAX_KEY_BYTES)?;
        if key.is_empty() {
            return Err(PersistenceError::InvalidField);
        }
        if !seen.insert(key.clone()) {
            return Err(PersistenceError::DuplicateKey);
        }
        let before = read_len_str(body, &mut cursor, MAX_VALUE_BYTES)?;
        let requested = read_len_str(body, &mut cursor, MAX_VALUE_BYTES)?;
        let boot = read_i32_le(body, &mut cursor)?;
        let owner_action_number = decode_owner(read_i32_le(body, &mut cursor)?)?;
        entries.push(TuningJournalEntry {
            key,
            before,
            requested,
            boot,
            owner_action_number,
        });
    }
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    Ok(entries)
}

pub fn decode_tuning_journal(sealed: &[u8]) -> Result<Vec<TuningJournalEntry>, PersistenceError> {
    let (count, body) = verify_journal_envelope(sealed, JOURNAL_KIND_TUNING)?;
    decode_tuning_entries_body(body, count)
}

/// Seals a count-prefixed raw tuning-entries buffer (`u16 count` + entries) into canonical `GBRJ` + CRC32.
pub fn seal_tuning_journal_body(raw_body: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let mut cursor = 0usize;
    let count = usize::from(read_u16_le(raw_body, &mut cursor)?);
    if count > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let entries = decode_tuning_entries_body(&raw_body[cursor..], count)?;
    encode_tuning_journal(&entries)
}

/// Verifies `GBRJ` (`kind=1`) + CRC32 and returns `u16 count` + validated entries body.
pub fn open_tuning_journal_to_body(sealed: &[u8]) -> Result<Vec<u8>, PersistenceError> {
    let entries = decode_tuning_journal(sealed)?;
    let mut out = Vec::with_capacity(2 + entries.len() * 48);
    out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    encode_tuning_entries_body(&entries, &mut out)?;
    Ok(out)
}

pub fn encode_extended_journal(
    entries: &[ExtendedRecoveryEntry],
) -> Result<Vec<u8>, PersistenceError> {
    if entries.len() > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let mut out = Vec::with_capacity(JOURNAL_HEADER_BYTES + entries.len() * 48 + CRC_BYTES);
    out.extend_from_slice(&JOURNAL_MAGIC);
    out.push(JOURNAL_VERSION);
    out.push(JOURNAL_KIND_EXTENDED);
    out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());

    encode_extended_entries_body(entries, &mut out)?;
    if out.len() + CRC_BYTES > MAX_JOURNAL_BYTES {
        return Err(PersistenceError::LimitExceeded);
    }
    let crc = crc32fast::hash(&out);
    out.extend_from_slice(&crc.to_le_bytes());
    Ok(out)
}

fn encode_extended_entries_body(
    entries: &[ExtendedRecoveryEntry],
    out: &mut Vec<u8>,
) -> Result<(), PersistenceError> {
    if entries.len() > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let mut seen = HashSet::with_capacity(entries.len());
    for entry in entries {
        if entry.key.is_empty() || entry.kind.is_empty() {
            return Err(PersistenceError::InvalidField);
        }
        if !seen.insert(entry.key.as_str()) {
            return Err(PersistenceError::DuplicateKey);
        }
        let owner = encode_owner(entry.owner_action_number)?;
        push_len_str(out, &entry.key, MAX_KEY_BYTES)?;
        push_len_str(out, &entry.kind, MAX_KIND_BYTES)?;
        push_len_str(out, &entry.previous_value, MAX_VALUE_BYTES)?;
        push_len_str(out, &entry.extra, MAX_VALUE_BYTES)?;
        out.extend_from_slice(&owner.to_le_bytes());
    }
    Ok(())
}

fn decode_extended_entries_body(
    body: &[u8],
    count: usize,
) -> Result<Vec<ExtendedRecoveryEntry>, PersistenceError> {
    let mut cursor = 0usize;
    let mut entries = Vec::with_capacity(count);
    let mut seen = HashSet::with_capacity(count);
    for _ in 0..count {
        let key = read_len_str(body, &mut cursor, MAX_KEY_BYTES)?;
        let kind = read_len_str(body, &mut cursor, MAX_KIND_BYTES)?;
        if key.is_empty() || kind.is_empty() {
            return Err(PersistenceError::InvalidField);
        }
        if !seen.insert(key.clone()) {
            return Err(PersistenceError::DuplicateKey);
        }
        let previous_value = read_len_str(body, &mut cursor, MAX_VALUE_BYTES)?;
        let extra = read_len_str(body, &mut cursor, MAX_VALUE_BYTES)?;
        let owner_action_number = decode_owner(read_i32_le(body, &mut cursor)?)?;
        entries.push(ExtendedRecoveryEntry {
            key,
            kind,
            previous_value,
            extra,
            owner_action_number,
        });
    }
    if cursor != body.len() {
        return Err(PersistenceError::TrailingBytes);
    }
    Ok(entries)
}

pub fn decode_extended_journal(
    sealed: &[u8],
) -> Result<Vec<ExtendedRecoveryEntry>, PersistenceError> {
    let (count, body) = verify_journal_envelope(sealed, JOURNAL_KIND_EXTENDED)?;
    decode_extended_entries_body(body, count)
}

pub fn seal_extended_journal_body_base64(raw_body: &[u8]) -> Result<String, PersistenceError> {
    let mut cursor = 0usize;
    let count = usize::from(read_u16_le(raw_body, &mut cursor)?);
    if count > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }
    let entries = decode_extended_entries_body(&raw_body[cursor..], count)?;
    let sealed = encode_extended_journal(&entries)?;
    Ok(STANDARD_NO_PAD.encode(sealed))
}

pub fn open_extended_journal_base64_to_body(encoded: &str) -> Result<Vec<u8>, PersistenceError> {
    if encoded.len() > MAX_JOURNAL_BYTES * 2 {
        return Err(PersistenceError::LimitExceeded);
    }
    let sealed = STANDARD_NO_PAD
        .decode(encoded.as_bytes())
        .map_err(|_| PersistenceError::InvalidBase64)?;
    let entries = decode_extended_journal(&sealed)?;
    let mut out = Vec::with_capacity(2 + entries.len() * 48);
    out.extend_from_slice(&(entries.len() as u16).to_le_bytes());
    encode_extended_entries_body(&entries, &mut out)?;
    Ok(out)
}

/// Validates structural invariants for a tuning transaction commit:
/// - distinct non-empty keys in `new_keys`
/// - no overlap with `existing_keys`
/// - combined entry count `<= MAX_JOURNAL_ENTRIES`
/// - ANGLE paired-key atomicity (`angle_gl_driver_selection_pkgs` and `angle_gl_driver_selection_values` together)
pub fn validate_transaction_keys(
    existing_keys: &[&str],
    new_keys: &[&str],
) -> Result<(), PersistenceError> {
    let total = existing_keys
        .len()
        .checked_add(new_keys.len())
        .ok_or(PersistenceError::LimitExceeded)?;
    if total > MAX_JOURNAL_ENTRIES {
        return Err(PersistenceError::LimitExceeded);
    }

    let mut seen_existing = HashSet::with_capacity(existing_keys.len());
    for &key in existing_keys {
        if key.is_empty() || key.len() > MAX_KEY_BYTES || !seen_existing.insert(key) {
            return Err(PersistenceError::DuplicateKey);
        }
    }

    let mut seen_new = HashSet::with_capacity(new_keys.len());
    let mut has_angle_pkgs = false;
    let mut has_angle_values = false;
    for &key in new_keys {
        if key.is_empty() || key.len() > MAX_KEY_BYTES {
            return Err(PersistenceError::InvalidField);
        }
        if !seen_new.insert(key) || seen_existing.contains(key) {
            return Err(PersistenceError::DuplicateKey);
        }
        if key == ANGLE_PKGS_KEY {
            has_angle_pkgs = true;
        } else if key == ANGLE_VALUES_KEY {
            has_angle_values = true;
        }
    }

    if has_angle_pkgs != has_angle_values {
        return Err(PersistenceError::InvalidField);
    }
    Ok(())
}

/// Parses a length-prefixed UTF-8 key list (`u16 count` + `count * (u16 len + utf8)`) and validates
/// transaction commit invariants across `existing_raw` and `new_raw`.
pub fn validate_transaction_key_buffers(
    existing_raw: &[u8],
    new_raw: &[u8],
) -> Result<(), PersistenceError> {
    fn parse_key_list(raw: &[u8]) -> Result<Vec<&str>, PersistenceError> {
        let mut cursor = 0usize;
        let count = usize::from(read_u16_le(raw, &mut cursor)?);
        if count > MAX_JOURNAL_ENTRIES {
            return Err(PersistenceError::LimitExceeded);
        }
        let mut keys = Vec::with_capacity(count);
        for _ in 0..count {
            let len = usize::from(read_u16_le(raw, &mut cursor)?);
            if len == 0 || len > MAX_KEY_BYTES {
                return Err(PersistenceError::InvalidField);
            }
            let end = cursor.checked_add(len).ok_or(PersistenceError::Truncated)?;
            let slice = raw.get(cursor..end).ok_or(PersistenceError::Truncated)?;
            cursor = end;
            let text = std::str::from_utf8(slice).map_err(|_| PersistenceError::InvalidUtf8)?;
            if text.as_bytes().contains(&0) {
                return Err(PersistenceError::InvalidField);
            }
            keys.push(text);
        }
        if cursor != raw.len() {
            return Err(PersistenceError::TrailingBytes);
        }
        Ok(keys)
    }

    let existing = parse_key_list(existing_raw)?;
    let additions = parse_key_list(new_raw)?;
    validate_transaction_keys(&existing, &additions)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tuning_journal_roundtrip_and_corruption_detection() {
        let entries = vec![
            TuningJournalEntry {
                key: "window_animation_scale".to_string(),
                before: "1.0".to_string(),
                requested: "0.5".to_string(),
                boot: 12,
                owner_action_number: Some(4),
            },
            TuningJournalEntry {
                key: "game:com.example.game".to_string(),
                before: "1".to_string(),
                requested: "2".to_string(),
                boot: 12,
                owner_action_number: None,
            },
        ];
        let sealed = encode_tuning_journal(&entries).expect("encode");
        let decoded = decode_tuning_journal(&sealed).expect("decode");
        assert_eq!(decoded, entries);

        let body = open_tuning_journal_to_body(&sealed).expect("open body");
        let resealed = seal_tuning_journal_body(&body).expect("reseal");
        assert_eq!(resealed, sealed);

        let mut tampered = sealed;
        tampered[JOURNAL_HEADER_BYTES] ^= 0x80;
        assert_eq!(
            decode_tuning_journal(&tampered),
            Err(PersistenceError::ChecksumMismatch)
        );
    }

    #[test]
    fn extended_journal_base64_roundtrip_and_wrong_kind_rejected() {
        let entries = vec![ExtendedRecoveryEntry {
            key: "netpolicy:10123".to_string(),
            kind: "netpolicy".to_string(),
            previous_value: "0".to_string(),
            extra: "uid=10123".to_string(),
            owner_action_number: Some(9),
        }];
        let sealed = encode_extended_journal(&entries).expect("encode");
        assert_eq!(
            decode_tuning_journal(&sealed),
            Err(PersistenceError::InvalidMagicOrVersion)
        );

        let mut body = Vec::new();
        body.extend_from_slice(&1u16.to_le_bytes());
        encode_extended_entries_body(&entries, &mut body).expect("body");
        let b64 = seal_extended_journal_body_base64(&body).expect("b64");
        let reopened = open_extended_journal_base64_to_body(&b64).expect("reopen");
        assert_eq!(reopened, body);
    }

    #[test]
    fn transaction_validation_enforces_uniqueness_and_angle_pair() {
        assert!(validate_transaction_keys(&["k1"], &["k2", "k3"]).is_ok());
        assert_eq!(
            validate_transaction_keys(&["k1"], &["k1"]),
            Err(PersistenceError::DuplicateKey)
        );
        assert_eq!(
            validate_transaction_keys(&[], &[ANGLE_PKGS_KEY]),
            Err(PersistenceError::InvalidField)
        );
        assert!(validate_transaction_keys(&[], &[ANGLE_PKGS_KEY, ANGLE_VALUES_KEY]).is_ok());
    }
}
