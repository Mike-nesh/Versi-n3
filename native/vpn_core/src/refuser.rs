use crate::packet::{
    is_invalid_v4_address, is_invalid_v6_address, parse_ip_header, pseudo_header_sum, read_u16,
    read_u32, rfc1071_fold, rfc1071_sum, write_ipv4_header, write_ipv6_header, write_u16,
    write_u32, IpAddrRaw, IpHeaderView, IP_PROTO_ICMP, IP_PROTO_ICMPV6, IP_PROTO_TCP, IP_PROTO_UDP,
    TCP_FLAG_ACK, TCP_FLAG_FIN, TCP_FLAG_RST, TCP_FLAG_SYN,
};
use std::time::Instant;

const MAX_ICMPV6_QUOTE_BYTES: usize = 1_232;
const NANOS_PER_SECOND: u128 = 1_000_000_000;

/// Zero-allocation monotonic token bucket that caps refusal replies per second
/// so QUIC/UDP storms from blocked apps cannot saturate the TUN write queue.
pub(crate) struct RefusalRateLimiter {
    rate_per_sec: u64,
    burst_capacity: u64,
    tokens: u64,
    fractional_nanos: u128,
    last_refill: Instant,
}

impl RefusalRateLimiter {
    pub(crate) fn new(rate_per_sec: u32) -> Self {
        let rate = u64::from(rate_per_sec.max(1));
        let burst = (rate / 4).clamp(64, 512);
        Self {
            rate_per_sec: rate,
            burst_capacity: burst,
            tokens: burst,
            fractional_nanos: 0,
            last_refill: Instant::now(),
        }
    }

    #[inline]
    pub(crate) fn allow(&mut self) -> bool {
        let now = Instant::now();
        let elapsed = now
            .duration_since(self.last_refill)
            .as_nanos()
            .min(5 * NANOS_PER_SECOND);
        if elapsed > 0 {
            let units = elapsed * u128::from(self.rate_per_sec) + self.fractional_nanos;
            let refill = (units / NANOS_PER_SECOND) as u64;
            self.fractional_nanos = units % NANOS_PER_SECOND;
            self.tokens = self.tokens.saturating_add(refill).min(self.burst_capacity);
            self.last_refill = now;
        }
        if self.tokens == 0 {
            return false;
        }
        self.tokens -= 1;
        true
    }
}

#[cfg(test)]
pub(crate) fn refusal(input: &[u8], output: &mut [u8]) -> usize {
    if input.is_empty() || output.is_empty() {
        return 0;
    }
    let Ok(ip) = parse_ip_header(input) else {
        return 0;
    };
    refuse_parsed(input, &ip, output)
}

/// Builds an immediate protocol-accurate refusal packet (TCP RST, DNS NXDOMAIN,
/// or ICMP/ICMPv6 Port Unreachable) using an already-parsed IP header (including
/// traversed IPv6 extension headers) with zero heap allocations.
pub(crate) fn refuse_parsed(input: &[u8], ip: &IpHeaderView, output: &mut [u8]) -> usize {
    match (ip.src_ip, ip.dst_ip) {
        (IpAddrRaw::V4(src), IpAddrRaw::V4(dst)) => {
            if is_invalid_v4_address(&dst) {
                return 0;
            }
            refuse_v4(input, ip, &src, &dst, output)
        }
        (IpAddrRaw::V6(src), IpAddrRaw::V6(dst)) => {
            if is_invalid_v6_address(&dst) {
                return 0;
            }
            refuse_v6(input, ip, &src, &dst, output)
        }
        _ => 0,
    }
}

fn refuse_v4(
    input: &[u8],
    ip: &IpHeaderView,
    src: &[u8; 4],
    dst: &[u8; 4],
    output: &mut [u8],
) -> usize {
    let ihl = ip.header_len;
    let total = ip.total_len;
    match ip.protocol {
        IP_PROTO_TCP => {
            if total < ihl + 20 || output.len() < 40 || (input[ihl + 13] & TCP_FLAG_RST) != 0 {
                return 0;
            }
            let tcp_hdr_words = usize::from(input[ihl + 12] >> 4);
            let tcp_hdr_bytes = tcp_hdr_words * 4;
            if tcp_hdr_words < 5 || total < ihl + tcp_hdr_bytes {
                return 0;
            }
            write_ipv4_header(output, dst, src, 40, IP_PROTO_TCP);
            write_tcp_reset(output, 20, input, ihl, total - ihl - tcp_hdr_bytes);
            let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_TCP, 20);
            write_u16(output, 36, rfc1071_fold(rfc1071_sum(&output[20..40], pseudo)));
            40
        }
        IP_PROTO_UDP => {
            if total < ihl + 8 {
                return 0;
            }
            let dns = dns_nxdomain_v4(input, ip, src, dst, output);
            if dns > 0 {
                return dns;
            }
            let quote = (ihl + 8).min(total);
            let reply_size = 20 + 8 + quote;
            if output.len() < reply_size {
                return 0;
            }
            write_ipv4_header(output, dst, src, reply_size, IP_PROTO_ICMP);
            output[20] = 3; // Destination Unreachable
            output[21] = 3; // Port Unreachable
            write_u16(output, 22, 0);
            write_u32(output, 24, 0);
            output[28..28 + quote].copy_from_slice(&input[..quote]);
            write_u16(
                output,
                22,
                rfc1071_fold(rfc1071_sum(&output[20..reply_size], 0)),
            );
            reply_size
        }
        _ => 0,
    }
}

fn refuse_v6(
    input: &[u8],
    ip: &IpHeaderView,
    src: &[u8; 16],
    dst: &[u8; 16],
    output: &mut [u8],
) -> usize {
    let transport_at = ip.header_len;
    let transport_len = ip.total_len.saturating_sub(transport_at);
    match ip.protocol {
        IP_PROTO_TCP => {
            if transport_len < 20
                || output.len() < 60
                || (input[transport_at + 13] & TCP_FLAG_RST) != 0
            {
                return 0;
            }
            let tcp_hdr_words = usize::from(input[transport_at + 12] >> 4);
            let tcp_hdr_bytes = tcp_hdr_words * 4;
            if tcp_hdr_words < 5 || transport_len < tcp_hdr_bytes {
                return 0;
            }
            write_ipv6_header(output, dst, src, 20, IP_PROTO_TCP);
            write_tcp_reset(
                output,
                40,
                input,
                transport_at,
                transport_len - tcp_hdr_bytes,
            );
            let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_TCP, 20);
            write_u16(output, 56, rfc1071_fold(rfc1071_sum(&output[40..60], pseudo)));
            60
        }
        IP_PROTO_UDP => {
            if transport_len < 8 {
                return 0;
            }
            let dns = dns_nxdomain_v6(input, ip, src, dst, output);
            if dns > 0 {
                return dns;
            }
            let quote = ip.total_len.min(MAX_ICMPV6_QUOTE_BYTES);
            let icmp_len = 8 + quote;
            if output.len() < 40 + icmp_len {
                return 0;
            }
            write_ipv6_header(output, dst, src, icmp_len, IP_PROTO_ICMPV6);
            output[40] = 1; // Destination Unreachable
            output[41] = 4; // Port Unreachable
            write_u16(output, 42, 0);
            write_u32(output, 44, 0);
            output[48..48 + quote].copy_from_slice(&input[..quote]);
            let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_ICMPV6, icmp_len);
            write_u16(
                output,
                42,
                rfc1071_fold(rfc1071_sum(&output[40..40 + icmp_len], pseudo)),
            );
            40 + icmp_len
        }
        _ => 0,
    }
}

fn dns_question_length(input: &[u8], dns_at: usize, dns_bytes: usize) -> Option<usize> {
    if !(17..=1400).contains(&dns_bytes) {
        return None;
    }
    let flags = read_u16(input, dns_at + 2);
    if (flags & 0xf800) != 0 || read_u16(input, dns_at + 4) != 1 {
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

fn write_dns_nxdomain_body(
    input: &[u8],
    dns_at: usize,
    question_bytes: usize,
    output: &mut [u8],
    answer_at: usize,
) {
    output[answer_at] = input[dns_at];
    output[answer_at + 1] = input[dns_at + 1];
    output[answer_at + 2] = 0x80 | (input[dns_at + 2] & 1);
    output[answer_at + 3] = 3; // NXDOMAIN
    write_u16(output, answer_at + 4, 1);
    write_u16(output, answer_at + 6, 0);
    write_u16(output, answer_at + 8, 0);
    write_u16(output, answer_at + 10, 0);
    output[answer_at + 12..answer_at + question_bytes]
        .copy_from_slice(&input[dns_at + 12..dns_at + question_bytes]);
}

fn dns_nxdomain_v4(
    input: &[u8],
    ip: &IpHeaderView,
    src: &[u8; 4],
    dst: &[u8; 4],
    output: &mut [u8],
) -> usize {
    let ihl = ip.header_len;
    if read_u16(input, ihl + 2) != 53 || ip.total_len < ihl + 8 + 17 {
        return 0;
    }
    let udp_len = usize::from(read_u16(input, ihl + 4));
    if udp_len < 8 + 17 || udp_len > ip.total_len - ihl {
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
    write_ipv4_header(output, dst, src, reply_len, IP_PROTO_UDP);
    write_u16(output, 20, 53);
    write_u16(output, 22, read_u16(input, ihl));
    write_u16(output, 24, reply_udp_len as u16);
    write_u16(output, 26, 0);
    write_dns_nxdomain_body(input, dns_at, question_len, output, 28);
    let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_UDP, reply_udp_len);
    let checksum = rfc1071_fold(rfc1071_sum(&output[20..reply_len], pseudo));
    write_u16(output, 26, if checksum == 0 { 0xffff } else { checksum });
    reply_len
}

fn dns_nxdomain_v6(
    input: &[u8],
    ip: &IpHeaderView,
    src: &[u8; 16],
    dst: &[u8; 16],
    output: &mut [u8],
) -> usize {
    let udp_at = ip.header_len;
    let transport_len = ip.total_len.saturating_sub(udp_at);
    if read_u16(input, udp_at + 2) != 53 || transport_len < 8 + 17 {
        return 0;
    }
    let udp_len = usize::from(read_u16(input, udp_at + 4));
    if udp_len < 8 + 17 || udp_len > transport_len {
        return 0;
    }
    let dns_at = udp_at + 8;
    let Some(question_len) = dns_question_length(input, dns_at, udp_len - 8) else {
        return 0;
    };
    let reply_udp_len = 8 + question_len;
    let reply_len = 40 + reply_udp_len;
    if reply_len > output.len() {
        return 0;
    }
    write_ipv6_header(output, dst, src, reply_udp_len, IP_PROTO_UDP);
    write_u16(output, 40, 53);
    write_u16(output, 42, read_u16(input, udp_at));
    write_u16(output, 44, reply_udp_len as u16);
    write_u16(output, 46, 0);
    write_dns_nxdomain_body(input, dns_at, question_len, output, 48);
    let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_UDP, reply_udp_len);
    let checksum = rfc1071_fold(rfc1071_sum(&output[40..reply_len], pseudo));
    write_u16(output, 46, if checksum == 0 { 0xffff } else { checksum });
    reply_len
}

fn write_tcp_reset(
    output: &mut [u8],
    at: usize,
    input: &[u8],
    input_at: usize,
    payload_bytes: usize,
) {
    write_u16(output, at, read_u16(input, input_at + 2));
    write_u16(output, at + 2, read_u16(input, input_at));
    let sequence = read_u32(input, input_at + 4);
    let acknowledgement = read_u32(input, input_at + 8);
    let flags = input[input_at + 13];
    if (flags & TCP_FLAG_ACK) != 0 {
        // RFC 793: when the rejected segment carries ACK, RST.SEQ = SEG.ACK.
        write_u32(output, at + 4, acknowledgement);
        write_u32(output, at + 8, 0);
        output[at + 13] = TCP_FLAG_RST;
    } else {
        // Otherwise ACK the full sequence-space length, including SYN/FIN.
        let syn = usize::from((flags & TCP_FLAG_SYN) != 0);
        let fin = usize::from((flags & TCP_FLAG_FIN) != 0);
        let consumed = payload_bytes + syn + fin;
        write_u32(output, at + 4, 0);
        write_u32(output, at + 8, sequence.wrapping_add(consumed as u32));
        output[at + 13] = TCP_FLAG_RST | TCP_FLAG_ACK;
    }
    output[at + 12] = 0x50;
    write_u16(output, at + 14, 0);
    write_u16(output, at + 16, 0);
    write_u16(output, at + 18, 0);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packet::{
        build_tcp_reply, FlowTuple, TransportProto, IPV6_EXT_HOP_BY_HOP,
    };

    #[test]
    fn tcp_syn_returns_ipv4_rst_ack() {
        let reverse = FlowTuple {
            proto: TransportProto::Tcp,
            src_ip: IpAddrRaw::V4([1, 1, 1, 1]),
            src_port: 443,
            dst_ip: IpAddrRaw::V4([10, 0, 0, 2]),
            dst_port: 12345,
        };
        let mut packet = [0u8; 1500];
        let len = build_tcp_reply(&reverse, 100, 0, TCP_FLAG_SYN, 65535, None, &[], 1500, &mut packet);
        let mut output = [0u8; 1500];
        let reply_len = refusal(&packet[..len], &mut output);
        assert_eq!(reply_len, 40);
        assert_eq!(output[9], IP_PROTO_TCP);
        assert_eq!(output[33], TCP_FLAG_RST | TCP_FLAG_ACK);
        assert_eq!(read_u16(&output, 20), 443);
        assert_eq!(read_u16(&output, 22), 12345);
        assert_eq!(read_u32(&output, 28), 101);
    }

    #[test]
    fn established_tcp_packet_returns_sequence_accurate_rst() {
        let reverse = FlowTuple {
            proto: TransportProto::Tcp,
            src_ip: IpAddrRaw::V4([1, 1, 1, 1]),
            src_port: 443,
            dst_ip: IpAddrRaw::V4([10, 0, 0, 2]),
            dst_port: 12345,
        };
        let mut packet = [0u8; 1500];
        let len = build_tcp_reply(&reverse, 100, 500, TCP_FLAG_ACK, 65535, None, b"abc", 1500, &mut packet);
        let mut output = [0u8; 1500];
        assert_eq!(refusal(&packet[..len], &mut output), 40);
        assert_eq!(output[33], TCP_FLAG_RST);
        assert_eq!(read_u32(&output, 24), 500);
        assert_eq!(read_u32(&output, 28), 0);
    }

    #[test]
    fn tcp_reset_is_not_answered() {
        let reverse = FlowTuple {
            proto: TransportProto::Tcp,
            src_ip: IpAddrRaw::V4([1, 1, 1, 1]),
            src_port: 443,
            dst_ip: IpAddrRaw::V4([10, 0, 0, 2]),
            dst_port: 12345,
        };
        let mut packet = [0u8; 1500];
        let len = build_tcp_reply(&reverse, 100, 0, TCP_FLAG_RST, 0, None, &[], 1500, &mut packet);
        let mut output = [0u8; 1500];
        assert_eq!(refusal(&packet[..len], &mut output), 0);
    }

    #[test]
    fn ipv6_with_extension_header_tcp_syn_returns_rst() {
        let src = [0xfd, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1];
        let dst = [0x26, 0x06, 0x47, 0, 0x47, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11];
        let mut packet = [0u8; 68];
        write_ipv6_header(&mut packet, &src, &dst, 28, IPV6_EXT_HOP_BY_HOP);
        packet[40] = IP_PROTO_TCP;
        packet[41] = 0; // 8-byte Hop-by-Hop header
        write_u16(&mut packet, 48, 50000);
        write_u16(&mut packet, 50, 443);
        write_u32(&mut packet, 52, 777);
        packet[60] = 0x50;
        packet[61] = TCP_FLAG_SYN;

        let mut output = [0u8; 1500];
        let reply_len = refusal(&packet, &mut output);
        assert_eq!(reply_len, 60);
        assert_eq!(output[6], IP_PROTO_TCP);
        assert_eq!(output[53], TCP_FLAG_RST | TCP_FLAG_ACK);
        assert_eq!(read_u32(&output, 48), 778);
    }

    #[test]
    fn rate_limiter_enforces_burst_bound() {
        let mut limiter = RefusalRateLimiter::new(256);
        let mut allowed = 0u32;
        for _ in 0..1000 {
            if limiter.allow() {
                allowed += 1;
            }
        }
        assert!((64..=128).contains(&allowed));
    }
}
