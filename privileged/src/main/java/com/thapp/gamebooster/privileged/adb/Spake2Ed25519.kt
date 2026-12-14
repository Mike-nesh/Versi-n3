package com.thapp.gamebooster.privileged.adb

import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom

internal class Spake2Ed25519(
    private val role: Role,
    myName: ByteArray,
    theirName: ByteArray,
    private val randomBytesProvider: (ByteArray) -> Unit = { buf -> secureRandom.nextBytes(buf) },
) : Closeable {
    enum class Role {
        ALICE,
        BOB,
    }

    private enum class State {
        INIT,
        MSG_GENERATED,
        KEY_GENERATED,
        CLOSED,
    }

    private val localName = myName.copyOf()
    private val remoteName = theirName.copyOf()
    private val privateKey = ByteArray(SCALAR_BYTES)
    private val passwordHash = ByteArray(SHA512_BYTES)
    private val passwordScalar = ByteArray(SCALAR_BYTES)
    private val myMessage = ByteArray(POINT_BYTES)
    private var state = State.INIT

    fun generateMessage(password: ByteArray): ByteArray {
        check(state == State.INIT) { "SPAKE2 message already generated or context closed" }
        val privateTmp = ByteArray(SHA512_BYTES)
        val reducedPriv = ByteArray(SCALAR_BYTES)
        val pwDigest = ByteArray(SHA512_BYTES)
        val pwReduced = ByteArray(SCALAR_BYTES)
        try {
            randomBytesProvider(privateTmp)
            scReduce(privateTmp, reducedPriv)
            leftShift3(reducedPriv)
            reducedPriv.copyInto(privateKey)

            val sha512 = MessageDigest.getInstance("SHA-512")
            sha512.update(password)
            val digest = sha512.digest()
            try {
                digest.copyInto(pwDigest)
                digest.copyInto(passwordHash)
            } finally {
                digest.fill(0)
            }
            scReduce(pwDigest, pwReduced)
            clearCofactorByOrderMultiples(pwReduced)
            pwReduced.copyInto(passwordScalar)

            val ephemeralPoint = scalarMult(BASE_POINT, privateKey)
            val maskBase = if (role == Role.ALICE) POINT_M else POINT_N
            val maskPoint = scalarMult(maskBase, passwordScalar)
            val blinded = pointAdd(ephemeralPoint, maskPoint)
            val encoded = encodePoint(blinded)
            try {
                encoded.copyInto(myMessage)
            } finally {
                encoded.fill(0)
            }
            ephemeralPoint.wipe()
            maskPoint.wipe()
            blinded.wipe()

            state = State.MSG_GENERATED
            return myMessage.copyOf()
        } finally {
            privateTmp.fill(0)
            reducedPriv.fill(0)
            pwDigest.fill(0)
            pwReduced.fill(0)
        }
    }

    fun processMessage(theirMessage: ByteArray): ByteArray? {
        if (state != State.MSG_GENERATED || theirMessage.size != POINT_BYTES) {
            return null
        }
        val peerBlinded = decodePoint(theirMessage) ?: return null
        val peerMaskBase = if (role == Role.ALICE) POINT_N else POINT_M
        val peerMask = scalarMult(peerMaskBase, passwordScalar)
        val unblinded = pointSub(peerBlinded, peerMask)
        val dhPoint = scalarMult(unblinded, privateKey)
        val dhEncoded = encodePoint(dhPoint)
        try {
            val sha512 = MessageDigest.getInstance("SHA-512")
            if (role == Role.ALICE) {
                updateWithLengthPrefix(sha512, localName)
                updateWithLengthPrefix(sha512, remoteName)
                updateWithLengthPrefix(sha512, myMessage)
                updateWithLengthPrefix(sha512, theirMessage)
            } else {
                updateWithLengthPrefix(sha512, remoteName)
                updateWithLengthPrefix(sha512, localName)
                updateWithLengthPrefix(sha512, theirMessage)
                updateWithLengthPrefix(sha512, myMessage)
            }
            updateWithLengthPrefix(sha512, dhEncoded)
            updateWithLengthPrefix(sha512, passwordHash)
            state = State.KEY_GENERATED
            return sha512.digest()
        } finally {
            peerBlinded.wipe()
            peerMask.wipe()
            unblinded.wipe()
            dhPoint.wipe()
            dhEncoded.fill(0)
        }
    }

    override fun close() {
        state = State.CLOSED
        privateKey.fill(0)
        passwordHash.fill(0)
        passwordScalar.fill(0)
        myMessage.fill(0)
        localName.fill(0)
        remoteName.fill(0)
    }

    private class ExtPoint(
        val x: LongArray,
        val y: LongArray,
        val z: LongArray,
        val t: LongArray,
    ) {
        fun wipe() {
            x.fill(0L)
            y.fill(0L)
            z.fill(0L)
            t.fill(0L)
        }
    }

    companion object {
        private const val POINT_BYTES = 32
        private const val SCALAR_BYTES = 32
        private const val SHA512_BYTES = 64
        private val secureRandom = SecureRandom()

        private val ORDER_LIMBS = longArrayOf(
            0x5cf5d3edL, 0x5812631aL, 0xa2f79cd6L, 0x14def9deL,
            0x00000000L, 0x00000000L, 0x00000000L, 0x10000000L,
            0x00000000L,
        )

        private val ORDER_BYTES = byteArrayOf(
            0xed.toByte(), 0xd3.toByte(), 0xf5.toByte(), 0x5c.toByte(),
            0x1a.toByte(), 0x63.toByte(), 0x12.toByte(), 0x58.toByte(),
            0xd6.toByte(), 0x9c.toByte(), 0xf7.toByte(), 0xa2.toByte(),
            0xde.toByte(), 0xf9.toByte(), 0xde.toByte(), 0x14.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x10.toByte(),
        )

        private val FE_D = longArrayOf(
            -10913610L, 13857413L, -15372611L, 6949391L, 114729L,
            -8787816L, -6275908L, -3247719L, -18696448L, -12055116L,
        )
        private val FE_2D = longArrayOf(
            -21827239L, -5839606L, -30745221L, 13898782L, 229458L,
            15978800L, -12551817L, -6495438L, 29715968L, 9444199L,
        )
        private val FE_SQRT_M1 = longArrayOf(
            -32595792L, -7943725L, 9377950L, 3500415L, 12389472L,
            -272473L, -25146209L, -2005654L, 326686L, 11406482L,
        )

        private val BASE_POINT_BYTES = byteArrayOf(
            0x58.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
            0x66.toByte(), 0x66.toByte(), 0x66.toByte(), 0x66.toByte(),
        )

        private val POINT_M_BYTES = byteArrayOf(
            0x5a.toByte(), 0xda.toByte(), 0x7e.toByte(), 0x4b.toByte(),
            0xf6.toByte(), 0xdd.toByte(), 0xd9.toByte(), 0xad.toByte(),
            0xb6.toByte(), 0x62.toByte(), 0x6d.toByte(), 0x32.toByte(),
            0x13.toByte(), 0x1c.toByte(), 0x6b.toByte(), 0x5c.toByte(),
            0x51.toByte(), 0xa1.toByte(), 0xe3.toByte(), 0x47.toByte(),
            0xa3.toByte(), 0x47.toByte(), 0x8f.toByte(), 0x53.toByte(),
            0xcf.toByte(), 0xcf.toByte(), 0x44.toByte(), 0x1b.toByte(),
            0x88.toByte(), 0xee.toByte(), 0xd1.toByte(), 0x2e.toByte(),
        )

        private val POINT_N_BYTES = byteArrayOf(
            0x10.toByte(), 0xe3.toByte(), 0xdf.toByte(), 0x0a.toByte(),
            0xe3.toByte(), 0x7d.toByte(), 0x8e.toByte(), 0x7a.toByte(),
            0x99.toByte(), 0xb5.toByte(), 0xfe.toByte(), 0x74.toByte(),
            0xb4.toByte(), 0x46.toByte(), 0x72.toByte(), 0x10.toByte(),
            0x3d.toByte(), 0xbd.toByte(), 0xdc.toByte(), 0xbd.toByte(),
            0x06.toByte(), 0xaf.toByte(), 0x68.toByte(), 0x0d.toByte(),
            0x71.toByte(), 0x32.toByte(), 0x9a.toByte(), 0x11.toByte(),
            0x69.toByte(), 0x3b.toByte(), 0xc7.toByte(), 0x78.toByte(),
        )

        private val BASE_POINT: ExtPoint = requireNotNull(decodePoint(BASE_POINT_BYTES))
        private val POINT_M: ExtPoint = requireNotNull(decodePoint(POINT_M_BYTES))
        private val POINT_N: ExtPoint = requireNotNull(decodePoint(POINT_N_BYTES))

        private fun updateWithLengthPrefix(digest: MessageDigest, data: ByteArray) {
            val lenLe = ByteArray(8)
            var len = data.size.toLong()
            for (i in 0 until 8) {
                lenLe[i] = (len and 0xffL).toByte()
                len = len ushr 8
            }
            digest.update(lenLe)
            digest.update(data)
        }

        internal fun scReduce(input64: ByteArray, out32: ByteArray) {
            require(input64.size == SHA512_BYTES && out32.size == SCALAR_BYTES)
            val r = LongArray(9)
            val diff = LongArray(9)
            try {
                for (bitIdx in 511 downTo 0) {
                    var carry = ((input64[bitIdx ushr 3].toInt() ushr (bitIdx and 7)) and 1).toLong()
                    for (i in 0 until 9) {
                        val next = ((r[i] shl 1) or carry) and 0xffff_ffffL
                        carry = (r[i] ushr 31) and 1L
                        r[i] = next
                    }
                    var borrow = 0L
                    for (i in 0 until 9) {
                        val sub = r[i] - ORDER_LIMBS[i] - borrow
                        diff[i] = sub and 0xffff_ffffL
                        borrow = sub ushr 63
                    }
                    val mask = (borrow - 1L) and 0xffff_ffffL
                    val invMask = mask.inv() and 0xffff_ffffL
                    for (i in 0 until 9) {
                        r[i] = (diff[i] and mask) or (r[i] and invMask)
                    }
                }
                for (i in 0 until 8) {
                    val word = r[i]
                    out32[4 * i] = (word and 0xffL).toByte()
                    out32[4 * i + 1] = ((word ushr 8) and 0xffL).toByte()
                    out32[4 * i + 2] = ((word ushr 16) and 0xffL).toByte()
                    out32[4 * i + 3] = ((word ushr 24) and 0xffL).toByte()
                }
            } finally {
                r.fill(0L)
                diff.fill(0L)
            }
        }

        internal fun leftShift3(scalar32: ByteArray) {
            require(scalar32.size == SCALAR_BYTES)
            var carry = 0
            for (i in 0 until SCALAR_BYTES) {
                val b = scalar32[i].toInt() and 0xff
                val nextCarry = b ushr 5
                scalar32[i] = (((b shl 3) or carry) and 0xff).toByte()
                carry = nextCarry
            }
        }

        internal fun clearCofactorByOrderMultiples(scalar32: ByteArray) {
            require(scalar32.size == SCALAR_BYTES)
            val order = ORDER_BYTES.copyOf()
            try {
                for (bit in 0 until 3) {
                    val cond = (scalar32[0].toInt() ushr bit) and 1
                    val mask = -cond
                    var carry = 0
                    for (i in 0 until SCALAR_BYTES) {
                        val sum = (scalar32[i].toInt() and 0xff) +
                            ((order[i].toInt() and 0xff) and mask) + carry
                        scalar32[i] = (sum and 0xff).toByte()
                        carry = sum ushr 8
                    }
                    if (bit < 2) {
                        var doubleCarry = 0
                        for (i in 0 until SCALAR_BYTES) {
                            val doubled = ((order[i].toInt() and 0xff) shl 1) or doubleCarry
                            order[i] = (doubled and 0xff).toByte()
                            doubleCarry = doubled ushr 8
                        }
                    }
                }
            } finally {
                order.fill(0)
            }
        }

        private fun feZero(): LongArray = LongArray(10)

        private fun feOne(): LongArray = LongArray(10).also { it[0] = 1L }

        private fun load3(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xffL) or
                ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xffL) shl 16)

        private fun load4(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xffL) or
                ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xffL) shl 24)

        private fun feFromBytes(bytes: ByteArray): LongArray {
            var h0 = load4(bytes, 0)
            var h1 = load3(bytes, 4) shl 6
            var h2 = load3(bytes, 7) shl 5
            var h3 = load3(bytes, 10) shl 3
            var h4 = load3(bytes, 13) shl 2
            var h5 = load4(bytes, 16)
            var h6 = load3(bytes, 20) shl 7
            var h7 = load3(bytes, 23) shl 5
            var h8 = load3(bytes, 26) shl 4
            var h9 = (load3(bytes, 29) and 0x7fffffL) shl 2

            val c9 = (h9 + (1L shl 24)) shr 25; h0 += c9 * 19L; h9 -= c9 shl 25
            val c1 = (h1 + (1L shl 24)) shr 25; h2 += c1; h1 -= c1 shl 25
            val c3 = (h3 + (1L shl 24)) shr 25; h4 += c3; h3 -= c3 shl 25
            val c5 = (h5 + (1L shl 24)) shr 25; h6 += c5; h5 -= c5 shl 25
            val c7 = (h7 + (1L shl 24)) shr 25; h8 += c7; h7 -= c7 shl 25
            val c0 = (h0 + (1L shl 25)) shr 26; h1 += c0; h0 -= c0 shl 26
            val c2 = (h2 + (1L shl 25)) shr 26; h3 += c2; h2 -= c2 shl 26
            val c4 = (h4 + (1L shl 25)) shr 26; h5 += c4; h4 -= c4 shl 26
            val c6 = (h6 + (1L shl 25)) shr 26; h7 += c6; h6 -= c6 shl 26
            val c8 = (h8 + (1L shl 25)) shr 26; h9 += c8; h8 -= c8 shl 26

            return longArrayOf(h0, h1, h2, h3, h4, h5, h6, h7, h8, h9)
        }

        private fun feCarry(h: LongArray): LongArray {
            var h0 = h[0]; var h1 = h[1]; var h2 = h[2]; var h3 = h[3]; var h4 = h[4]
            var h5 = h[5]; var h6 = h[6]; var h7 = h[7]; var h8 = h[8]; var h9 = h[9]

            var c0 = (h0 + (1L shl 25)) shr 26; h1 += c0; h0 -= c0 shl 26
            var c4 = (h4 + (1L shl 25)) shr 26; h5 += c4; h4 -= c4 shl 26
            val c1 = (h1 + (1L shl 24)) shr 25; h2 += c1; h1 -= c1 shl 25
            val c5 = (h5 + (1L shl 24)) shr 25; h6 += c5; h5 -= c5 shl 25
            val c2 = (h2 + (1L shl 25)) shr 26; h3 += c2; h2 -= c2 shl 26
            val c6 = (h6 + (1L shl 25)) shr 26; h7 += c6; h6 -= c6 shl 26
            val c3 = (h3 + (1L shl 24)) shr 25; h4 += c3; h3 -= c3 shl 25
            val c7 = (h7 + (1L shl 24)) shr 25; h8 += c7; h7 -= c7 shl 25
            c4 = (h4 + (1L shl 25)) shr 26; h5 += c4; h4 -= c4 shl 26
            val c8 = (h8 + (1L shl 25)) shr 26; h9 += c8; h8 -= c8 shl 26
            val c9 = (h9 + (1L shl 24)) shr 25; h0 += c9 * 19L; h9 -= c9 shl 25
            c0 = (h0 + (1L shl 25)) shr 26; h1 += c0; h0 -= c0 shl 26

            return longArrayOf(h0, h1, h2, h3, h4, h5, h6, h7, h8, h9)
        }

        private fun feAdd(a: LongArray, b: LongArray): LongArray =
            LongArray(10) { i -> a[i] + b[i] }

        private fun feSub(a: LongArray, b: LongArray): LongArray =
            LongArray(10) { i -> a[i] - b[i] }

        private fun feNeg(a: LongArray): LongArray =
            LongArray(10) { i -> -a[i] }

        private fun feMul(f: LongArray, g: LongArray): LongArray {
            val f0 = f[0]; val f1 = f[1]; val f2 = f[2]; val f3 = f[3]; val f4 = f[4]
            val f5 = f[5]; val f6 = f[6]; val f7 = f[7]; val f8 = f[8]; val f9 = f[9]
            val g0 = g[0]; val g1 = g[1]; val g2 = g[2]; val g3 = g[3]; val g4 = g[4]
            val g5 = g[5]; val g6 = g[6]; val g7 = g[7]; val g8 = g[8]; val g9 = g[9]

            val g1_19 = 19L * g1; val g2_19 = 19L * g2; val g3_19 = 19L * g3
            val g4_19 = 19L * g4; val g5_19 = 19L * g5; val g6_19 = 19L * g6
            val g7_19 = 19L * g7; val g8_19 = 19L * g8; val g9_19 = 19L * g9
            val f1_2 = 2L * f1; val f3_2 = 2L * f3; val f5_2 = 2L * f5
            val f7_2 = 2L * f7; val f9_2 = 2L * f9

            val h0 = f0 * g0 + f1_2 * g9_19 + f2 * g8_19 + f3_2 * g7_19 + f4 * g6_19 +
                f5_2 * g5_19 + f6 * g4_19 + f7_2 * g3_19 + f8 * g2_19 + f9_2 * g1_19
            val h1 = f0 * g1 + f1 * g0 + f2 * g9_19 + f3 * g8_19 + f4 * g7_19 +
                f5 * g6_19 + f6 * g5_19 + f7 * g4_19 + f8 * g3_19 + f9 * g2_19
            val h2 = f0 * g2 + f1_2 * g1 + f2 * g0 + f3_2 * g9_19 + f4 * g8_19 +
                f5_2 * g7_19 + f6 * g6_19 + f7_2 * g5_19 + f8 * g4_19 + f9_2 * g3_19
            val h3 = f0 * g3 + f1 * g2 + f2 * g1 + f3 * g0 + f4 * g9_19 +
                f5 * g8_19 + f6 * g7_19 + f7 * g6_19 + f8 * g5_19 + f9 * g4_19
            val h4 = f0 * g4 + f1_2 * g3 + f2 * g2 + f3_2 * g1 + f4 * g0 +
                f5_2 * g9_19 + f6 * g8_19 + f7_2 * g7_19 + f8 * g6_19 + f9_2 * g5_19
            val h5 = f0 * g5 + f1 * g4 + f2 * g3 + f3 * g2 + f4 * g1 +
                f5 * g0 + f6 * g9_19 + f7 * g8_19 + f8 * g7_19 + f9 * g6_19
            val h6 = f0 * g6 + f1_2 * g5 + f2 * g4 + f3_2 * g3 + f4 * g2 +
                f5_2 * g1 + f6 * g0 + f7_2 * g9_19 + f8 * g8_19 + f9_2 * g7_19
            val h7 = f0 * g7 + f1 * g6 + f2 * g5 + f3 * g4 + f4 * g3 +
                f5 * g2 + f6 * g1 + f7 * g0 + f8 * g9_19 + f9 * g8_19
            val h8 = f0 * g8 + f1_2 * g7 + f2 * g6 + f3_2 * g5 + f4 * g4 +
                f5_2 * g3 + f6 * g2 + f7_2 * g1 + f8 * g0 + f9_2 * g9_19
            val h9 = f0 * g9 + f1 * g8 + f2 * g7 + f3 * g6 + f4 * g5 +
                f5 * g4 + f6 * g3 + f7 * g2 + f8 * g1 + f9 * g0

            return feCarry(longArrayOf(h0, h1, h2, h3, h4, h5, h6, h7, h8, h9))
        }

        private fun feSq(f: LongArray): LongArray = feMul(f, f)

        private fun feSqN(f: LongArray, count: Int): LongArray {
            var cur = f
            repeat(count) { cur = feSq(cur) }
            return cur
        }

        private fun fePow250Minus1(z: LongArray): Pair<LongArray, LongArray> {
            val z2 = feSq(z)
            val z9 = feMul(feSqN(z2, 2), z)
            val z11 = feMul(z9, z2)
            val t0 = feMul(feSq(z11), z9)
            val t1 = feMul(feSqN(t0, 5), t0)
            val t2 = feMul(feSqN(t1, 10), t1)
            val t3 = feMul(feSqN(t2, 20), t2)
            val t4 = feMul(feSqN(t3, 10), t1)
            val t5 = feMul(feSqN(t4, 50), t4)
            val t6 = feMul(feSqN(t5, 100), t5)
            val t7 = feMul(feSqN(t6, 50), t4)
            return t7 to z11
        }

        private fun feInv(z: LongArray): LongArray {
            val (t7, z11) = fePow250Minus1(z)
            return feMul(feSqN(t7, 5), z11)
        }

        private fun fePow22523(z: LongArray): LongArray {
            val (t7, _) = fePow250Minus1(z)
            return feMul(feSqN(t7, 2), z)
        }

        private fun feToBytes(input: LongArray): ByteArray {
            val h = feCarry(input)
            var q = (19L * h[9] + (1L shl 24)) shr 25
            q = (h[0] + q) shr 26
            q = (h[1] + q) shr 25
            q = (h[2] + q) shr 26
            q = (h[3] + q) shr 25
            q = (h[4] + q) shr 26
            q = (h[5] + q) shr 25
            q = (h[6] + q) shr 26
            q = (h[7] + q) shr 25
            q = (h[8] + q) shr 26
            q = (h[9] + q) shr 25

            var h0 = h[0] + 19L * q
            val c0 = h0 shr 26; var h1 = h[1] + c0; h0 -= c0 shl 26
            val c1 = h1 shr 25; var h2 = h[2] + c1; h1 -= c1 shl 25
            val c2 = h2 shr 26; var h3 = h[3] + c2; h2 -= c2 shl 26
            val c3 = h3 shr 25; var h4 = h[4] + c3; h3 -= c3 shl 25
            val c4 = h4 shr 26; var h5 = h[5] + c4; h4 -= c4 shl 26
            val c5 = h5 shr 25; var h6 = h[6] + c5; h5 -= c5 shl 25
            val c6 = h6 shr 26; var h7 = h[7] + c6; h6 -= c6 shl 26
            val c7 = h7 shr 25; var h8 = h[8] + c7; h7 -= c7 shl 25
            val c8 = h8 shr 26; var h9 = h[9] + c8; h8 -= c8 shl 26
            val c9 = h9 shr 25; h9 -= c9 shl 25

            val s = ByteArray(POINT_BYTES)
            s[0] = (h0 and 0xffL).toByte()
            s[1] = ((h0 ushr 8) and 0xffL).toByte()
            s[2] = ((h0 ushr 16) and 0xffL).toByte()
            s[3] = (((h0 ushr 24) or (h1 shl 2)) and 0xffL).toByte()
            s[4] = ((h1 ushr 6) and 0xffL).toByte()
            s[5] = ((h1 ushr 14) and 0xffL).toByte()
            s[6] = (((h1 ushr 22) or (h2 shl 3)) and 0xffL).toByte()
            s[7] = ((h2 ushr 5) and 0xffL).toByte()
            s[8] = ((h2 ushr 13) and 0xffL).toByte()
            s[9] = (((h2 ushr 21) or (h3 shl 5)) and 0xffL).toByte()
            s[10] = ((h3 ushr 3) and 0xffL).toByte()
            s[11] = ((h3 ushr 11) and 0xffL).toByte()
            s[12] = (((h3 ushr 19) or (h4 shl 6)) and 0xffL).toByte()
            s[13] = ((h4 ushr 2) and 0xffL).toByte()
            s[14] = ((h4 ushr 10) and 0xffL).toByte()
            s[15] = ((h4 ushr 18) and 0xffL).toByte()
            s[16] = (h5 and 0xffL).toByte()
            s[17] = ((h5 ushr 8) and 0xffL).toByte()
            s[18] = ((h5 ushr 16) and 0xffL).toByte()
            s[19] = (((h5 ushr 24) or (h6 shl 1)) and 0xffL).toByte()
            s[20] = ((h6 ushr 7) and 0xffL).toByte()
            s[21] = ((h6 ushr 15) and 0xffL).toByte()
            s[22] = (((h6 ushr 23) or (h7 shl 3)) and 0xffL).toByte()
            s[23] = ((h7 ushr 5) and 0xffL).toByte()
            s[24] = ((h7 ushr 13) and 0xffL).toByte()
            s[25] = (((h7 ushr 21) or (h8 shl 4)) and 0xffL).toByte()
            s[26] = ((h8 ushr 4) and 0xffL).toByte()
            s[27] = ((h8 ushr 12) and 0xffL).toByte()
            s[28] = (((h8 ushr 20) or (h9 shl 6)) and 0xffL).toByte()
            s[29] = ((h9 ushr 2) and 0xffL).toByte()
            s[30] = ((h9 ushr 10) and 0xffL).toByte()
            s[31] = ((h9 ushr 18) and 0xffL).toByte()
            return s
        }

        private fun feIsNonZero(h: LongArray): Boolean {
            val bytes = feToBytes(h)
            var acc = 0
            for (b in bytes) acc = acc or (b.toInt() and 0xff)
            bytes.fill(0)
            return acc != 0
        }

        private fun feIsNegative(h: LongArray): Int {
            val bytes = feToBytes(h)
            val sign = bytes[0].toInt() and 1
            bytes.fill(0)
            return sign
        }

        private fun isCanonicalY(encoded: ByteArray): Boolean {
            if ((encoded[31].toInt() and 0x7f) != 0x7f) return true
            for (i in 30 downTo 1) {
                if ((encoded[i].toInt() and 0xff) != 0xff) return true
            }
            return (encoded[0].toInt() and 0xff) < 0xed
        }

        private fun decodePoint(encoded: ByteArray): ExtPoint? {
            if (encoded.size != POINT_BYTES || !isCanonicalY(encoded)) return null
            val y = feFromBytes(encoded)
            val z = feOne()
            val y2 = feSq(y)
            val u = feSub(y2, z)
            val v = feAdd(feMul(y2, FE_D), z)
            val v3 = feMul(feSq(v), v)
            val v7 = feMul(feSq(v3), v)
            var x = feMul(feMul(u, v3), fePow22523(feMul(u, v7)))
            val vxx = feMul(feSq(x), v)
            if (feIsNonZero(feSub(vxx, u))) {
                if (feIsNonZero(feAdd(vxx, u))) return null
                x = feMul(x, FE_SQRT_M1)
            }
            val sign = (encoded[31].toInt() ushr 7) and 1
            if (feIsNegative(x) != sign) {
                if (!feIsNonZero(x)) return null
                x = feNeg(x)
            }
            return ExtPoint(x, y, z, feMul(x, y))
        }

        private fun encodePoint(point: ExtPoint): ByteArray {
            val zInv = feInv(point.z)
            val rx = feMul(point.x, zInv)
            val ry = feMul(point.y, zInv)
            val encoded = feToBytes(ry)
            encoded[31] = ((encoded[31].toInt() and 0x7f) or (feIsNegative(rx) shl 7)).toByte()
            zInv.fill(0L)
            rx.fill(0L)
            ry.fill(0L)
            return encoded
        }

        private fun pointAdd(p: ExtPoint, q: ExtPoint): ExtPoint {
            val a = feMul(feSub(p.y, p.x), feSub(q.y, q.x))
            val b = feMul(feAdd(p.y, p.x), feAdd(q.y, q.x))
            val c = feMul(feMul(p.t, q.t), FE_2D)
            val z1z2 = feMul(p.z, q.z)
            val d = feAdd(z1z2, z1z2)
            val e = feSub(b, a)
            val f = feSub(d, c)
            val g = feAdd(d, c)
            val h = feAdd(b, a)
            return ExtPoint(feMul(e, f), feMul(g, h), feMul(f, g), feMul(e, h))
        }

        private fun pointSub(p: ExtPoint, q: ExtPoint): ExtPoint {
            val negQ = ExtPoint(feNeg(q.x), q.y, q.z, feNeg(q.t))
            return pointAdd(p, negQ)
        }

        private fun selectPoint(current: ExtPoint, candidate: ExtPoint, condBit: Int): ExtPoint {
            val mask = -condBit.toLong()
            val invMask = mask.inv()
            return ExtPoint(
                x = LongArray(10) { i -> (candidate.x[i] and mask) or (current.x[i] and invMask) },
                y = LongArray(10) { i -> (candidate.y[i] and mask) or (current.y[i] and invMask) },
                z = LongArray(10) { i -> (candidate.z[i] and mask) or (current.z[i] and invMask) },
                t = LongArray(10) { i -> (candidate.t[i] and mask) or (current.t[i] and invMask) },
            )
        }

        private fun scalarMult(point: ExtPoint, scalar32: ByteArray): ExtPoint {
            require(scalar32.size == SCALAR_BYTES)
            var acc = ExtPoint(feZero(), feOne(), feOne(), feZero())
            for (bitIdx in 255 downTo 0) {
                val doubled = pointAdd(acc, acc)
                acc.wipe()
                val added = pointAdd(doubled, point)
                val bit = (scalar32[bitIdx ushr 3].toInt() ushr (bitIdx and 7)) and 1
                acc = selectPoint(doubled, added, bit)
                doubled.wipe()
                added.wipe()
            }
            return acc
        }
    }
}
