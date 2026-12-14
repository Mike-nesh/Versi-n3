package com.thapp.gamebooster.engines.vpn.relay

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class HybridTunPacketReader(
    tunnel: ParcelFileDescriptor,
    private val mtu: Int,
    private val transportReady: () -> Boolean,
    private val acceptPacket: (ByteBuffer, Int) -> Boolean,
    private val onStoppedUnexpectedly: (IOException) -> Unit,
) : Closeable, NativeTunCallbacks {
    init { require(mtu in 1280..1500) }

    data class Snapshot(
        val running: Boolean,
        val offeredPackets: Long,
        val rejectedPackets: Long,
        val oversizedPackets: Long,
        val receivedBytes: Long,
    )

    private val descriptor = ParcelFileDescriptor.dup(tunnel.fileDescriptor)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val offeredPackets = AtomicLong()
    private val rejectedPackets = AtomicLong()
    private val oversizedPackets = AtomicLong()
    private val receivedBytes = AtomicLong()
    @Volatile private var worker: Thread? = null
    @Volatile private var nativeHandle: Long = 0L

    @Synchronized
    fun start(): Boolean {
        if (started.get() || closed.get() ||
            !runCatching { transportReady() }.getOrDefault(false)) return false
        started.set(true)
        running.set(true)

        // Rust duplicates descriptor.fd before starting; Kotlin keeps ownership of the PFD.
        if (NativeVpnCore.isAvailable) {
            val handle = runCatching { NativeVpnCore.startTun(descriptor.fd, mtu, this) }
                .getOrDefault(0L)
            if (handle != 0L) {
                nativeHandle = handle
                runCatching { descriptor.close() }
                return true
            }
        }

        return try {
            worker = Thread(::readLoop, "gb-vpn-hybrid-tun-reader").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: RuntimeException) {
            running.set(false)
            close()
            false
        }
    }

    private fun readLoop() {
        val raw = ByteArray(mtu + 1)
        val inputBuffer = ByteBuffer.wrap(raw)
        val pollFd = StructPollfd().apply {
            fd = descriptor.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        val pollArray = arrayOf(pollFd)
        var failure: IOException? = null
        try {
            while (!closed.get()) {
                if (!runCatching { transportReady() }.getOrDefault(false)) {
                    failure = IOException("VPN policy or transport readiness revoked.")
                    break
                }
                pollFd.revents = 0
                val readyCount = try {
                    Os.poll(pollArray, POLL_TIMEOUT_MS)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.EINTR) continue
                    throw IOException("TUN poll failed.", error)
                }
                if (closed.get()) break
                if (readyCount == 0) continue
                val revents = pollFd.revents.toInt()
                if ((revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0) {
                    failure = IOException("TUN file descriptor disconnected.")
                    break
                }
                if ((revents and OsConstants.POLLIN) == 0) continue

                val length = try {
                    Os.read(descriptor.fileDescriptor, raw, 0, raw.size)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.EAGAIN || error.errno == OsConstants.EINTR) {
                        continue
                    }
                    throw IOException("TUN read failed.", error)
                }
                if (length < 0) {
                    failure = IOException("TUN file descriptor reached EOF.")
                    break
                }
                if (length == 0) continue
                receivedBytes.addAndGet(length.toLong())
                if (length > mtu) {
                    oversizedPackets.incrementAndGet()
                    continue
                }
                inputBuffer.position(0)
                inputBuffer.limit(length)
                if (runCatching { acceptPacket(inputBuffer, length) }.getOrDefault(false)) {
                    offeredPackets.incrementAndGet()
                } else {
                    rejectedPackets.incrementAndGet()
                }
            }
        } catch (error: IOException) {
            if (!closed.get()) failure = error
        } catch (error: RuntimeException) {
            if (!closed.get()) {
                failure = IOException("TUN reader encountered an invalid state.", error)
            }
        } finally {
            running.set(false)
            runCatching { descriptor.close() }
            if (!closed.get()) {
                val cause = failure ?: IOException("TUN reader stopped unexpectedly.")
                runCatching { onStoppedUnexpectedly(cause) }
            }
        }
    }

    override fun onNativeTunReady(): Boolean =
        !closed.get() && runCatching { transportReady() }.getOrDefault(false)

    override fun onNativeTunPacket(buffer: ByteBuffer, length: Int): Boolean {
        if (closed.get() || length <= 0) return false
        receivedBytes.addAndGet(length.toLong())
        if (length > mtu) {
            oversizedPackets.incrementAndGet()
            return false
        }
        return try {
            buffer.position(0)
            buffer.limit(length)
            if (acceptPacket(buffer, length)) {
                offeredPackets.incrementAndGet()
                true
            } else {
                rejectedPackets.incrementAndGet()
                false
            }
        } catch (_: RuntimeException) {
            rejectedPackets.incrementAndGet()
            false
        }
    }

    override fun onNativeTunFailure(code: Int) {
        running.set(false)
        if (closed.get()) return
        val message = when (code) {
            -1 -> "VPN policy or transport readiness revoked."
            -2 -> "TUN file descriptor disconnected."
            0 -> "TUN file descriptor reached EOF."
            else -> "Native TUN reader failed (errno=$code)."
        }
        runCatching { onStoppedUnexpectedly(IOException(message)) }
    }

    fun readTunReaderStats(): Snapshot = Snapshot(
        running.get(),
        offeredPackets.get(),
        rejectedPackets.get(),
        oversizedPackets.get(),
        receivedBytes.get(),
    )

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        val handle = nativeHandle
        nativeHandle = 0L
        if (handle != 0L) {
            runCatching { NativeVpnCore.stopTun(handle) }
        }
        runCatching { descriptor.close() }
        worker?.interrupt()
        val t = worker
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(SHUTDOWN_JOIN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private companion object {
        const val POLL_TIMEOUT_MS = 250
        const val SHUTDOWN_JOIN_MILLIS = 1_000L
    }
}
