package com.oregonradiocompany.orcpixelstv.content

/** Minimal RGB888 image with PIL-style inclusive rectangles, used by the card composer and screen scaling. */
class RgbImage(val width: Int, val height: Int, fill: Int = 0) {
    val rgb = ByteArray(width * height * 3)

    init {
        if (fill != 0) fillRect(0, 0, width - 1, height - 1, fill)
    }

    fun set(x: Int, y: Int, c: Int) {
        if (x < 0 || y < 0 || x >= width || y >= height) return
        val i = (y * width + x) * 3
        rgb[i] = (c shr 16).toByte()
        rgb[i + 1] = (c shr 8).toByte()
        rgb[i + 2] = c.toByte()
    }

    fun get(x: Int, y: Int): Int {
        val i = (y * width + x) * 3
        return ((rgb[i].toInt() and 0xFF) shl 16) or ((rgb[i + 1].toInt() and 0xFF) shl 8) or (rgb[i + 2].toInt() and 0xFF)
    }

    /** PIL ImageDraw.rectangle((x0, y0, x1, y1), fill=c): both corners inclusive. */
    fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
        if (x1 < x0 || y1 < y0) return
        for (y in maxOf(0, y0)..minOf(height - 1, y1)) for (x in maxOf(0, x0)..minOf(width - 1, x1)) set(x, y, c)
    }

    /** PIL ImageDraw.rectangle((x0, y0, x1, y1), outline=c): 1 px border, corners inclusive. */
    fun outlineRect(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
        if (x1 < x0 || y1 < y0) return
        for (x in x0..x1) {
            set(x, y0, c)
            set(x, y1, c)
        }
        for (y in y0..y1) {
            set(x0, y, c)
            set(x1, y, c)
        }
    }

    /** Pastes a clip frame at (dx, dy), optionally scaled up by an integer factor (nearest). */
    fun paste(clip: OpxClip, frame: Int, dx: Int, dy: Int, scale: Int = 1) {
        for (y in 0 until clip.height) for (x in 0 until clip.width) {
            val c = clip.pixel(frame, x, y)
            if (scale == 1) {
                set(dx + x, dy + y, c)
            } else {
                for (sy in 0 until scale) for (sx in 0 until scale) set(dx + x * scale + sx, dy + y * scale + sy, c)
            }
        }
    }

    companion object {
        fun rgb(r: Int, g: Int, b: Int): Int = ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        /** Box-filter downscale by an integer factor, then centred into a w x h black canvas (orcpixels.fit). */
        fun fitDown(src: ByteArray, sw: Int, sh: Int, w: Int, h: Int): ByteArray {
            if (sw == w && sh == h) return src
            val k = maxOf(1, maxOf((sw + w - 1) / w, (sh + h - 1) / h))
            val nw = sw / k
            val nh = sh / k
            val out = RgbImage(w, h)
            val ox = (w - nw) / 2
            val oy = (h - nh) / 2
            for (y in 0 until nh) for (x in 0 until nw) {
                var r = 0
                var g = 0
                var b = 0
                for (yy in 0 until k) for (xx in 0 until k) {
                    val i = ((y * k + yy) * sw + (x * k + xx)) * 3
                    r += src[i].toInt() and 0xFF
                    g += src[i + 1].toInt() and 0xFF
                    b += src[i + 2].toInt() and 0xFF
                }
                val n = k * k
                out.set(ox + x, oy + y, rgb(r / n, g / n, b / n))
            }
            return out.rgb
        }
    }
}
