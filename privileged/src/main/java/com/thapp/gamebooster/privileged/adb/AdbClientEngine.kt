package com.thapp.gamebooster.privileged.adb

import android.os.Build
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@Singleton
class AdbClientEngine @Inject constructor(private val identity: AdbRsaIdentity) {
    suspend fun connectLegacyLoopback(port: Int, timeoutMillis: Int = 5000): Session =
        withContext(Dispatchers.IO) {
            val socket = openLoopback(port, timeoutMillis)
            try {

                socket.soTimeout = timeoutMillis
                val max = legacyHandshake(socket)
                socket.soTimeout = 0
                Session(socket, max)
            } catch (error: Exception) {
                socket.close()
                throw error
            }
        }

    suspend fun connectPairedTls(
        port: Int,
        authenticatedContext: SSLContext,
        expectedServerCertificateSha256: ByteArray?,
        timeoutMillis: Int = 5000,
    ): Session = withContext(Dispatchers.IO) {
        require(Build.VERSION.SDK_INT >= 30) { "Secure wireless ADB requires Android 11+" }
        require(expectedServerCertificateSha256 == null || expectedServerCertificateSha256.size == 32) { "A verified server SHA256 pin is required" }
        val socket = openLoopback(port, timeoutMillis)
        try {
            socket.soTimeout = timeoutMillis
            sendInitialConnect(socket)
            val invitation = AdbWire.read(socket.getInputStream())
            if (invitation.command != AdbWire.STLS) throw IOException("Not a secure ADB endpoint")
            AdbWire.write(socket.getOutputStream(), AdbWire.Frame(AdbWire.STLS, 0x01000000, 0, byteArrayOf()))
            val tls = authenticatedContext.socketFactory
                .createSocket(socket, "localhost", port, true) as SSLSocket
            tls.enabledProtocols = arrayOf("TLSv1.3")
            tls.tcpNoDelay = true
            tls.keepAlive = true
            tls.soTimeout = timeoutMillis
            tls.useClientMode = true
            tls.startHandshake()
            if (tls.session.protocol != "TLSv1.3")
                throw IOException("ADB TLS 1.3 required")
            val peer = tls.session.peerCertificates.firstOrNull()
                ?: throw IOException("Missing ADB TLS server certificate")
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(peer.encoded)
            if (expectedServerCertificateSha256 != null &&
                !MessageDigest.isEqual(fingerprint, expectedServerCertificateSha256))
                throw IOException("ADB TLS certificate is not the verified paired server")
            val max = negotiate(tls, allowLegacyAuth = false, sendInitialCnxn = false)
            tls.soTimeout = 0
            Session(tls, max, fingerprint)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

    private fun openLoopback(port: Int, timeout: Int): Socket {
        require(port in 1..65535 && timeout in 250..15_000)
        return Socket().apply {
            tcpNoDelay = true
            keepAlive = true
            soTimeout = 30_000
            connect(InetSocketAddress("127.0.0.1", port), timeout)
        }
    }

    private fun legacyHandshake(socket: Socket): Int = negotiate(socket, allowLegacyAuth = true)

    private fun sendInitialConnect(socket: Socket) {
        AdbWire.write(socket.getOutputStream(), AdbWire.Frame(
            AdbWire.CNXN, AdbWire.VERSION, AdbWire.LOCAL_MAX,
            "host::gamebooster\u0000".toByteArray(StandardCharsets.UTF_8),
        ))
    }

    private fun negotiate(
        socket: Socket,
        allowLegacyAuth: Boolean,
        sendInitialCnxn: Boolean = true,
    ): Int {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        if (sendInitialCnxn) sendInitialConnect(socket)
        var signatureSent = false
        var publicKeySent = false
        repeat(6) {
            val f = AdbWire.read(input)
            when (f.command) {
                AdbWire.CNXN -> {
                    if (f.arg0 < 0x01000000 || f.arg1 !in 1..AdbWire.ABSOLUTE_MAX)
                        throw IOException("Bad ADB version or max-data")
                    return f.arg1
                }
                AdbWire.AUTH -> {
                    if (!allowLegacyAuth || f.arg0 != 1 || f.payload.size != 20)
                        throw IOException("ADB AUTH refused")
                    val type: Int
                    val content: ByteArray
                    if (!signatureSent) {
                        type = 2
                        content = identity.signAdbAuthToken(f.payload)
                        signatureSent = true
                    } else if (!publicKeySent) {

                        type = 3
                        content = identity.publicKeyText()
                        publicKeySent = true
                    } else {
                        throw IOException("ADB authorization rejected")
                    }
                    AdbWire.write(output, AdbWire.Frame(AdbWire.AUTH, type, 0, content))
                }
                AdbWire.STLS -> throw IOException(
                    "TLS ADB port cannot be downgraded to legacy RSA; use connectPairedTls"
                )
                else -> throw IOException("Unexpected ADB handshake command")
            }
        }
        throw IOException("ADB handshake did not finish")
    }

    class Session internal constructor(
        private val socket: Socket,
        internal val maxRemoteData: Int,
        val serverCertificateSha256: ByteArray? = null,
    ) : Closeable {
        private val closed = AtomicBoolean(false)
        private val writeLock = Any()
        private val nextLocalId = AtomicInteger(1)
        private val streams = ConcurrentHashMap<Int, Stream>()

        private val streamLimit = 32
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        init {
            scope.launch {
                try {
                    while (!closed.get()) process(AdbWire.read(socket.getInputStream()))
                } catch (_: Exception) {

                } finally {
                    close()
                }
            }
        }

        suspend fun openAdbStream(destination: String, timeoutMillis: Long = 10_000): Stream {
            require(destination.length in 1..2048 &&
                destination.all { it.code in 32..126 } &&
                !destination.contains('\u0000'))
            require(timeoutMillis in 100..60_000)
            check(!closed.get()) { "ADB connection closed" }
            check(streams.size < streamLimit) { "ADB stream limit exceeded" }
            val local = nextLocalId.getAndIncrement()
            if (local <= 0) {
                close()
                throw IOException("ADB stream IDs exhausted")
            }
            val stream = Stream(this, local)
            streams[local] = stream
            try {
                send(AdbWire.Frame(AdbWire.OPEN, local, 0,
                    (destination + "\u0000").toByteArray(StandardCharsets.UTF_8)))
                withTimeout(timeoutMillis) { stream.opened.await() }
                return stream
            } catch (error: Exception) {
                streams.remove(local)
                stream.terminate()
                throw error
            }
        }

        private fun send(f: AdbWire.Frame) {
            if (closed.get()) throw IOException("ADB transport closed")
            synchronized(writeLock) {
                if (closed.get()) throw IOException("ADB transport closed")
                try {
                    AdbWire.write(socket.getOutputStream(), f)
                } catch (error: IOException) {
                    close()
                    throw error
                }
            }
        }

        private fun process(f: AdbWire.Frame) {
            when (f.command) {
                AdbWire.OKAY -> {
                    val s = streams[f.arg1] ?: return
                    if (f.arg0 <= 0 || (s.remoteId != 0 && s.remoteId != f.arg0)) {
                        s.terminate()
                        streams.remove(f.arg1, s)
                        return
                    }
                    if (s.remoteId == 0) {
                        s.remoteId = f.arg0
                        s.opened.complete(Unit)
                    }
                    s.permits.trySend(Unit)
                }
                AdbWire.WRTE -> {
                    val s = streams[f.arg1] ?: return
                    if (s.remoteId == 0 || s.remoteId != f.arg0 ||
                        f.payload.size > AdbWire.LOCAL_MAX ||
                        !s.incoming.trySend(f.payload).isSuccess) {
                        s.terminate()
                        streams.remove(f.arg1, s)
                        runCatching { send(AdbWire.Frame(AdbWire.CLSE, f.arg1, f.arg0, byteArrayOf())) }
                    }
                }
                AdbWire.CLSE -> {

                    val s = streams.remove(f.arg1) ?: return
                    s.terminate()
                }

                AdbWire.OPEN, AdbWire.STLS, AdbWire.AUTH, AdbWire.CNXN ->
                    throw IOException("Unexpected unsolicited ADB control frame")
                else -> throw IOException("Unknown ADB command")
            }
        }

        internal fun sendStream(f: AdbWire.Frame) = send(f)

        internal fun closeStream(s: Stream) {
            if (streams.remove(s.localId, s) && !closed.get()) {
                runCatching { send(AdbWire.Frame(AdbWire.CLSE, s.localId, s.remoteId, byteArrayOf())) }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { socket.close() }
            streams.values.forEach(Stream::terminate)
            streams.clear()
            scope.cancel()
        }
    }

    class Stream internal constructor(
        private val owner: Session,
        internal val localId: Int,
    ) : Closeable {
        @Volatile internal var remoteId: Int = 0
        internal val opened = CompletableDeferred<Unit>()

        internal val incoming = Channel<ByteArray>(capacity = 4)
        internal val permits = Channel<Unit>(Channel.CONFLATED)
        private val serializedWrites = Mutex()
        private val ended = AtomicBoolean(false)

        suspend fun read(timeoutMillis: Long = 15_000): ByteArray? {
            require(timeoutMillis in 100..120_000)
            val data = withTimeout(timeoutMillis) { incoming.receiveCatching().getOrNull() }
                ?: return null
            if (!ended.get()) owner.sendStream(
                AdbWire.Frame(AdbWire.OKAY, localId, remoteId, byteArrayOf())
            )
            return data
        }

        suspend fun write(bytes: ByteArray, timeoutMillis: Long = 15_000) {
            require(timeoutMillis in 100..120_000)
            serializedWrites.withLock {
                if (ended.get()) throw IOException("ADB stream closed")
                var offset = 0
                while (offset < bytes.size) {
                    withTimeout(timeoutMillis) { permits.receive() }
                    if (ended.get()) throw IOException("ADB stream closed")
                    val n = minOf(bytes.size - offset, owner.maxRemoteData, AdbWire.LOCAL_MAX)
                    owner.sendStream(AdbWire.Frame(
                        AdbWire.WRTE, localId, remoteId, bytes.copyOfRange(offset, offset + n),
                    ))
                    offset += n
                }
            }
        }

        internal fun terminate() {
            if (!ended.compareAndSet(false, true)) return
            if (!opened.isCompleted) opened.completeExceptionally(IOException("ADB stream closed"))
            incoming.close()
            permits.close()
        }

        override fun close() {
            if (ended.get()) return
            owner.closeStream(this)
            terminate()
        }
    }
}
