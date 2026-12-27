package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.model.DotGeometry
import com.oregonradiocompany.orcpixelstv.model.DotShape
import com.oregonradiocompany.orcpixelstv.model.FrameBufferRing
import com.oregonradiocompany.orcpixelstv.model.LatestSlot
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.RenderStats
import com.oregonradiocompany.orcpixelstv.model.RenderStyle
import com.oregonradiocompany.orcpixelstv.model.TvUiState
import com.oregonradiocompany.orcpixelstv.net.FrameProtocol
import com.oregonradiocompany.orcpixelstv.net.TvCaps
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.Deflater
import java.util.zip.Inflater

class DensityDotsTests {

    private fun opFrame(w: Int, h: Int, rgb: ByteArray, zlib: Boolean): ByteArray {
        val body = if (zlib) {
            val def = Deflater(6)
            def.setInput(rgb)
            def.finish()
            val buf = ByteArray(rgb.size + 1024)
            var n = 0
            while (!def.finished()) n += def.deflate(buf, n, buf.size - n)
            def.end()
            buf.copyOf(n)
        } else rgb
        val pkt = ByteArray(FrameProtocol.HEADER_LEN + body.size)
        pkt[0] = 'O'.code.toByte()
        pkt[1] = 'P'.code.toByte()
        pkt[2] = (if (zlib) FrameProtocol.TYPE_ZLIB_RGB24 else FrameProtocol.TYPE_RAW_RGB24).toByte()
        pkt[3] = (w and 0xFF).toByte()
        pkt[4] = (w ushr 8).toByte()
        pkt[5] = (h and 0xFF).toByte()
        pkt[6] = (h ushr 8).toByte()
        System.arraycopy(body, 0, pkt, FrameProtocol.HEADER_LEN, body.size)
        return pkt
    }

    private fun noise(n: Int, seed: Int): ByteArray {
        var x = seed
        return ByteArray(n) { x = x * 1103515245 + 12345; (x ushr 16).toByte() }
    }

    @Test
    fun decodesFineDensitiesUpTo1280x720() {
        for ((w, h) in listOf(640 to 360, 960 to 540, 1280 to 720)) {
            val rgb = ByteArray(w * h * 3) { ((it * 7) % 256).toByte() }
            val z = FrameProtocol.decodeOpFrame(opFrame(w, h, rgb, true))
            assertEquals(w, z.width)
            assertEquals(h, z.height)
            assertArrayEquals(rgb, z.rgb)
        }
        // Worst case: an incompressible raw 1280x720 frame still fits one WS message.
        val raw = opFrame(1280, 720, noise(1280 * 720 * 3, 3), false)
        assertTrue(raw.size <= FrameProtocol.MAX_WS_PAYLOAD)
        assertEquals(1280 * 720 * 3, FrameProtocol.decodeOpFrame(raw).rgb.size)
    }

    @Test
    fun rejectsFramesOverTheCaps() {
        val tooWide = runCatching { FrameProtocol.checkDims(1281, 100) }
        assertTrue(tooWide.isFailure)
        val tooMany = runCatching { FrameProtocol.checkDims(1280, 1280) }
        assertTrue(tooMany.isFailure)
        assertTrue(runCatching { FrameProtocol.checkDims(720, 1280) }.isSuccess) // portrait, same pixel count
        assertTrue(runCatching { FrameProtocol.checkDims(64, 64) }.isSuccess)
        assertTrue(runCatching { FrameProtocol.checkDims(3, 64) }.isFailure)
    }

    @Test
    fun reusedInflaterAndBufferRingDecodeManyFrames() {
        val inflater = Inflater()
        val ring = FrameBufferRing(3)
        val seen = HashSet<Int>()
        for (i in 0 until 7) {
            val rgb = ByteArray(640 * 360 * 3) { ((it + i) % 251).toByte() }
            val pkt = opFrame(640, 360, rgb, true)
            val d = FrameProtocol.decodeOpFrame(pkt, pkt.size, inflater) { ring.next(it) }
            assertArrayEquals(rgb, d.rgb)
            seen.add(System.identityHashCode(d.rgb))
        }
        inflater.end()
        assertEquals(3, seen.size) // only 3 buffers ever allocated
    }

    @Test
    fun latestSlotDropsStaleFrames() {
        val slot = LatestSlot<String>()
        assertNull(slot.take(1))
        slot.offer("a")
        slot.offer("b")
        slot.offer("c")
        assertEquals("c", slot.take(1))
        assertNull(slot.take(1))
        assertEquals(2L, slot.dropped.get())
        slot.offer("d")
        assertEquals("d", slot.take(1))
    }

    @Test
    fun renderStyleParsingAndClamping() {
        val rs = RenderStyle.fromJson(JSONObject("""{"type":"render_style","dot":"round","gap":0.25,"logical_w":640,"logical_h":360}"""))!!
        assertEquals(DotShape.ROUND, rs.dot)
        assertEquals(0.25f, rs.gap, 1e-6f)
        assertEquals(640, rs.logicalW)
        assertEquals(360, rs.logicalH)
        assertEquals(LedStyle.DOT_ROUND, rs.ledStyle)

        val clamped = RenderStyle.fromJson(JSONObject("""{"dot":"SQUARE","gap":9}"""))!!
        assertEquals(DotShape.SQUARE, clamped.dot)
        assertEquals(0.5f, clamped.gap, 1e-6f)
        assertEquals(0f, RenderStyle.fromJson(JSONObject("""{"gap":-1}"""))!!.gap, 1e-6f)

        assertNull(RenderStyle.fromJson(JSONObject("""{"dot":"hexagon","gap":0.1}""")))
        assertNull(RenderStyle.fromJson(JSONObject("""{"type":"render_style"}""")))

        val keep = RenderStyle(DotShape.ROUND, 0.3f, 320, 180)
        val gapOnly = RenderStyle.fromJson(JSONObject("""{"gap":0.1}"""), keep)!!
        assertEquals(DotShape.ROUND, gapOnly.dot)
        assertEquals(320, gapOnly.logicalW)
    }

    @Test
    fun capsAdvertiseNewLimitsAndDots() {
        val caps = TvCaps.caps("0.4.0", 4096)
        assertEquals("0.4.0", caps.getString("app_version"))
        assertEquals(1280, caps.getInt("max_frame_w"))
        assertEquals(720, caps.getInt("max_frame_h"))
        assertEquals(1280 * 720, caps.getInt("max_pixels"))
        assertEquals(listOf("square", "round"), (0 until 2).map { caps.getJSONArray("dot_shapes").getString(it) })
        assertTrue(caps.getBoolean("gap"))
        // A GPU with a small texture limit lowers the advertised size.
        assertEquals(512, TvCaps.caps("0.4.0", 512).getInt("max_frame_w"))

        val st = TvUiState(ledStyle = LedStyle.DOT_ROUND, dotGap = 0.25f, logicalW = 640, logicalH = 360)
        val status = TvCaps.status("0.4.0", 0, st)
        assertEquals("status", status.getString("type"))
        assertEquals("round", status.getJSONObject("render_style").getString("dot"))
        assertEquals(1280, status.getJSONObject("caps").getInt("max_frame_w"))
    }

    @Test
    fun ledStylesIncludeDots() {
        assertEquals(LedStyle.DOT_SQUARE, LedStyle.fromId("dot_square"))
        assertEquals(LedStyle.DOT_ROUND, LedStyle.fromId("dot_round"))
        assertEquals(6, LedStyle.entries.map { it.shaderMode }.distinct().size)
        assertTrue(LedStyle.DOT_ROUND.isDots)
        assertFalse(LedStyle.ROUND_LED.isDots)
    }

    @Test
    fun cellsSnapToWholePixelsAndCoverEveryPixel() {
        for ((grid, active) in listOf(160 to 1920, 192 to 1920, 640 to 1920, 1280 to 1920, 480 to 1920, 640 to 3840, 100 to 1000)) {
            val cellPx = active.toDouble() / grid
            var prev = -1
            for (p in 0 until active) {
                val c = DotGeometry.cellOf(p, cellPx, grid)
                assertTrue(c == prev || c == prev + 1) // monotonic, no skipped cells
                assertTrue(p >= DotGeometry.cellStart(c, cellPx) && p < DotGeometry.cellStart(c + 1, cellPx))
                prev = c
            }
            assertEquals(grid - 1, prev)
        }
    }

    @Test
    fun dotsAreCrispUniformAndGapped() {
        val w = 32
        val h = 18
        val rgb = ByteArray(w * h * 3) { i -> if (i % 3 == 1) 200.toByte() else 30 }
        rgb[0] = 0; rgb[1] = 0; rgb[2] = 0 // one unlit LED
        val palette = setOf(
            (0xFF shl 24) or (30 shl 16) or (200 shl 8) or 30,
            DotGeometry.unlitColor(RenderStyle.UNLIT_DEFAULT),
            DotGeometry.gapColor(),
        )
        for ((aw, ah) in listOf(320 to 180, 333 to 187, 640 to 360)) {
            for (round in listOf(false, true)) {
                for (gap in listOf(0f, 0.2f, 0.5f)) {
                    val img = DotGeometry.rasterize(rgb, w, h, aw, ah, gap, round, RenderStyle.UNLIT_DEFAULT)
                    // Crisp: every output pixel is exactly a source colour, the unlit colour or the gap colour.
                    assertTrue(img.all { it in palette })
                    // Uniform: every dot has the same lit pixel count.
                    val counts = HashMap<Int, Int>()
                    val cx = aw.toDouble() / w
                    val cy = ah.toDouble() / h
                    for (y in 0 until ah) for (x in 0 until aw) {
                        if (img[y * aw + x] != DotGeometry.gapColor()) {
                            val k = DotGeometry.cellOf(y, cy, h) * w + DotGeometry.cellOf(x, cx, w)
                            counts[k] = (counts[k] ?: 0) + 1
                        }
                    }
                    assertEquals(w * h, counts.size) // every LED is visible
                    if (gap > 0f || round) assertEquals(1, counts.values.toSet().size)
                    val hasGap = img.any { it == DotGeometry.gapColor() }
                    assertEquals(gap > 0f || round, hasGap)
                }
            }
        }
    }

    @Test
    fun roundDotsAreRoundAndSymmetric() {
        // 10 px cells, gap 0.2 -> 8 px dots: corners dark, centre lit, symmetric.
        val g = 0.2f
        val lit = Array(10) { y -> BooleanArray(10) { x -> DotGeometry.insideDot(x, y, 4, 4, 40, 40, g, true) } }
        assertTrue(lit[5][5])
        assertFalse(lit[1][1])
        assertTrue(lit[1][5] && lit[5][1])
        for (y in 0 until 10) for (x in 0 until 10) {
            assertEquals(lit[y][x], lit[y][9 - x])
            assertEquals(lit[y][x], lit[9 - y][x])
        }
        // Same cell as a square dot: corners lit.
        assertTrue(DotGeometry.insideDot(1, 1, 4, 4, 40, 40, g, false))
    }

    @Test
    fun fineDensityOn1080pStillHasAGap() {
        // 640x360 on 1920x1080 = 3 px per LED: gap 0.25 -> 2 px dot + 1 px gap.
        val base = DotGeometry.basePx(3.0, 3.0)
        assertEquals(3, base)
        assertEquals(2, DotGeometry.dotPx(base, 0.25f))
        // 1280x720 on 1080p = 1.5 px per LED: no room for a gap; dots fill their cells.
        assertEquals(1, DotGeometry.dotPx(DotGeometry.basePx(1.5, 1.5), 0.25f))
        val r = DotGeometry.activeRect(1920, 1080, 640, 360)
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), r)
        val r2 = DotGeometry.activeRect(1920, 1080, 64, 64)
        assertArrayEquals(intArrayOf(420, 0, 1080, 1080), r2)
    }

    @Test
    fun statsSnapshotComputesRates() {
        val s = RenderStats()
        s.snapshot(1_000L)
        repeat(30) { s.netFrames.incrementAndGet(); s.decoded.incrementAndGet(); s.decodeNanos.addAndGet(2_000_000) }
        repeat(60) { s.glDraws.incrementAndGet() }
        s.netBytes.addAndGet(125_000)
        val snap = s.snapshot(2_000L)
        assertEquals(30f, snap.inFps, 0.01f)
        assertEquals(60f, snap.drawFps, 0.01f)
        assertEquals(2f, snap.decodeMs, 0.01f)
        assertEquals(1000f, snap.kbps, 0.01f)
    }

    @Test
    fun decoderOutputNotSharedWhenAllocFresh() {
        val rgb = ByteArray(8 * 4 * 3) { it.toByte() }
        val pkt = opFrame(8, 4, rgb, true)
        val a = FrameProtocol.decodeOpFrame(pkt)
        val b = FrameProtocol.decodeOpFrame(pkt)
        assertFalse(a.rgb === b.rgb)
        assertSame(a.rgb, a.rgb)
    }
}
