package com.thapp.gamebooster.engines.vpn;

import java.nio.ByteBuffer;

import com.thapp.gamebooster.engines.vpn.relay.NativeVpnCore;

public final class PacketRefuser {
    private PacketRefuser() {}

    private static final int TCP_PROTO = 6;
    private static final int UDP_PROTO = 17;
    private static final int ICMP_PROTO = 1;
    private static final int ICMPV6_PROTO = 58;
    private static final int MAX_REPLY_BYTES = 1500;

    public static byte[] refusal(byte[] p, int length) {
        if (p == null || length < 1 || length > p.length) return null;
        final ByteBuffer in = ByteBuffer.wrap(p, 0, length);
        final ByteBuffer out = ByteBuffer.allocate(MAX_REPLY_BYTES);
        final int size = refusal(in, length, out);
        if (size <= 0) return null;
        final byte[] result = new byte[size];
        System.arraycopy(out.array(), 0, result, 0, size);
        return result;
    }

    public static int refusal(ByteBuffer in, int length, ByteBuffer out) {
        if (in == null || out == null || in == out || out.isReadOnly() ||
            in.position() != 0 || length < 1 || length > in.limit()) return 0;
        out.clear();
        if (NativeVpnCore.isAvailable && in.isDirect() && out.isDirect()) {
            return NativeVpnCore.refusal(in, length, out);
        }
        final int version = (in.get(0) & 0xFF) >>> 4;
        if (version == 4) return refuseDirectV4(in, length, out);
        if (version == 6) return refuseDirectV6(in, length, out);
        return 0;
    }

    private static int refuseDirectV4(ByteBuffer in, int length, ByteBuffer out) {
        if (length < 20) return 0;
        final int ihl = (in.get(0) & 15) * 4;
        if (ihl < 20 || length < ihl) return 0;
        final int total = read16(in, 2);
        if (total < ihl || total > length || (read16(in, 6) & 0x3FFF) != 0) return 0;
        if (isInvalidV4Destination(in, 16)) return 0;
        final int proto = in.get(9) & 0xFF;

        if (proto == TCP_PROTO) {
            if (total < ihl + 20 || out.capacity() < 40 ||
                ((in.get(ihl + 13) & 0x04) != 0)) return 0;
            final int tcpHeader = (in.get(ihl + 12) >>> 4) & 15;
            final int tcpHeaderBytes = tcpHeader * 4;
            if (tcpHeader < 5 || total < ihl + tcpHeaderBytes) return 0;
            writeIpv4Header(out, in, 40, TCP_PROTO);
            writeTcpReset(out, 20, in, ihl, total - ihl - tcpHeaderBytes);
            final long pseudo = checksumSum(out, 12, 8, 0) + TCP_PROTO + 20;
            write16(out, 36, checksumFold(checksumSum(out, 20, 20, pseudo)));
            return 40;
        }
        if (proto == UDP_PROTO) {
            if (total < ihl + 8) return 0;
            final int dns = dnsNxdomainV4(in, ihl, total, out);
            if (dns > 0) return dns;
            final int quote = ihl + 8;
            final int replySize = 20 + 8 + quote;
            if (out.capacity() < replySize) return 0;
            writeIpv4Header(out, in, replySize, ICMP_PROTO);
            out.put(20, (byte) 3);
            out.put(21, (byte) 3);
            write16(out, 22, 0);
            write32(out, 24, 0);
            for (int i = 0; i < quote; i++) {
                out.put(28 + i, in.get(i));
            }
            write16(out, 22, checksumFold(checksumSum(out, 20, 8 + quote, 0)));
            return replySize;
        }
        return 0;
    }

    private static int refuseDirectV6(ByteBuffer in, int length, ByteBuffer out) {
        if (length < 40) return 0;
        final int payload = read16(in, 4);
        if (40 + payload > length || isInvalidV6Destination(in, 24)) return 0;
        final int proto = in.get(6) & 0xFF;

        if (proto == TCP_PROTO) {
            if (payload < 20 || out.capacity() < 60 || ((in.get(53) & 0x04) != 0)) return 0;
            final int headerWords = (in.get(52) >>> 4) & 15;
            final int headerBytes = headerWords * 4;
            if (headerWords < 5 || payload < headerBytes) return 0;
            writeIpv6Header(out, in, 20, TCP_PROTO);
            writeTcpReset(out, 40, in, 40, payload - headerBytes);
            final long pseudo = checksumSum(out, 8, 32, 0) + 20 + TCP_PROTO;
            write16(out, 56, checksumFold(checksumSum(out, 40, 20, pseudo)));
            return 60;
        }
        if (proto == UDP_PROTO) {
            if (payload < 8) return 0;
            final int dns = dnsNxdomainV6(in, payload, out);
            if (dns > 0) return dns;
            final int quote = Math.min(40 + payload, 1232);
            final int icmpLen = 8 + quote;
            if (out.capacity() < 40 + icmpLen) return 0;
            writeIpv6Header(out, in, icmpLen, ICMPV6_PROTO);
            out.put(40, (byte) 1);
            out.put(41, (byte) 4);
            write16(out, 42, 0);
            write32(out, 44, 0);
            for (int i = 0; i < quote; i++) {
                out.put(48 + i, in.get(i));
            }
            final long pseudo = checksumSum(out, 8, 32, 0) + icmpLen + ICMPV6_PROTO;
            write16(out, 42, checksumFold(checksumSum(out, 40, icmpLen, pseudo)));
            return 40 + icmpLen;
        }
        return 0;
    }

    private static boolean isInvalidV4Destination(ByteBuffer in, int at) {
        final int first = in.get(at) & 0xFF;
        final int second = in.get(at + 1) & 0xFF;
        return first == 0 || first == 127 || first >= 224 ||
            (first == 169 && second == 254);
    }

    private static boolean isInvalidV6Destination(ByteBuffer in, int at) {
        final int first = in.get(at) & 0xFF;
        final int second = in.get(at + 1) & 0xFF;
        if (first == 0xFF || (first == 0xFE && (second & 0xC0) == 0x80)) return true;
        int nonzero = 0;
        boolean prefixZero = true;
        for (int i = 0; i < 16; i++) {
            final int b = in.get(at + i) & 0xFF;
            nonzero |= b;
            if (i < 15 && b != 0) prefixZero = false;
        }
        return nonzero == 0 || (prefixZero && (in.get(at + 15) & 0xFF) == 1);
    }

    private static int dnsQuestionLength(ByteBuffer input, int dnsAt, int dnsBytes) {
        if (dnsBytes < 17 || dnsBytes > 1400) return -1;
        final int flags = read16(input, dnsAt + 2);
        if ((flags & 0xF800) != 0 || read16(input, dnsAt + 4) != 1) return -1;
        int cursor = dnsAt + 12;
        final int limit = dnsAt + dnsBytes;
        while (cursor < limit) {
            final int len = input.get(cursor++) & 0xFF;
            if ((len & 0xC0) != 0) return -1;
            if (len == 0) {
                if (cursor + 4 > limit) return -1;
                return cursor + 4 - dnsAt;
            }
            if (len > 63 || cursor + len > limit || cursor - dnsAt > 255) return -1;
            cursor += len;
        }
        return -1;
    }

    private static void writeDnsAnswer(
        ByteBuffer in, int dnsAt, int questionBytes, ByteBuffer out, int answerAt) {
        out.put(answerAt, in.get(dnsAt));
        out.put(answerAt + 1, in.get(dnsAt + 1));
        out.put(answerAt + 2, (byte) (0x80 | (in.get(dnsAt + 2) & 1)));
        out.put(answerAt + 3, (byte) 3);
        write16(out, answerAt + 4, 1);
        write16(out, answerAt + 6, 0);
        write16(out, answerAt + 8, 0);
        write16(out, answerAt + 10, 0);
        for (int j = 12; j < questionBytes; j++) {
            out.put(answerAt + j, in.get(dnsAt + j));
        }
    }

    private static int dnsNxdomainV4(ByteBuffer in, int ihl, int total, ByteBuffer out) {
        if (read16(in, ihl + 2) != 53 || total < ihl + 8 + 17) return 0;
        final int udpLen = read16(in, ihl + 4);
        if (udpLen < 8 + 17 || udpLen > total - ihl) return 0;
        final int dnsAt = ihl + 8;
        final int questionLen = dnsQuestionLength(in, dnsAt, udpLen - 8);
        if (questionLen < 0) return 0;
        final int replyUdpLen = 8 + questionLen;
        final int replyLen = 20 + replyUdpLen;
        if (replyLen > out.capacity()) return 0;

        writeIpv4Header(out, in, replyLen, UDP_PROTO);
        write16(out, 20, 53);
        write16(out, 22, read16(in, ihl));
        write16(out, 24, replyUdpLen);
        write16(out, 26, 0);
        writeDnsAnswer(in, dnsAt, questionLen, out, 28);
        final long pseudo = checksumSum(out, 12, 8, 0) + UDP_PROTO + replyUdpLen;
        final int checksum = checksumFold(checksumSum(out, 20, replyUdpLen, pseudo));
        write16(out, 26, checksum == 0 ? 0xFFFF : checksum);
        return replyLen;
    }

    private static int dnsNxdomainV6(ByteBuffer in, int payload, ByteBuffer out) {
        if (read16(in, 42) != 53 || payload < 8 + 17) return 0;
        final int udpLen = read16(in, 44);
        if (udpLen < 8 + 17 || udpLen > payload) return 0;
        final int questionLen = dnsQuestionLength(in, 48, udpLen - 8);
        if (questionLen < 0) return 0;
        final int replyUdpLen = 8 + questionLen;
        final int replyLen = 40 + replyUdpLen;
        if (replyLen > out.capacity()) return 0;

        writeIpv6Header(out, in, replyUdpLen, UDP_PROTO);
        write16(out, 40, 53);
        write16(out, 42, read16(in, 40));
        write16(out, 44, replyUdpLen);
        write16(out, 46, 0);
        writeDnsAnswer(in, 48, questionLen, out, 48);
        final long pseudo = checksumSum(out, 8, 32, 0) + replyUdpLen + UDP_PROTO;
        final int checksum = checksumFold(checksumSum(out, 40, replyUdpLen, pseudo));
        write16(out, 46, checksum == 0 ? 0xFFFF : checksum);
        return replyLen;
    }

    private static void writeIpv4Header(ByteBuffer out, ByteBuffer in, int len, int proto) {
        out.put(0, (byte) 0x45);
        out.put(1, (byte) 0);
        write16(out, 2, len);
        write16(out, 4, 0);
        write16(out, 6, 0x4000);
        out.put(8, (byte) 64);
        out.put(9, (byte) proto);
        write16(out, 10, 0);
        for (int i = 0; i < 4; i++) {
            out.put(12 + i, in.get(16 + i));
            out.put(16 + i, in.get(12 + i));
        }
        write16(out, 10, checksumFold(checksumSum(out, 0, 20, 0)));
    }

    private static void writeIpv6Header(ByteBuffer out, ByteBuffer in, int payload, int next) {
        out.put(0, (byte) 0x60);
        out.put(1, (byte) 0);
        out.put(2, (byte) 0);
        out.put(3, (byte) 0);
        write16(out, 4, payload);
        out.put(6, (byte) next);
        out.put(7, (byte) 64);
        for (int i = 0; i < 16; i++) {
            out.put(8 + i, in.get(24 + i));
            out.put(24 + i, in.get(8 + i));
        }
    }

    private static void writeTcpReset(
        ByteBuffer out, int at, ByteBuffer in, int inAt, int payloadBytes) {
        write16(out, at, read16(in, inAt + 2));
        write16(out, at + 2, read16(in, inAt));
        final long seq = ((long) (in.get(inAt + 4) & 0xFF) << 24) |
            ((long) (in.get(inAt + 5) & 0xFF) << 16) |
            ((long) (in.get(inAt + 6) & 0xFF) << 8) |
            (in.get(inAt + 7) & 0xFF);
        final long ack = ((long) (in.get(inAt + 8) & 0xFF) << 24) |
            ((long) (in.get(inAt + 9) & 0xFF) << 16) |
            ((long) (in.get(inAt + 10) & 0xFF) << 8) |
            (in.get(inAt + 11) & 0xFF);
        final int flags = in.get(inAt + 13) & 0xFF;
        if ((flags & 0x10) != 0) {
            write32(out, at + 4, ack);
            write32(out, at + 8, 0);
            out.put(at + 13, (byte) 0x04);
        } else {
            final int consumed = payloadBytes + ((flags & 0x02) != 0 ? 1 : 0) +
                ((flags & 0x01) != 0 ? 1 : 0);
            write32(out, at + 4, 0);
            write32(out, at + 8, (seq + consumed) & 0xFFFFFFFFL);
            out.put(at + 13, (byte) 0x14);
        }
        out.put(at + 12, (byte) 0x50);
        write16(out, at + 14, 0);
        write16(out, at + 16, 0);
        write16(out, at + 18, 0);
    }

    private static int read16(ByteBuffer b, int offset) {
        return ((b.get(offset) & 0xFF) << 8) | (b.get(offset + 1) & 0xFF);
    }

    private static void write16(ByteBuffer b, int o, int v) {
        b.put(o, (byte) (v >>> 8));
        b.put(o + 1, (byte) v);
    }

    private static void write32(ByteBuffer b, int o, long v) {
        b.put(o, (byte) (v >>> 24));
        b.put(o + 1, (byte) (v >>> 16));
        b.put(o + 2, (byte) (v >>> 8));
        b.put(o + 3, (byte) v);
    }

    private static long checksumSum(ByteBuffer b, int at, int count, long sum) {
        int i = at;
        final int end = at + count;
        while (i + 1 < end) {
            sum += ((b.get(i) & 0xFF) << 8) | (b.get(i + 1) & 0xFF);
            i += 2;
        }
        if (i < end) sum += (b.get(i) & 0xFF) << 8;
        return sum;
    }

    private static int checksumFold(long sum) {
        while ((sum >>> 16) != 0) sum = (sum & 0xFFFF) + (sum >>> 16);
        return (int) (~sum & 0xFFFF);
    }
}
