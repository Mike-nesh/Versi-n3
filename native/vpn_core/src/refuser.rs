use std::sync::atomic::{AtomicU64, Ordering};

const TCP: u8 = 6;
const UDP: u8 = 17;
const ICMP: u8 = 1;
const ICMPV6: u8 = 58;
static REFUSED_PACKETS: AtomicU64 = AtomicU64::new(0);

pub(crate) fn refused_count() -> u64 {
    REFUSED_PACKETS.load(Ordering::Relaxed)
}

pub(crate) fn refusal(input: &[u8], output: &mut [u8]) -> usize {
    if input.is_empty() || output.is_empty() {
        return 0;
    }
    let result = match input[0] >> 4 {
        4 => refuse_v4(input, output),
        6 => refuse_v6(input, output),
        _ => 0,
    };
    if result > 0 {
        REFUSED_PACKETS.fetch_add(1, Ordering::Relaxed);
    }
    result
}

fn refuse_v4(input: &[u8], output: &mut [u8]) -> usize {
    if input.len() < 20 {
        return 0;
    }
    let ihl = usize::from(input[0] & 0x0f) * 4;
    if ihl < 20 || input.len() < ihl {
        return 0;
    }
    let total = usize::from(read16(input, 2));
    if total < ihl || total > input.len() || (read16(input, 6) & 0x3fff) != 0 {
        return 0;
    }
    if invalid_v4_destination(input, 16) {
        return 0;
    }

    match input[9] {
        TCP => {
            if total < ihl + 20 || output.len() < 40 || (input[ihl + 13] & 0x04) != 0 {
                return 0;
            }
            let tcp_header_words = usize::from(input[ihl + 12] >> 4);
            let tcp_header_bytes = tcp_header_words * 4;
            if tcp_header_words < 5 || total < ihl + tcp_header_bytes {
                return 0;
            }
            write_ipv4_header(output, input, 40, TCP);
            write_tcp_reset(output, 20, input, ihl, total - ihl - tcp_header_bytes);
            let pseudo = checksum_sum(output, 12, 8, 0) + u64::from(TCP) + 20;
            write16(output, 36, usize::from(checksum_fold(checksum_sum(output, 20, 20, pseudo))));
            40
        }
        UDP => {
            if total < ihl + 8 {
                return 0;
            }
            let dns = dns_nxdomain_v4(input, ihl, total, output);
            if dns > 0 {
                return dns;
            }
            let quote = ihl + 8;
            let reply_size = 20 + 8 + quote;
            if output.len() < reply_size {
                return 0;
            }
            write_ipv4_header(output, input, reply_size, ICMP);
            output[20] = 3;
            output[21] = 3;
            write16(output, 22, 0);
            write32(output, 24, 0);
            output[28..28 + quote].copy_from_slice(&input[..quote]);
            write16(output, 22, usize::from(checksum_fold(checksum_sum(output, 20, 8 + quote, 0))));
            reply_size
        }
        _ => 0,
    }
}

fn refuse_v6(input: &[u8], output: &mut [u8]) -> usize {
    if input.len() < 40 {
        return 0;
    }
    let payload = usize::from(read16(input, 4));
    if 40 + payload > input.len() || invalid_v6_destination(input, 24) {
        return 0;
    }
    match input[6] {
        TCP => {
            if payload < 20 || output.len() < 60 || (input[53] & 0x04) != 0 {
                return 0;
            }
            let tcp_header_words = usize::from(input[52] >> 4);
            let tcp_header_bytes = tcp_header_words * 4;
            if tcp_header_words < 5 || payload < tcp_header_bytes {
                return 0;
            }
            write_ipv6_header(output, input, 20, TCP);
            write_tcp_reset(output, 40, input, 40, payload - tcp_header_bytes);
            let pseudo = checksum_sum(output, 8, 32, 0) + 20 + u64::from(TCP);
            write16(output, 56, usize::from(checksum_fold(checksum_sum(output, 40, 20, pseudo))));
            60
        }
        UDP => {
            if payload < 8 {
                return 0;
            }
            let dns = dns_nxdomain_v6(input, payload, output);
            if dns > 0 {
                return dns;
            }
            let quote = (40 + payload).min(1232);
            let icmp_len = 8 + quote;
            if output.len() < 40 + icmp_len {
                return 0;
            }
            write_ipv6_header(output, input, icmp_len, ICMPV6);
            output[40] = 1;
            output[41] = 4;
            write16(output, 42, 0);
            write32(output, 44, 0);
            output[48..48 + quote].copy_from_slice(&input[..quote]);
            let pseudo = checksum_sum(output, 8, 32, 0) + icmp_len as u64 + u64::from(ICMPV6);
            write16(output, 42, usize::from(checksum_fold(checksum_sum(output, 40, icmp_len, pseudo))));
            40 + icmp_len
        }
        _ => 0,
    }
}

fn invalid_v4_destination(input: &[u8], at: usize) -> bool {
    let first = input[at];
    let second = input[at + 1];
    first == 0 || first == 127 || first >= 224 || (first == 169 && second == 254)
}

fn invalid_v6_destination(input: &[u8], at: usize) -> bool {
    let first = input[at];
    let second = input[at + 1];
    if first == 0xff || (first == 0xfe && (second & 0xc0) == 0x80) {
        return true;
    }
    let mut nonzero = 0u8;
    let mut prefix_zero = true;
    for i in 0..16 {
        let byte = input[at + i];
        nonzero |= byte;
        if i < 15 && byte != 0 {
            prefix_zero = false;
        }
    }
    nonzero == 0 || (prefix_zero && input[at + 15] == 1)
}

fn dns_question_length(input: &[u8], dns_at: usize, dns_bytes: usize) -> Option<usize> {
    if !(17..=1400).contains(&dns_bytes) {
        return None;
    }
    let flags = read16(input, dns_at + 2);
    if (flags & 0xf800) != 0 || read16(input, dns_at + 4) != 1 {
        return None;
    }
    let mut cursor = dns_at + 12;
    let limit = dns_at + dns_bytes;
    while cursor < limit {
        let len = usize::from(input[cursor]);
        cursor += 1;
        if (len & 0xc0) != 0 {
            return None;
        }
        if len == 0 {
            if cursor + 4 > limit {
                return None;
            }
            return Some(cursor + 4 - dns_at);
        }
        if len > 63 || cursor + len > limit || cursor - dns_at > 255 {
            return None;
        }
        cursor += len;
    }
    None
}

fn write_dns_answer(
    input: &[u8],
    dns_at: usize,
    question_bytes: usize,
    output: &mut [u8],
    answer_at: usize,
) {
    output[answer_at] = input[dns_at];
    output[answer_at + 1] = input[dns_at + 1];
    output[answer_at + 2] = 0x80 | (input[dns_at + 2] & 1);
    output[answer_at + 3] = 3;
    write16(output, answer_at + 4, 1);
    write16(output, answer_at + 6, 0);
    write16(output, answer_at + 8, 0);
    write16(output, answer_at + 10, 0);
    for j in 12..question_bytes {
        output[answer_at + j] = input[dns_at + j];
    }
}

fn dns_nxdomain_v4(input: &[u8], ihl: usize, total: usize, output: &mut [u8]) -> usize {
    if read16(input, ihl + 2) != 53 || total < ihl + 8 + 17 {
        return 0;
    }
    let udp_len = usize::from(read16(input, ihl + 4));
    if udp_len < 8 + 17 || udp_len > total - ihl {
        return 0;
    }
    let dns_at = ihl + 8;
    let Some(question_len) = dns_question_length(input, dns_at, udp_len - 8) else {
        return 0;
    };
    let reply_udp_len = 8 + question_len;
    let reply_len = 20 + reply_udp_len;
    if reply_len > output.len() {
        return 0;
    }
    write_ipv4_header(output, input, reply_len, UDP);
    write16(output, 20, 53);
    write16(output, 22, usize::from(read16(input, ihl)));
    write16(output, 24, reply_udp_len);
    write16(output, 26, 0);
    write_dns_answer(input, dns_at, question_len, output, 28);
    let pseudo = checksum_sum(output, 12, 8, 0) + u64::from(UDP) + reply_udp_len as u64;
    let checksum = checksum_fold(checksum_sum(output, 20, reply_udp_len, pseudo));
    write16(output, 26, if checksum == 0 { 0xffff } else { usize::from(checksum) });
    reply_len
}

fn dns_nxdomain_v6(input: &[u8], payload: usize, output: &mut [u8]) -> usize {
    if read16(input, 42) != 53 || payload < 8 + 17 {
        return 0;
    }
    let udp_len = usize::from(read16(input, 44));
    if udp_len < 8 + 17 || udp_len > payload {
        return 0;
    }
    let Some(question_len) = dns_question_length(input, 48, udp_len - 8) else {
        return 0;
    };
    let reply_udp_len = 8 + question_len;
    let reply_len = 40 + reply_udp_len;
    if reply_len > output.len() {
        return 0;
    }
    write_ipv6_header(output, input, reply_udp_len, UDP);
    write16(output, 40, 53);
    write16(output, 42, usize::from(read16(input, 40)));
    write16(output, 44, reply_udp_len);
    write16(output, 46, 0);
    write_dns_answer(input, 48, question_len, output, 48);
    let pseudo = checksum_sum(output, 8, 32, 0) + reply_udp_len as u64 + u64::from(UDP);
    let checksum = checksum_fold(checksum_sum(output, 40, reply_udp_len, pseudo));
    write16(output, 46, if checksum == 0 { 0xffff } else { usize::from(checksum) });
    reply_len
}

fn write_ipv4_header(output: &mut [u8], input: &[u8], len: usize, proto: u8) {
    output[0] = 0x45;
    output[1] = 0;
    write16(output, 2, len);
    write16(output, 4, 0);
    write16(output, 6, 0x4000);
    output[8] = 64;
    output[9] = proto;
    write16(output, 10, 0);
    for i in 0..4 {
        output[12 + i] = input[16 + i];
        output[16 + i] = input[12 + i];
    }
    write16(output, 10, usize::from(checksum_fold(checksum_sum(output, 0, 20, 0))));
}

fn write_ipv6_header(output: &mut [u8], input: &[u8], payload: usize, next: u8) {
    output[0] = 0x60;
    output[1] = 0;
    output[2] = 0;
    output[3] = 0;
    write16(output, 4, payload);
    output[6] = next;
    output[7] = 64;
    for i in 0..16 {
        output[8 + i] = input[24 + i];
        output[24 + i] = input[8 + i];
    }
}

fn write_tcp_reset(
    output: &mut [u8],
    at: usize,
    input: &[u8],
    input_at: usize,
    payload_bytes: usize,
) {
    write16(output, at, usize::from(read16(input, input_at + 2)));
    write16(output, at + 2, usize::from(read16(input, input_at)));
    let sequence = u32::from_be_bytes([
        input[input_at + 4], input[input_at + 5], input[input_at + 6], input[input_at + 7],
    ]);
    let acknowledgement = u32::from_be_bytes([
        input[input_at + 8], input[input_at + 9], input[input_at + 10], input[input_at + 11],
    ]);
    let flags = input[input_at + 13];
    if (flags & 0x10) != 0 {
        // RFC 793: when the rejected segment carries ACK, RST.SEQ = SEG.ACK.
        write32(output, at + 4, acknowledgement);
        write32(output, at + 8, 0);
        output[at + 13] = 0x04;
    } else {
        // Otherwise ACK the full sequence-space length, including SYN/FIN.
        let syn = if (flags & 0x02) != 0 { 1 } else { 0 };
        let fin = if (flags & 0x01) != 0 { 1 } else { 0 };
        let consumed = payload_bytes + syn + fin;
        write32(output, at + 4, 0);
        write32(output, at + 8, sequence.wrapping_add(consumed as u32));
        output[at + 13] = 0x14;
    }
    output[at + 12] = 0x50;
    write16(output, at + 14, 0);
    write16(output, at + 16, 0);
    write16(output, at + 18, 0);
}

#[inline]
fn read16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_be_bytes([bytes[offset], bytes[offset + 1]])
}

#[inline]
fn write16(bytes: &mut [u8], offset: usize, value: usize) {
    let bytes_to_write = (value as u16).to_be_bytes();
    bytes[offset] = bytes_to_write[0];
    bytes[offset + 1] = bytes_to_write[1];
}

#[inline]
fn write32(bytes: &mut [u8], offset: usize, value: u32) {
    bytes[offset..offset + 4].copy_from_slice(&value.to_be_bytes());
}

fn checksum_sum(bytes: &[u8], at: usize, count: usize, mut sum: u64) -> u64 {
    let mut index = at;
    let end = at + count;
    while index + 1 < end {
        sum += u64::from(u16::from_be_bytes([bytes[index], bytes[index + 1]]));
        index += 2;
    }
    if index < end {
        sum += u64::from(bytes[index]) << 8;
    }
    sum
}

fn checksum_fold(mut sum: u64) -> u16 {
    while (sum >> 16) != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    !(sum as u16)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tcp_syn_returns_ipv4_rst_ack() {
        let mut packet = vec![0u8; 40];
        packet[0] = 0x45;
        packet[2..4].copy_from_slice(&40u16.to_be_bytes());
        packet[8] = 64;
        packet[9] = TCP;
        packet[12..16].copy_from_slice(&[10, 0, 0, 2]);
        packet[16..20].copy_from_slice(&[1, 1, 1, 1]);
        packet[20..22].copy_from_slice(&12345u16.to_be_bytes());
        packet[22..24].copy_from_slice(&443u16.to_be_bytes());
        packet[24..28].copy_from_slice(&100u32.to_be_bytes());
        packet[32] = 0x50;
        packet[33] = 0x02;
        let mut output = [0u8; 1500];
        let length = refusal(&packet, &mut output);
        assert_eq!(length, 40);
        assert_eq!(output[9], TCP);
        assert_eq!(output[20 + 13], 0x14);
        assert_eq!(u16::from_be_bytes([output[20], output[21]]), 443);
        assert_eq!(u16::from_be_bytes([output[22], output[23]]), 12345);
    }

    #[test]
    fn established_tcp_packet_returns_sequence_accurate_rst() {
        let mut packet = vec![0u8; 43];
        packet[0] = 0x45;
        packet[2..4].copy_from_slice(&43u16.to_be_bytes());
        packet[8] = 64;
        packet[9] = TCP;
        packet[12..16].copy_from_slice(&[10, 0, 0, 2]);
        packet[16..20].copy_from_slice(&[1, 1, 1, 1]);
        packet[20..22].copy_from_slice(&12345u16.to_be_bytes());
        packet[22..24].copy_from_slice(&443u16.to_be_bytes());
        packet[24..28].copy_from_slice(&100u32.to_be_bytes());
        packet[28..32].copy_from_slice(&500u32.to_be_bytes());
        packet[32] = 0x50;
        packet[33] = 0x10;
        packet[40..43].copy_from_slice(b"abc");
        let mut output = [0u8; 1500];
        assert_eq!(refusal(&packet, &mut output), 40);
        assert_eq!(output[33], 0x04);
        assert_eq!(u32::from_be_bytes(output[24..28].try_into().unwrap()), 500);
        assert_eq!(u32::from_be_bytes(output[28..32].try_into().unwrap()), 0);
    }

    #[test]
    fn tcp_reset_is_not_answered() {
        let mut packet = vec![0u8; 40];
        packet[0] = 0x45;
        packet[2..4].copy_from_slice(&40u16.to_be_bytes());
        packet[8] = 64;
        packet[9] = TCP;
        packet[12..16].copy_from_slice(&[10, 0, 0, 2]);
        packet[16..20].copy_from_slice(&[1, 1, 1, 1]);
        packet[32] = 0x50;
        packet[33] = 0x04;
        let mut output = [0u8; 1500];
        assert_eq!(refusal(&packet, &mut output), 0);
    }
}
