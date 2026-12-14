package com.thapp.gamebooster.engines.vpn.relay

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal fun writeTunPacketFully(
    output: WritableByteChannel,
    packet: ByteBuffer,
): Int {
    var delivered = 0
    while (packet.hasRemaining()) {
        val written = try {
            output.write(packet)
        } catch (_: InterruptedIOException) {
            continue
        }
        if (written < 0) throw IOException("TUN IP datagram reached EOF.")
        if (written == 0) throw IOException("TUN IP datagram write made no progress.")
        delivered += written
    }
    return delivered
}

class TunReplyQueue(
    tunnel: ParcelFileDescriptor,
    private val mtu: Int,
    private val onWriterFailure: (IOException) -> Unit,
) : Closeable {
    init { require(mtu in 1280..1500) }

    private class Slot(capacity: Int) {
        val buffer: ByteBuffer = ByteBuffer.allocateDirect(capacity)
        var length = 0
        var onWritten: ((Boolean) -> Unit)? = null
        var lowPriority = false
    }

    private val duplicated = ParcelFileDescriptor.dup(tunnel.fileDescriptor)
    private val closed = AtomicBoolean(false)
    private val free = ArrayBlockingQueue<Slot>(POOL_SIZE)
    private val queued = ArrayBlockingQueue<Slot>(POOL_SIZE)
    private val writtenPackets = AtomicLong(0)
    private val droppedPackets = AtomicLong(0)
    private val lowPrioritySlots = AtomicInteger(0)

    private val writer: Thread = try {
        repeat(POOL_SIZE) { check(free.offer(Slot(mtu))) }
        Thread(::writeLoop, "gb-vpn-tun-replies").apply {
            isDaemon = true
            start()
        }
    } catch (error: Throwable) {
        closed.set(true)
        runCatching { duplicated.close() }
        throw error
    }

    fun offer(
        packet: ByteBuffer,
        length: Int,
        lowPriority: Boolean = false,
        onWritten: ((Boolean) -> Unit)? = null,
    ): Boolean {
        val start = packet.position()
        if (closed.get() || length !in 1..mtu ||
            packet.limit() - start < length) return false
        if (lowPriority && !reserveLowPrioritySlot()) return false
        val slot = free.poll() ?: run {
            if (lowPriority) lowPrioritySlots.decrementAndGet()
            droppedPackets.incrementAndGet()
            return false
        }
        slot.length = length
        slot.onWritten = onWritten
        slot.lowPriority = lowPriority
        slot.buffer.clear()
        val source = packet.duplicate()
        source.limit(start + length)
        slot.buffer.put(source)
        if (closed.get() || !queued.offer(slot)) {
            slot.onWritten = null
            recycle(slot, false)
            droppedPackets.incrementAndGet()
            return false
        }
        if (closed.get() && queued.remove(slot)) {
            slot.onWritten = null
            recycle(slot, false)
            droppedPackets.incrementAndGet()
            return false
        }
        return true
    }

    private fun reserveLowPrioritySlot(): Boolean {
        while (true) {
            val used = lowPrioritySlots.get()
            if (used >= MAX_LOW_PRIORITY_SLOTS) return false
            if (lowPrioritySlots.compareAndSet(used, used + 1)) return true
        }
    }

    fun isReplyQueueOperational(): Boolean = !closed.get() && writer.isAlive

    fun packetsWritten(): Long = writtenPackets.get()
    fun packetsDropped(): Long = droppedPackets.get()

    private fun writeLoop() {
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(duplicated).use { stream ->
                val output = stream.channel
                while (!closed.get()) {
                    val slot = try {
                        queued.poll(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        if (closed.get()) break
                        continue
                    } ?: continue
                    var delivered = false
                    try {
                        slot.buffer.position(0)
                        slot.buffer.limit(slot.length)
                        writeTunPacketFully(output, slot.buffer)
                        writtenPackets.incrementAndGet()
                        delivered = true
                    } finally {
                        recycle(slot, delivered)
                    }
                }
            }
        } catch (error: IOException) {
            if (!closed.get()) {
                runCatching { onWriterFailure(error) }
            }
        } finally {
            closed.set(true)
            while (true) {
                val slot = queued.poll() ?: break
                recycle(slot, false)
            }
            runCatching { duplicated.close() }
        }
    }

    private fun recycle(slot: Slot, delivered: Boolean) {
        val callback = slot.onWritten
        val lowPriority = slot.lowPriority
        slot.onWritten = null
        slot.lowPriority = false
        slot.length = 0
        slot.buffer.clear()
        check(free.offer(slot)) { "TUN reply buffer returned twice." }
        if (lowPriority) lowPrioritySlots.decrementAndGet()
        if (callback != null) runCatching { callback(delivered) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { duplicated.close() }
        writer.interrupt()
        if (Thread.currentThread() !== writer) {
            try {
                writer.join(JOIN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private companion object {
        const val POOL_SIZE = 512
        const val MAX_LOW_PRIORITY_SLOTS = 192
        const val POLL_INTERVAL_MS = 250L
        const val JOIN_MILLIS = 1_000L
    }
}
