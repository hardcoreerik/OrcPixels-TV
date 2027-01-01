package com.oregonradiocompany.orcpixelstv.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Process
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Full screen video player: packets from the PC (VideoProtocol) -> MediaCodec (H.264) or BitmapFactory
 * (MJPEG) -> the Surface of a full screen SurfaceView (MainActivity / the dream). No GL, no LED shader:
 * the hardware video plane scales 1280x720 / 1920x1080 to the panel.
 *
 * Low latency: decoded frames are released to the surface as soon as they come out (no pts pacing; the
 * PC already sends them at the display rate). A backlog (slow Wi-Fi / decoder) is dropped back to the
 * next keyframe instead of being played late.
 */
class VideoSink(
    private val onActive: (VideoProtocol.Session?) -> Unit,
) {
    private val queue = LinkedBlockingQueue<VideoProtocol.Packet>(MAX_QUEUE)
    private val codecLock = Any()

    @Volatile
    var session: VideoProtocol.Session? = null
        private set

    @Volatile
    private var surface: Surface? = null

    @Volatile
    private var running = false
    private var thread: Thread? = null

    // decoder state (decode thread + codecLock)
    private var codec: MediaCodec? = null
    private var codecFor: VideoProtocol.Session? = null
    private var codecSurface: Surface? = null
    private var wantKey = true
    private var lastMediaPtsUs = 0L
    private val rxByPts = HashMap<Long, Long>()
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    @Volatile
    var lastPacketAtMs = 0L
        private set

    @Volatile
    var decoderName: String = ""
        private set

    @Volatile
    var lastError: String = ""
        private set

    // counters (cumulative)
    val packetsIn = AtomicLong()
    val bytesIn = AtomicLong()
    val rendered = AtomicLong()
    val dropped = AtomicLong()
    private val latNanos = LongArray(64)
    private var latIdx = 0
    private var latN = 0

    data class Snapshot(
        val active: Boolean,
        val codec: String,
        val width: Int,
        val height: Int,
        val fps: Float,
        val kbps: Float,
        val latencyMs: Float,
        val dropped: Long,
        val decoder: String,
        val error: String,
    )

    private var prevAt = 0L
    private var prevRendered = 0L
    private var prevBytes = 0L

    /** Rates since the previous call (one caller: the runtime's 1 s ticker). */
    @Synchronized
    fun snapshot(nowMs: Long): Snapshot {
        val r = rendered.get()
        val b = bytesIn.get()
        val dt = if (prevAt == 0L) 0L else nowMs - prevAt
        val fps = if (dt > 0) ((r - prevRendered) * 1000f / dt) else 0f
        val kbps = if (dt > 0) ((b - prevBytes) * 8f / dt) else 0f
        prevAt = nowMs
        prevRendered = r
        prevBytes = b
        val s = session
        return Snapshot(s != null, s?.codec ?: "", s?.width ?: 0, s?.height ?: 0, fps, kbps, latencyMs(s),
            dropped.get(), decoderName, lastError)
    }

    /** Receive -> on screen: median of the last 64 frames + about one display refresh. */
    @Synchronized
    private fun latencyMs(s: VideoProtocol.Session?): Float {
        if (latN == 0) return 0f
        val v = latNanos.copyOf(latN)
        v.sort()
        val refresh = 1000f / 60f
        return v[latN / 2] / 1e6f + refresh
    }

    @Synchronized
    private fun noteLatency(nanos: Long) {
        latNanos[latIdx] = nanos
        latIdx = (latIdx + 1) % latNanos.size
        if (latN < latNanos.size) latN++
    }

    // ---------------------------------------------------------------- control (network / UI threads)
    fun start(s: VideoProtocol.Session) {
        val old = session
        session = s
        queue.clear()
        lastPacketAtMs = System.currentTimeMillis()
        ensureThread()
        if (old == null || old != s) onActive(s)
    }

    fun stop(sessionId: Int? = null) {
        val cur = session ?: return
        if (sessionId != null && sessionId >= 0 && sessionId != cur.id) return
        session = null
        queue.clear()
        onActive(null)
    }

    fun offer(p: VideoProtocol.Packet) {
        val s = session ?: return
        if (p.session != s.id) return
        packetsIn.incrementAndGet()
        bytesIn.addAndGet(p.length.toLong())
        lastPacketAtMs = System.currentTimeMillis()
        if (!queue.offer(p)) {
            // Decoder behind: drop the backlog; it restarts at the next keyframe.
            dropped.addAndGet(queue.size.toLong() + 1)
            queue.clear()
            if (p.key) queue.offer(p)
            synchronized(codecLock) { wantKey = !p.key }
        }
    }

    fun attachSurface(s: Surface) {
        surface = s
        ensureThread()
    }

    /** Called from surfaceDestroyed: the decoder lets go of the surface before this returns. */
    fun detachSurface(s: Surface) {
        if (surface !== s) return
        surface = null
        synchronized(codecLock) { releaseCodecLocked() }
    }

    fun shutdown() {
        running = false
        thread?.interrupt()
        synchronized(codecLock) { releaseCodecLocked() }
    }

    // ---------------------------------------------------------------- decode thread
    @Synchronized
    private fun ensureThread() {
        if (running && thread?.isAlive == true) return
        running = true
        thread = Thread({ loop() }, "orcpixels-video").apply {
            isDaemon = true
            start()
        }
    }

    private fun loop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        } catch (_: Exception) {
        }
        val info = MediaCodec.BufferInfo()
        while (running) {
            val s = session
            val surf = surface
            if (s == null) {
                synchronized(codecLock) { releaseCodecLocked() }
                queue.poll(100, TimeUnit.MILLISECONDS)
                continue
            }
            if (System.currentTimeMillis() - lastPacketAtMs > IDLE_MS) {
                stop(s.id)
                continue
            }
            val p = try {
                queue.poll(4, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                null
            }
            if (surf == null || !surf.isValid) {
                if (p != null) {
                    dropped.incrementAndGet()
                    synchronized(codecLock) { wantKey = true }
                }
                continue
            }
            try {
                if (s.isMediaCodec) {
                    synchronized(codecLock) {
                        drainLocked(info)
                        if (p != null) feedCodecLocked(s, surf, p, info)
                        drainLocked(info)
                    }
                } else if (p != null) {
                    synchronized(codecLock) {
                        if (codec != null) releaseCodecLocked()
                    }
                    drawJpeg(surf, p)
                }
            } catch (e: Exception) {
                lastError = (e.javaClass.simpleName + ": " + (e.message ?: "")).take(160)
                synchronized(codecLock) {
                    releaseCodecLocked()
                    wantKey = true
                }
            }
        }
        synchronized(codecLock) { releaseCodecLocked() }
    }

    private fun feedCodecLocked(s: VideoProtocol.Session, surf: Surface, p: VideoProtocol.Packet, info: MediaCodec.BufferInfo) {
        if (p.session != s.id) return
        if (codec != null && (codecFor != s || codecSurface !== surf)) releaseCodecLocked()
        if (wantKey && !p.key) {
            dropped.incrementAndGet()
            return
        }
        if (codec == null) {
            if (!p.key) {
                dropped.incrementAndGet()
                return
            }
            createCodecLocked(s, surf, p)
        }
        val c = codec ?: return
        var idx = c.dequeueInputBuffer(0)
        if (idx < 0) {
            drainLocked(info)
            idx = c.dequeueInputBuffer(20_000)
        }
        if (idx < 0) {
            dropped.incrementAndGet()
            wantKey = true                    // a skipped P-frame would smear until the next keyframe
            return
        }
        val buf: ByteBuffer = c.getInputBuffer(idx) ?: return
        buf.clear()
        val rawPtsUs = if (p.rxNanos > 0L) p.rxNanos / 1000L else (System.nanoTime() / 1000L)
        val mediaPtsUs = if (rawPtsUs > lastMediaPtsUs) rawPtsUs else lastMediaPtsUs + 1L
        lastMediaPtsUs = mediaPtsUs
        if (p.length > buf.capacity()) {
            c.queueInputBuffer(idx, 0, 0, mediaPtsUs, 0)
            dropped.incrementAndGet()
            wantKey = true
            return
        }
        buf.put(p.data, p.offset, p.length)
        if (rxByPts.size > 256) rxByPts.clear()
        rxByPts[mediaPtsUs] = p.rxNanos
        c.queueInputBuffer(idx, 0, p.length, mediaPtsUs, if (p.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        wantKey = false
    }

    private fun drainLocked(info: MediaCodec.BufferInfo) {
        val c = codec ?: return
        while (true) {
            val idx = c.dequeueOutputBuffer(info, 0)
            if (idx >= 0) {
                c.releaseOutputBuffer(idx, true)
                rendered.incrementAndGet()
                rxByPts.remove(info.presentationTimeUs)?.let { if (it > 0) noteLatency(System.nanoTime() - it) }
            } else if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return
            }
            // INFO_OUTPUT_FORMAT_CHANGED / buffers changed: keep draining
        }
    }

    private fun createCodecLocked(s: VideoProtocol.Session, surf: Surface, key: VideoProtocol.Packet) {
        val mime = s.mime
        val name = VideoCaps.decoderFor(s.codec)?.name
        val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(mime)
        val fmt = MediaFormat.createVideoFormat(mime, s.width, s.height)
        if (s.isHevc) {
            VideoProtocol.hevcCodecConfig(key.data, key.offset, key.length)?.let { csd ->
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            }
        } else {
            VideoProtocol.codecConfig(key.data, key.offset, key.length)?.let { (sps, pps) ->
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            }
        }
        // Lightweight RAM cap: avoid allocating 8.3 MB x N input buffers at 4K on low-RAM Android TV.
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minOf(2 * 1024 * 1024, maxOf(256 * 1024, s.width * s.height / 4)))
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0)                       // realtime
        fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, s.fps.toInt().coerceAtLeast(30))
        if (Build.VERSION.SDK_INT >= 30) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        c.configure(fmt, surf, null, 0)
        c.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        c.start()
        codec = c
        codecFor = s
        codecSurface = surf
        decoderName = c.name
        rxByPts.clear()
        lastMediaPtsUs = 0L
        wantKey = false
    }

    private fun releaseCodecLocked() {
        val c = codec ?: return
        codec = null
        codecFor = null
        codecSurface = null
        try {
            c.stop()
        } catch (_: Exception) {
        }
        try {
            c.release()
        } catch (_: Exception) {
        }
        lastMediaPtsUs = 0L
        wantKey = true
    }

    private fun drawJpeg(surf: Surface, p: VideoProtocol.Packet) {
        val opts = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            bitmap?.let { if (!it.isRecycled) inBitmap = it }
        }
        val bmp = try {
            BitmapFactory.decodeByteArray(p.data, p.offset, p.length, opts)
        } catch (_: IllegalArgumentException) {
            bitmap = null
            BitmapFactory.decodeByteArray(p.data, p.offset, p.length)
        } ?: run {
            dropped.incrementAndGet()
            return
        }
        bitmap = bmp
        val canvas = surf.lockHardwareCanvas()
        try {
            val cw = canvas.width
            val ch = canvas.height
            val scale = minOf(cw.toFloat() / bmp.width, ch.toFloat() / bmp.height)
            val dw = (bmp.width * scale).toInt()
            val dh = (bmp.height * scale).toInt()
            val l = (cw - dw) / 2
            val t = (ch - dh) / 2
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bmp, null, Rect(l, t, l + dw, t + dh), paint)
        } finally {
            surf.unlockCanvasAndPost(canvas)
        }
        decoderName = "bitmap"
        rendered.incrementAndGet()
        if (p.rxNanos > 0) noteLatency(System.nanoTime() - p.rxNanos)
    }

    companion object {
        const val MIME = "video/avc"
        const val MIME_HEVC = "video/hevc"
        const val MAX_QUEUE = 24               // ~400 ms at 60 fps; rides out brief GC/Wi-Fi bursts without keyframe flushes
        const val IDLE_MS = 10_000L            // no packets this long: back to the LED matrix
    }
}
