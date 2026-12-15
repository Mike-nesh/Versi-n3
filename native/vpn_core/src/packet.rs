use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};

pub const IP_PROTO_ICMP: u8 = 1;
pub const IP_PROTO_TCP: u8 = 6;
pub const IP_PROTO_UDP: u8 = 17;
pub const IP_PROTO_ICMPV6: u8 = 58;

pub const IPV6_EXT_HOP_BY_HOP: u8 = 0;
pub const IPV6_EXT_ROUTING: u8 = 43;
pub const IPV6_EXT_FRAGMENT: u8 = 44;
pub const IPV6_EXT_ESP: u8 = 50;
pub const IPV6_EXT_AUTH: u8 = 51;
pub const IPV6_EXT_DEST_OPTIONS: u8 = 60;

pub const TCP_FLAG_FIN: u8 = 0x01;
pub const TCP_FLAG_SYN: u8 = 0x02;
pub const TCP_FLAG_RST: u8 = 0x04;
pub const TCP_FLAG_PSH: u8 = 0x08;
pub const TCP_FLAG_ACK: u8 = 0x10;

pub const MIN_IPV4_MTU: u16 = 576;
pub const MIN_IPV6_MTU: u16 = 1_280;
pub const MAX_TUN_PACKET_BYTES: usize = 1_500;
pub const MAX_ICMP_TOO_BIG_BYTES: usize = 1_280;
const MAX_IPV6_EXT_HEADERS: usize = 8;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum IpAddrRaw {
    V4([u8; 4]),
    V6([u8; 16]),
}

impl IpAddrRaw {
    #[inline]
    pub const fn version(self) -> u8 {
        match self {
            Self::V4(_) => 4,
            Self::V6(_) => 6,
        }
    }

    #[inline]
    pub const fn to_std(self) -> IpAddr {
        match self {
            Self::V4(b) => IpAddr::V4(Ipv4Addr::new(b[0], b[1], b[2], b[3])),
            Self::V6(b) => IpAddr::V6(Ipv6Addr::new(
                u16::from_be_bytes([b[0], b[1]]),
                u16::from_be_bytes([b[2], b[3]]),
                u16::from_be_bytes([b[4], b[5]]),
                u16::from_be_bytes([b[6], b[7]]),
                u16::from_be_bytes([b[8], b[9]]),
                u16::from_be_bytes([b[10], b[11]]),
                u16::from_be_bytes([b[12], b[13]]),
                u16::from_be_bytes([b[14], b[15]]),
            )),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum TransportProto {
    Tcp = IP_PROTO_TCP,
    Udp = IP_PROTO_UDP,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct FlowTuple {
    pub proto: TransportProto,
    pub src_ip: IpAddrRaw,
    pub src_port: u16,
    pub dst_ip: IpAddrRaw,
    pub dst_port: u16,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct IpHeaderView {
    pub version: u8,
    pub src_ip: IpAddrRaw,
    pub dst_ip: IpAddrRaw,
    pub protocol: u8,
    pub header_len: usize,
    pub total_len: usize,
    pub dont_fragment: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TcpHeaderView {
    pub src_port: u16,
    pub dst_port: u16,
    pub seq: u32,
    pub ack: u32,
    pub header_len: usize,
    pub flags: u8,
    pub window: u16,
    pub mss: Option<u16>,
    pub payload_offset: usize,
    pub payload_len: usize,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct UdpHeaderView {
    pub src_port: u16,
    pub dst_port: u16,
    pub udp_len: usize,
    pub payload_offset: usize,
    pub payload_len: usize,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ParsedTransport {
    Tcp(TcpHeaderView),
    Udp(UdpHeaderView),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ParsedPacket {
    pub ip: IpHeaderView,
    pub transport: ParsedTransport,
}

impl ParsedPacket {
    #[inline]
    pub const fn flow_tuple(&self) -> FlowTuple {
        match self.transport {
            ParsedTransport::Tcp(tcp) => FlowTuple {
                proto: TransportProto::Tcp,
                src_ip: self.ip.src_ip,
                src_port: tcp.src_port,
                dst_ip: self.ip.dst_ip,
                dst_port: tcp.dst_port,
            },
            ParsedTransport::Udp(udp) => FlowTuple {
                proto: TransportProto::Udp,
                src_ip: self.ip.src_ip,
                src_port: udp.src_port,
                dst_ip: self.ip.dst_ip,
                dst_port: udp.dst_port,
            },
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PacketError {
    Malformed,
    Fragmented,
    UnsupportedProtocol(u8),
    InvalidSource,
    InvalidDestination,
    BadChecksum,
    TooBig { effective_mtu: u16 },
}

#[inline]
pub fn read_u16(buf: &[u8], offset: usize) -> u16 {
    u16::from_be_bytes([buf[offset], buf[offset + 1]])
}

#[inline]
pub fn read_u32(buf: &[u8], offset: usize) -> u32 {
    u32::from_be_bytes([
        buf[offset],
        buf[offset + 1],
        buf[offset + 2],
        buf[offset + 3],
    ])
}

#[inline]
pub fn write_u16(buf: &mut [u8], offset: usize, value: u16) {
    let bytes = value.to_be_bytes();
    buf[offset] = bytes[0];
    buf[offset + 1] = bytes[1];
}

#[inline]
pub fn write_u32(buf: &mut [u8], offset: usize, value: u32) {
    buf[offset..offset + 4].copy_from_slice(&value.to_be_bytes());
}

#[inline]
pub fn rfc1071_sum(data: &[u8], mut sum: u64) -> u64 {
    let mut chunks = data.chunks_exact(2);
    for chunk in &mut chunks {
        sum += u64::from(u16::from_be_bytes([chunk[0], chunk[1]]));
    }
    if let Some(&last) = chunks.remainder().first() {
        sum += u64::from(last) << 8;
    }
    sum
}

#[inline]
pub fn rfc1071_fold(mut sum: u64) -> u16 {
    while (sum >> 16) != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    !(sum as u16)
}

#[inline]
pub fn pseudo_header_sum(src: IpAddrRaw, dst: IpAddrRaw, protocol: u8, length: usize) -> u64 {
    let base = u64::from(protocol) + (length as u64);
    match (src, dst) {
        (IpAddrRaw::V4(s), IpAddrRaw::V4(d)) => rfc1071_sum(&d, rfc1071_sum(&s, base)),
        (IpAddrRaw::V6(s), IpAddrRaw::V6(d)) => rfc1071_sum(&d, rfc1071_sum(&s, base)),
        _ => base,
    }
}

#[inline]
pub fn is_invalid_v4_address(addr: &[u8; 4]) -> bool {
    let first = addr[0];
    let second = addr[1];
    first == 0 || first == 127 || first >= 224 || (first == 169 && second == 254)
}

#[inline]
pub fn is_invalid_v6_address(addr: &[u8; 16]) -> bool {
    if addr[0] == 0xff || (addr[0] == 0xfe && (addr[1] & 0xc0) == 0x80) {
        return true;
    }
    let mut nonzero = 0u8;
    let mut prefix_zero = true;
    for (idx, &byte) in addr.iter().enumerate() {
        nonzero |= byte;
        if idx < 15 && byte != 0 {
            prefix_zero = false;
        }
    }
    nonzero == 0 || (prefix_zero && addr[15] == 1)
}

pub fn parse_ip_header(buf: &[u8]) -> Result<IpHeaderView, PacketError> {
    if buf.len() < 20 || buf.len() > MAX_TUN_PACKET_BYTES {
        return Err(PacketError::Malformed);
    }
    match buf[0] >> 4 {
        4 => parse_ipv4_header(buf),
        6 => parse_ipv6_header(buf),
        _ => Err(PacketError::Malformed),
    }
}

fn parse_ipv4_header(buf: &[u8]) -> Result<IpHeaderView, PacketError> {
    let ihl = usize::from(buf[0] & 0x0f) * 4;
    if !(20..=60).contains(&ihl) || buf.len() < ihl {
        return Err(PacketError::Malformed);
    }
    let total_len = usize::from(read_u16(buf, 2));
    if total_len < ihl || total_len != buf.len() {
        return Err(PacketError::Malformed);
    }
    if rfc1071_fold(rfc1071_sum(&buf[..ihl], 0)) != 0 {
        return Err(PacketError::BadChecksum);
    }
    let flags_frag = read_u16(buf, 6);
    if (flags_frag & 0x3fff) != 0 {
        return Err(PacketError::Fragmented);
    }
    let mut src = [0u8; 4];
    let mut dst = [0u8; 4];
    src.copy_from_slice(&buf[12..16]);
    dst.copy_from_slice(&buf[16..20]);
    Ok(IpHeaderView {
        version: 4,
        src_ip: IpAddrRaw::V4(src),
        dst_ip: IpAddrRaw::V4(dst),
        protocol: buf[9],
        header_len: ihl,
        total_len,
        dont_fragment: (flags_frag & 0x4000) != 0,
    })
}

fn parse_ipv6_header(buf: &[u8]) -> Result<IpHeaderView, PacketError> {
    if buf.len() < 40 {
        return Err(PacketError::Malformed);
    }
    let payload_len = usize::from(read_u16(buf, 4));
    let total_len = 40usize
        .checked_add(payload_len)
        .ok_or(PacketError::Malformed)?;
    if payload_len == 0 || total_len != buf.len() {
        return Err(PacketError::Malformed);
    }

    let mut src = [0u8; 16];
    let mut dst = [0u8; 16];
    src.copy_from_slice(&buf[8..24]);
    dst.copy_from_slice(&buf[24..40]);

    let mut next_header = buf[6];
    let mut cursor = 40usize;

    for _ in 0..MAX_IPV6_EXT_HEADERS {
        match next_header {
            IPV6_EXT_HOP_BY_HOP | IPV6_EXT_ROUTING | IPV6_EXT_DEST_OPTIONS => {
                if cursor + 8 > total_len {
                    return Err(PacketError::Malformed);
                }
                let ext_len = (usize::from(buf[cursor + 1]) + 1) * 8;
                if cursor + ext_len > total_len {
                    return Err(PacketError::Malformed);
                }
                next_header = buf[cursor];
                cursor += ext_len;
            }
            IPV6_EXT_AUTH => {
                if cursor + 8 > total_len {
                    return Err(PacketError::Malformed);
                }
                let ext_len = (usize::from(buf[cursor + 1]) + 2) * 4;
                if ext_len < 8 || cursor + ext_len > total_len {
                    return Err(PacketError::Malformed);
                }
                next_header = buf[cursor];
                cursor += ext_len;
            }
            IPV6_EXT_FRAGMENT => {
                if cursor + 8 > total_len {
                    return Err(PacketError::Malformed);
                }
                let frag_off_flags = read_u16(buf, cursor + 2);
                // Atomic fragments (offset == 0 && M == 0) may be traversed per RFC 6946.
                if (frag_off_flags & 0xfff9) != 0 {
                    return Err(PacketError::Fragmented);
                }
                next_header = buf[cursor];
                cursor += 8;
            }
            IPV6_EXT_ESP => return Err(PacketError::UnsupportedProtocol(IPV6_EXT_ESP)),
            _ => break,
        }
    }

    if matches!(
        next_header,
        IPV6_EXT_HOP_BY_HOP
            | IPV6_EXT_ROUTING
            | IPV6_EXT_FRAGMENT
            | IPV6_EXT_DEST_OPTIONS
            | IPV6_EXT_AUTH
    ) {
        return Err(PacketError::Malformed);
    }

    Ok(IpHeaderView {
        version: 6,
        src_ip: IpAddrRaw::V6(src),
        dst_ip: IpAddrRaw::V6(dst),
        protocol: next_header,
        header_len: cursor,
        total_len,
        dont_fragment: true,
    })
}

pub fn parse_tun_packet(
    buf: &[u8],
    effective_mtu: u16,
    expected_v4: &[u8; 4],
    expected_v6: &[u8; 16],
) -> Result<ParsedPacket, PacketError> {
    let ip = parse_ip_header(buf)?;

    match (ip.src_ip, ip.dst_ip) {
        (IpAddrRaw::V4(src), IpAddrRaw::V4(dst)) => {
            if &src != expected_v4 {
                return Err(PacketError::InvalidSource);
            }
            if is_invalid_v4_address(&dst) {
                return Err(PacketError::InvalidDestination);
            }
        }
        (IpAddrRaw::V6(src), IpAddrRaw::V6(dst)) => {
            if &src != expected_v6 {
                return Err(PacketError::InvalidSource);
            }
            if is_invalid_v6_address(&dst) {
                return Err(PacketError::InvalidDestination);
            }
        }
        _ => return Err(PacketError::Malformed),
    }

    let transport = match ip.protocol {
        IP_PROTO_TCP => ParsedTransport::Tcp(parse_tcp_segment(buf, &ip)?),
        IP_PROTO_UDP => ParsedTransport::Udp(parse_udp_datagram(buf, &ip)?),
        other => return Err(PacketError::UnsupportedProtocol(other)),
    };

    if effective_mtu >= MIN_IPV6_MTU && ip.total_len > usize::from(effective_mtu) {
        return Err(PacketError::TooBig { effective_mtu });
    }

    Ok(ParsedPacket { ip, transport })
}

fn parse_tcp_segment(buf: &[u8], ip: &IpHeaderView) -> Result<TcpHeaderView, PacketError> {
    let tcp_at = ip.header_len;
    let tcp_bytes = ip
        .total_len
        .checked_sub(tcp_at)
        .ok_or(PacketError::Malformed)?;
    if tcp_bytes < 20 {
        return Err(PacketError::Malformed);
    }
    let data_offset_byte = buf[tcp_at + 12];
    if (data_offset_byte & 0x0e) != 0 {
        return Err(PacketError::Malformed);
    }
    let header_len = usize::from(data_offset_byte >> 4) * 4;
    if !(20..=60).contains(&header_len) || header_len > tcp_bytes {
        return Err(PacketError::Malformed);
    }
    let src_port = read_u16(buf, tcp_at);
    let dst_port = read_u16(buf, tcp_at + 2);
    if src_port == 0 || dst_port == 0 {
        return Err(PacketError::Malformed);
    }
    let flags = buf[tcp_at + 13];
    if (flags & TCP_FLAG_SYN) != 0 && (flags & (TCP_FLAG_FIN | TCP_FLAG_RST)) != 0 {
        return Err(PacketError::Malformed);
    }

    let pseudo = pseudo_header_sum(ip.src_ip, ip.dst_ip, IP_PROTO_TCP, tcp_bytes);
    if rfc1071_fold(rfc1071_sum(&buf[tcp_at..ip.total_len], pseudo)) != 0 {
        return Err(PacketError::BadChecksum);
    }

    let mut mss = None;
    if (flags & TCP_FLAG_SYN) != 0 && header_len > 20 {
        let mut cursor = tcp_at + 20;
        let end = tcp_at + header_len;
        while cursor < end {
            let kind = buf[cursor];
            if kind == 0 {
                break;
            }
            if kind == 1 {
                cursor += 1;
                continue;
            }
            if cursor + 2 > end {
                return Err(PacketError::Malformed);
            }
            let opt_len = usize::from(buf[cursor + 1]);
            if opt_len < 2 || cursor + opt_len > end {
                return Err(PacketError::Malformed);
            }
            if kind == 2 && opt_len == 4 {
                let observed = read_u16(buf, cursor + 2);
                if observed < 536 {
                    return Err(PacketError::Malformed);
                }
                mss = Some(observed);
            }
            cursor += opt_len;
        }
    }

    Ok(TcpHeaderView {
        src_port,
        dst_port,
        seq: read_u32(buf, tcp_at + 4),
        ack: read_u32(buf, tcp_at + 8),
        header_len,
        flags,
        window: read_u16(buf, tcp_at + 14),
        mss,
        payload_offset: tcp_at + header_len,
        payload_len: tcp_bytes - header_len,
    })
}

fn parse_udp_datagram(buf: &[u8], ip: &IpHeaderView) -> Result<UdpHeaderView, PacketError> {
    let udp_at = ip.header_len;
    let ip_payload = ip
        .total_len
        .checked_sub(udp_at)
        .ok_or(PacketError::Malformed)?;
    if ip_payload < 8 {
        return Err(PacketError::Malformed);
    }
    let udp_len = usize::from(read_u16(buf, udp_at + 4));
    if udp_len < 8 || udp_len != ip_payload {
        return Err(PacketError::Malformed);
    }
    let src_port = read_u16(buf, udp_at);
    let dst_port = read_u16(buf, udp_at + 2);
    if src_port == 0 || dst_port == 0 {
        return Err(PacketError::Malformed);
    }

    let stored_checksum = read_u16(buf, udp_at + 6);
    if ip.version == 6 && stored_checksum == 0 {
        return Err(PacketError::BadChecksum);
    }
    if stored_checksum != 0 {
        let pseudo = pseudo_header_sum(ip.src_ip, ip.dst_ip, IP_PROTO_UDP, udp_len);
        if rfc1071_fold(rfc1071_sum(&buf[udp_at..udp_at + udp_len], pseudo)) != 0 {
            return Err(PacketError::BadChecksum);
        }
    }

    Ok(UdpHeaderView {
        src_port,
        dst_port,
        udp_len,
        payload_offset: udp_at + 8,
        payload_len: udp_len - 8,
    })
}

pub fn write_ipv4_header(
    out: &mut [u8],
    src: &[u8; 4],
    dst: &[u8; 4],
    total_len: usize,
    protocol: u8,
) {
    out[0] = 0x45;
    out[1] = 0;
    write_u16(out, 2, total_len as u16);
    write_u16(out, 4, 0);
    write_u16(out, 6, 0x4000);
    out[8] = 64;
    out[9] = protocol;
    write_u16(out, 10, 0);
    out[12..16].copy_from_slice(src);
    out[16..20].copy_from_slice(dst);
    let checksum = rfc1071_fold(rfc1071_sum(&out[..20], 0));
    write_u16(out, 10, checksum);
}

pub fn write_ipv6_header(
    out: &mut [u8],
    src: &[u8; 16],
    dst: &[u8; 16],
    payload_len: usize,
    next_header: u8,
) {
    out[0] = 0x60;
    out[1] = 0;
    out[2] = 0;
    out[3] = 0;
    write_u16(out, 4, payload_len as u16);
    out[6] = next_header;
    out[7] = 64;
    out[8..24].copy_from_slice(src);
    out[24..40].copy_from_slice(dst);
}

/// Builds a reverse-direction UDP packet (remote -> app) into `out`.
pub fn build_udp_reply(
    tuple: &FlowTuple,
    payload: &[u8],
    mtu: u16,
    out: &mut [u8],
) -> usize {
    if !(MIN_IPV6_MTU..=MAX_TUN_PACKET_BYTES as u16).contains(&mtu) {
        return 0;
    }
    let ip_hdr_len = if tuple.src_ip.version() == 4 { 20 } else { 40 };
    let udp_len = 8 + payload.len();
    let total_len = ip_hdr_len + udp_len;
    if total_len > usize::from(mtu) || total_len > out.len() {
        return 0;
    }

    match (tuple.dst_ip, tuple.src_ip) {
        (IpAddrRaw::V4(src), IpAddrRaw::V4(dst)) => {
            write_ipv4_header(out, &src, &dst, total_len, IP_PROTO_UDP);
        }
        (IpAddrRaw::V6(src), IpAddrRaw::V6(dst)) => {
            write_ipv6_header(out, &src, &dst, udp_len, IP_PROTO_UDP);
        }
        _ => return 0,
    }

    write_u16(out, ip_hdr_len, tuple.dst_port);
    write_u16(out, ip_hdr_len + 2, tuple.src_port);
    write_u16(out, ip_hdr_len + 4, udp_len as u16);
    write_u16(out, ip_hdr_len + 6, 0);
    out[ip_hdr_len + 8..total_len].copy_from_slice(payload);

    let pseudo = pseudo_header_sum(tuple.dst_ip, tuple.src_ip, IP_PROTO_UDP, udp_len);
    let checksum = rfc1071_fold(rfc1071_sum(&out[ip_hdr_len..total_len], pseudo));
    write_u16(out, ip_hdr_len + 6, if checksum == 0 { 0xffff } else { checksum });
    total_len
}

/// Builds a reverse-direction TCP segment (remote -> app) into `out`.
#[allow(clippy::too_many_arguments)]
pub fn build_tcp_reply(
    tuple: &FlowTuple,
    seq: u32,
    ack: u32,
    flags: u8,
    window: u16,
    syn_mss: Option<u16>,
    payload: &[u8],
    mtu: u16,
    out: &mut [u8],
) -> usize {
    if !(MIN_IPV6_MTU..=MAX_TUN_PACKET_BYTES as u16).contains(&mtu) {
        return 0;
    }
    if (flags & TCP_FLAG_SYN) != 0 && (flags & (TCP_FLAG_FIN | TCP_FLAG_RST)) != 0 {
        return 0;
    }
    let options_len = match syn_mss {
        Some(mss) if (flags & TCP_FLAG_SYN) != 0 && (536..=1460).contains(&mss) => 4,
        Some(_) => return 0,
        None => 0,
    };
    let ip_hdr_len = if tuple.src_ip.version() == 4 { 20 } else { 40 };
    let tcp_hdr_len = 20 + options_len;
    let tcp_total = tcp_hdr_len + payload.len();
    let total_len = ip_hdr_len + tcp_total;
    if total_len > usize::from(mtu) || total_len > out.len() {
        return 0;
    }

    match (tuple.dst_ip, tuple.src_ip) {
        (IpAddrRaw::V4(src), IpAddrRaw::V4(dst)) => {
            write_ipv4_header(out, &src, &dst, total_len, IP_PROTO_TCP);
        }
        (IpAddrRaw::V6(src), IpAddrRaw::V6(dst)) => {
            write_ipv6_header(out, &src, &dst, tcp_total, IP_PROTO_TCP);
        }
        _ => return 0,
    }

    let at = ip_hdr_len;
    write_u16(out, at, tuple.dst_port);
    write_u16(out, at + 2, tuple.src_port);
    write_u32(out, at + 4, seq);
    write_u32(out, at + 8, ack);
    out[at + 12] = ((tcp_hdr_len / 4) as u8) << 4;
    out[at + 13] = flags;
    write_u16(out, at + 14, window);
    write_u16(out, at + 16, 0);
    write_u16(out, at + 18, 0);
    if let Some(mss) = syn_mss {
        if options_len == 4 {
            out[at + 20] = 2;
            out[at + 21] = 4;
            write_u16(out, at + 22, mss);
        }
    }
    out[at + tcp_hdr_len..total_len].copy_from_slice(payload);

    let pseudo = pseudo_header_sum(tuple.dst_ip, tuple.src_ip, IP_PROTO_TCP, tcp_total);
    let checksum = rfc1071_fold(rfc1071_sum(&out[at..total_len], pseudo));
    write_u16(out, at + 16, checksum);
    total_len
}

/// Synthesizes ICMPv4 Fragmentation Needed (Type 3, Code 4) or ICMPv6 Packet Too Big (Type 2, Code 0).
pub fn build_icmp_too_big(original: &[u8], mtu: u16, out: &mut [u8]) -> usize {
    let Ok(ip) = parse_ip_header(original) else {
        return 0;
    };
    if original.len() <= usize::from(mtu) {
        return 0;
    }
    if ip.protocol != IP_PROTO_TCP && ip.protocol != IP_PROTO_UDP {
        return 0;
    }
    match (ip.src_ip, ip.dst_ip) {
        (IpAddrRaw::V4(src), IpAddrRaw::V4(dst)) => {
            if !ip.dont_fragment
                || !(MIN_IPV4_MTU..=MAX_TUN_PACKET_BYTES as u16).contains(&mtu)
                || is_invalid_v4_address(&src)
                || is_invalid_v4_address(&dst)
            {
                return 0;
            }
            let quoted = (ip.header_len + 8).min(original.len());
            let total_reply = 20 + 8 + quoted;
            if total_reply > out.len()
                || total_reply > usize::from(mtu)
                || total_reply > MAX_ICMP_TOO_BIG_BYTES
            {
                return 0;
            }
            write_ipv4_header(out, &dst, &src, total_reply, IP_PROTO_ICMP);
            out[20] = 3;
            out[21] = 4;
            write_u16(out, 22, 0);
            write_u16(out, 24, 0);
            write_u16(out, 26, mtu);
            out[28..28 + quoted].copy_from_slice(&original[..quoted]);
            let icmp_csum = rfc1071_fold(rfc1071_sum(&out[20..total_reply], 0));
            write_u16(out, 22, icmp_csum);
            total_reply
        }
        (IpAddrRaw::V6(src), IpAddrRaw::V6(dst)) => {
            if !(MIN_IPV6_MTU..=MAX_TUN_PACKET_BYTES as u16).contains(&mtu)
                || is_invalid_v6_address(&src)
                || is_invalid_v6_address(&dst)
            {
                return 0;
            }
            let max_quote = original
                .len()
                .min(MAX_ICMP_TOO_BIG_BYTES - 48)
                .min(out.len().saturating_sub(48))
                .min(usize::from(mtu).saturating_sub(48));
            if max_quote < 48 {
                return 0;
            }
            let icmp_len = 8 + max_quote;
            let total_reply = 40 + icmp_len;
            write_ipv6_header(out, &dst, &src, icmp_len, IP_PROTO_ICMPV6);
            out[40] = 2;
            out[41] = 0;
            write_u16(out, 42, 0);
            write_u32(out, 44, u32::from(mtu));
            out[48..48 + max_quote].copy_from_slice(&original[..max_quote]);
            let pseudo = pseudo_header_sum(ip.dst_ip, ip.src_ip, IP_PROTO_ICMPV6, icmp_len);
            let icmp_csum = rfc1071_fold(rfc1071_sum(&out[40..total_reply], pseudo));
            write_u16(out, 42, icmp_csum);
            total_reply
        }
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TUN_V4: [u8; 4] = [10, 215, 173, 1];
    const REMOTE_V4: [u8; 4] = [1, 1, 1, 1];
    const TUN_V6: [u8; 16] = [
        0xfd, 0x00, 0x00, 0x01, 0xfd, 0x00, 0x00, 0x01, 0xfd, 0x00, 0x00, 0x01, 0xfd, 0x00, 0x00,
        0x01,
    ];
    const REMOTE_V6: [u8; 16] = [
        0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11,
    ];

    #[test]
    fn ipv4_tcp_syn_round_trip_parses_mss_and_tuple() {
        // Reverse tuple so build_tcp_reply produces src = TUN_V4, dst = REMOTE_V4
        let reverse = FlowTuple {
            proto: TransportProto::Tcp,
            src_ip: IpAddrRaw::V4(REMOTE_V4),
            src_port: 443,
            dst_ip: IpAddrRaw::V4(TUN_V4),
            dst_port: 54321,
        };
        let mut buf = [0u8; 1500];
        let len = build_tcp_reply(
            &reverse,
            1000,
            0,
            TCP_FLAG_SYN,
            65535,
            Some(1400),
            &[],
            1500,
            &mut buf,
        );
        assert_eq!(len, 44);

        let parsed = parse_tun_packet(&buf[..len], 1500, &TUN_V4, &TUN_V6).expect("valid tcp syn");
        assert_eq!(parsed.ip.version, 4);
        match parsed.transport {
            ParsedTransport::Tcp(tcp) => {
                assert_eq!(tcp.src_port, 54321);
                assert_eq!(tcp.dst_port, 443);
                assert_eq!(tcp.seq, 1000);
                assert_eq!(tcp.mss, Some(1400));
                assert_eq!(tcp.payload_len, 0);
            }
            _ => panic!("expected TCP"),
        }
    }

    #[test]
    fn ipv6_extension_headers_are_traversed_cleanly() {
        let payload = b"hello-quic";
        let udp_len = 8 + payload.len();
        let ext_len = 8; // Hop-by-Hop (8 bytes)
        let ip_payload_len = ext_len + udp_len;
        let total_len = 40 + ip_payload_len;
        let mut buf = vec![0u8; total_len];

        write_ipv6_header(&mut buf, &TUN_V6, &REMOTE_V6, ip_payload_len, IPV6_EXT_HOP_BY_HOP);
        // Hop-by-Hop header: Next Header = UDP, Hdr Ext Len = 0 (8 bytes total)
        buf[40] = IP_PROTO_UDP;
        buf[41] = 0;
        let udp_at = 48;
        write_u16(&mut buf, udp_at, 40000);
        write_u16(&mut buf, udp_at + 2, 443);
        write_u16(&mut buf, udp_at + 4, udp_len as u16);
        write_u16(&mut buf, udp_at + 6, 0);
        buf[udp_at + 8..total_len].copy_from_slice(payload);
        let pseudo = pseudo_header_sum(
            IpAddrRaw::V6(TUN_V6),
            IpAddrRaw::V6(REMOTE_V6),
            IP_PROTO_UDP,
            udp_len,
        );
        let csum = rfc1071_fold(rfc1071_sum(&buf[udp_at..total_len], pseudo));
        write_u16(&mut buf, udp_at + 6, if csum == 0 { 0xffff } else { csum });

        let parsed = parse_tun_packet(&buf, 1500, &TUN_V4, &TUN_V6).expect("valid v6 ext udp");
        assert_eq!(parsed.ip.header_len, 48);
        match parsed.transport {
            ParsedTransport::Udp(udp) => {
                assert_eq!(udp.src_port, 40000);
                assert_eq!(udp.dst_port, 443);
                assert_eq!(&buf[udp.payload_offset..udp.payload_offset + udp.payload_len], payload);
            }
            _ => panic!("expected UDP"),
        }
    }

    #[test]
    fn oversized_udp_triggers_too_big_and_synthesizes_icmp_ptb() {
        let reverse = FlowTuple {
            proto: TransportProto::Udp,
            src_ip: IpAddrRaw::V6(REMOTE_V6),
            src_port: 443,
            dst_ip: IpAddrRaw::V6(TUN_V6),
            dst_port: 51234,
        };
        let payload = [0xAAu8; 1380];
        let mut pkt = [0u8; 1500];
        let len = build_udp_reply(&reverse, &payload, 1500, &mut pkt);
        assert_eq!(len, 40 + 8 + 1380);

        let err = parse_tun_packet(&pkt[..len], 1280, &TUN_V4, &TUN_V6).unwrap_err();
        assert_eq!(err, PacketError::TooBig { effective_mtu: 1280 });

        let mut icmp = [0u8; 1500];
        let icmp_len = build_icmp_too_big(&pkt[..len], 1280, &mut icmp);
        assert!(icmp_len >= 96 && icmp_len <= 1280);
        assert_eq!(icmp[6], IP_PROTO_ICMPV6);
        assert_eq!(icmp[40], 2); // Packet Too Big
        assert_eq!(icmp[41], 0);
        assert_eq!(read_u32(&icmp, 44), 1280);
    }

    #[test]
    fn wrong_tun_source_is_rejected() {
        let reverse = FlowTuple {
            proto: TransportProto::Udp,
            src_ip: IpAddrRaw::V4(REMOTE_V4),
            src_port: 53,
            dst_ip: IpAddrRaw::V4([10, 0, 0, 99]),
            dst_port: 12345,
        };
        let mut pkt = [0u8; 1500];
        let len = build_udp_reply(&reverse, b"dns", 1500, &mut pkt);
        let err = parse_tun_packet(&pkt[..len], 1500, &TUN_V4, &TUN_V6).unwrap_err();
        assert_eq!(err, PacketError::InvalidSource);
    }
}
