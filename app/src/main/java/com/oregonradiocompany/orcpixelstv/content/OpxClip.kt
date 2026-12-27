package com.oregonradiocompany.orcpixelstv.content

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * One decoded loop (OPXA v1, written by the PC build script from the OrcPixels Python renderers).
 *
 * Layout (little endian): "OPXA", u8 version=1, u16 w, u16 h, u16 n, u16 durationMs[n], u16 paletteCount,
 * paletteCount * RGB, then zlib data: palette indices (1 byte per pixel, all frames) or, when paletteCount == 0,
 * raw RGB for all frames.
 *
 * Frames are looked up by elapsed time modulo the loop length, so a loop that is seamless in its file stays
 * seamless however long a screen is shown.
 */
class OpxClip(
    val width: Int,
    val height: Int,
    val durationsMs: IntArray,
    private val palette: ByteArray?,
    private val pixels: ByteArray,
) {
    val frameCount: Int get() = durationsMs.size
    val loopMs: Long = durationsMs.fold(0L) { a, d -> a + d }.coerceAtLeast(1L)
    val byteSize: Int get() = pixels.size + (palette?.size ?: 0)

    /** Frame index for a time into the loop, plus the ms left until the next frame. */
    fun frameAt(elapsedMs: Long): Pair<Int, Long> {
        if (frameCount <= 1) return 0 to 1_000L
        var t = Math.floorMod(elapsedMs, loopMs)
        for (i in durationsMs.indices) {
            val d = durationsMs[i]
            if (t < d) return i to (d - t)
            t -= d
        }
        return (frameCount - 1) to 1L
    }

    /** RGB bytes of one frame (a new array). */
    fun rgb(frame: Int): ByteArray {
        val f = Math.floorMod(frame, frameCount)
        val n = width * height
        val out = ByteArray(n * 3)
        val pal = palette
        if (pal == null) {
            System.arraycopy(pixels, f * n * 3, out, 0, n * 3)
        } else {
            var src = f * n
            var dst = 0
            for (i in 0 until n) {
                val p = (pixels[src++].toInt() and 0xFF) * 3
                out[dst++] = pal[p]
                out[dst++] = pal[p + 1]
                out[dst++] = pal[p + 2]
            }
        }
        return out
    }

    /** RGB of a single pixel (x, y) of a frame, as 0xRRGGBB. */
    fun pixel(frame: Int, x: Int, y: Int): Int {
        val f = Math.floorMod(frame, frameCount)
        val i = f * width * height + y * width + x
        val pal = palette
        return if (pal == null) {
            val o = i * 3
            ((pixels[o].toInt() and 0xFF) shl 16) or ((pixels[o + 1].toInt() and 0xFF) shl 8) or (pixels[o + 2].toInt() and 0xFF)
        } else {
            val p = (pixels[i].toInt() and 0xFF) * 3
            ((pal[p].toInt() and 0xFF) shl 16) or ((pal[p + 1].toInt() and 0xFF) shl 8) or (pal[p + 2].toInt() and 0xFF)
        }
    }

    companion object {
        const val MAX_SIDE = 1280
        const val MAX_FRAMES = 2000

        fun decode(data: ByteArray): OpxClip {
            require(data.size >= 11) { "OPXA too short" }
            require(data[0] == 'O'.code.toByte() && data[1] == 'P'.code.toByte() &&
                data[2] == 'X'.code.toByte() && data[3] == 'A'.code.toByte()) { "not OPXA" }
            require(data[4].toInt() == 1) { "OPXA version ${data[4]}" }
            var o = 5
            fun u16(): Int {
                val v = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8)
                o += 2
                return v
            }
            val w = u16()
            val h = u16()
            val n = u16()
            require(w in 1..MAX_SIDE && h in 1..MAX_SIDE && n in 1..MAX_FRAMES) { "bad OPXA size ${w}x${h}x$n" }
            val durs = IntArray(n) { u16().coerceAtLeast(20) }
            val palCount = u16()
            require(palCount in 0..256) { "bad palette" }
            val pal = if (palCount > 0) data.copyOfRange(o, o + palCount * 3).also { o += palCount * 3 } else null
            val expected = w * h * n * (if (pal == null) 3 else 1)
            val px = inflate(data, o, data.size - o, expected)
            require(px.size == expected) { "OPXA payload ${px.size} != $expected" }
            if (pal != null) {
                for (b in px) require((b.toInt() and 0xFF) < palCount) { "palette index out of range" }
            }
            return OpxClip(w, h, durs, pal, px)
        }

        private fun inflate(src: ByteArray, off: Int, len: Int, expected: Int): ByteArray {
            val inf = Inflater()
            try {
                inf.setInput(src, off, len)
                val out = ByteArray(expected)
                var n = 0
                while (n < expected && !inf.finished()) {
                    val k = inf.inflate(out, n, expected - n)
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    n += k
                }
                if (n == expected) return out
                val bos = ByteArrayOutputStream()
                bos.write(out, 0, n)
                return bos.toByteArray()
            } finally {
                inf.end()
            }
        }
    }
}
