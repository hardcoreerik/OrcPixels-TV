package com.oregonradiocompany.orcpixelstv.model

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Live counters for the stats overlay and the status reply. All counters are cumulative. */
class RenderStats {
    val netFrames = AtomicLong()      // OP frames received on the WS / HTTP
    val netBytes = AtomicLong()       // compressed bytes received
    val netDropped = AtomicLong()     // received but superseded by a newer frame before decode
    val decoded = AtomicLong()        // frames decoded and handed to the renderer
    val decodeNanos = AtomicLong()    // total decode time
    val glDraws = AtomicLong()        // GL frames drawn (vsync paced)
    val glUploads = AtomicLong()      // texture uploads (new frames shown)
    val glDropped = AtomicLong()      // decoded but superseded before the next vsync

    @Volatile var lastW = 0
    @Volatile var lastH = 0

    private var prevAt = 0L
    private var prev = LongArray(8)

    /** Rates since the previous call. Call from one thread (the runtime ticker). */
    @Synchronized
    fun snapshot(nowMs: Long): StatsSnapshot {
        val cur = longArrayOf(
            netFrames.get(), netBytes.get(), netDropped.get(), decoded.get(),
            decodeNanos.get(), glDraws.get(), glUploads.get(), glDropped.get(),
        )
        val dt = if (prevAt == 0L) 0L else nowMs - prevAt
        val s = if (dt <= 0) {
            StatsSnapshot(w = lastW, h = lastH, netDroppedTotal = cur[2], glDroppedTotal = cur[7])
        } else {
            val sec = dt / 1000.0
            val dDecoded = cur[3] - prev[3]
            StatsSnapshot(
                inFps = ((cur[0] - prev[0]) / sec).toFloat(),
                decodeFps = (dDecoded / sec).toFloat(),
                drawFps = ((cur[5] - prev[5]) / sec).toFloat(),
                showFps = ((cur[6] - prev[6]) / sec).toFloat(),
                kbps = (((cur[1] - prev[1]) * 8) / sec / 1000.0).toFloat(),
                decodeMs = if (dDecoded > 0) ((cur[4] - prev[4]) / dDecoded / 1e6).toFloat() else 0f,
                netDroppedTotal = cur[2],
                glDroppedTotal = cur[7],
                w = lastW,
                h = lastH,
            )
        }
        prev = cur
        prevAt = nowMs
        return s
    }
}

data class StatsSnapshot(
    val inFps: Float = 0f,
    val decodeFps: Float = 0f,
    val drawFps: Float = 0f,
    val showFps: Float = 0f,
    val kbps: Float = 0f,
    val decodeMs: Float = 0f,
    val netDroppedTotal: Long = 0L,
    val glDroppedTotal: Long = 0L,
    val w: Int = 0,
    val h: Int = 0,
    // full screen video (video/VideoSink.kt)
    val videoActive: Boolean = false,
    val videoCodec: String = "",
    val videoW: Int = 0,
    val videoH: Int = 0,
    val videoFps: Float = 0f,
    val videoKbps: Float = 0f,
    val videoLatencyMs: Float = 0f,
    val videoDropped: Long = 0L,
    val videoDecoder: String = "",
    val videoError: String = "",
)

/**
 * Single-slot, latest-wins hand-off between the socket reader and the decoder: a newer item replaces an
 * older one that was not taken yet (counted in [dropped]), so a slow decoder never builds a backlog.
 */
class LatestSlot<T : Any> {
    private val ref = AtomicReference<T?>(null)
    private val permits = Semaphore(0)
    val dropped = AtomicLong()

    fun offer(v: T) {
        if (ref.getAndSet(v) != null) dropped.incrementAndGet() else permits.release()
    }

    fun take(timeoutMs: Long): T? {
        if (!permits.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return ref.getAndSet(null)
    }
}

/** Ring of reusable RGB buffers for decoded frames, so 30 fps at 640x360+ does not churn the GC. */
class FrameBufferRing(private val slots: Int = 3) {
    private val bufs = arrayOfNulls<ByteArray>(slots)
    private var idx = 0

    @Synchronized
    fun next(size: Int): ByteArray {
        idx = (idx + 1) % slots
        val b = bufs[idx]
        if (b != null && b.size == size) return b
        val n = ByteArray(size)
        bufs[idx] = n
        return n
    }
}
