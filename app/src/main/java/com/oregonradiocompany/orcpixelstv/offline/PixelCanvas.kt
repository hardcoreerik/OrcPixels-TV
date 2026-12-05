package com.oregonradiocompany.orcpixelstv.offline

import kotlin.math.abs
import kotlin.math.roundToInt

class PixelCanvas(val width: Int, val height: Int) {
    val rgb: ByteArray = ByteArray(width * height * 3)

    fun setPixel(x: Int, y: Int, r: Int, g: Int, b: Int) {
        if (x < 0 || x >= width || y < 0 || y >= height) return
        val idx = (y * width + x) * 3
        rgb[idx] = r.coerceIn(0, 255).toByte()
        rgb[idx + 1] = g.coerceIn(0, 255).toByte()
        rgb[idx + 2] = b.coerceIn(0, 255).toByte()
    }

    fun fillRect(x0: Int, y0: Int, rw: Int, rh: Int, r: Int, g: Int, b: Int) {
        if (rw <= 0 || rh <= 0) return
        val xStart = x0.coerceAtLeast(0)
        val yStart = y0.coerceAtLeast(0)
        val xEnd = (x0 + rw).coerceAtMost(width)
        val yEnd = (y0 + rh).coerceAtMost(height)
        if (xStart >= xEnd || yStart >= yEnd) return
        val rb = r.coerceIn(0, 255).toByte()
        val gb = g.coerceIn(0, 255).toByte()
        val bb = b.coerceIn(0, 255).toByte()
        for (y in yStart until yEnd) {
            var idx = (y * width + xStart) * 3
            for (x in xStart until xEnd) {
                rgb[idx++] = rb
                rgb[idx++] = gb
                rgb[idx++] = bb
            }
        }
    }

    fun drawRect(x0: Int, y0: Int, rw: Int, rh: Int, r: Int, g: Int, b: Int) {
        if (rw <= 0 || rh <= 0) return
        fillRect(x0, y0, rw, 1, r, g, b)
        fillRect(x0, y0 + rh - 1, rw, 1, r, g, b)
        fillRect(x0, y0, 1, rh, r, g, b)
        fillRect(x0 + rw - 1, y0, 1, rh, r, g, b)
    }

    fun drawLine(x0: Int, y0: Int, x1: Int, y1: Int, r: Int, g: Int, b: Int) {
        var cx = x0
        var cy = y0
        val dx = abs(x1 - x0)
        val sx = if (x0 < x1) 1 else -1
        val dy = -abs(y1 - y0)
        val sy = if (y0 < y1) 1 else -1
        var err = dx + dy
        while (true) {
            setPixel(cx, cy, r, g, b)
            if (cx == x1 && cy == y1) break
            val e2 = 2 * err
            if (e2 >= dy) {
                err += dy
                cx += sx
            }
            if (e2 <= dx) {
                err += dx
                cy += sy
            }
        }
    }

    fun fillCircle(cx: Int, cy: Int, radius: Int, r: Int, g: Int, b: Int) {
        val r2 = radius * radius
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy <= r2) {
                    setPixel(cx + dx, cy + dy, r, g, b)
                }
            }
        }
    }

    fun drawText(x0: Int, y0: Int, text: String, r: Int, g: Int, b: Int, scale: Int = 1) {
        val s = scale.coerceAtLeast(1)
        var cx = x0
        for (ch in text) {
            val glyph = FONT_5X7[ch.uppercaseChar()] ?: FONT_5X7[' ']!!
            for (ry in 0 until 7) {
                val bits = glyph[ry]
                for (rx in 0 until 5) {
                    if ((bits and (1 shl (4 - rx))) != 0) {
                        fillRect(cx + rx * s, y0 + ry * s, s, s, r, g, b)
                    }
                }
            }
            cx += 6 * s
        }
    }

    fun textWidth(text: String, scale: Int = 1): Int {
        if (text.isEmpty()) return 0
        return text.length * 6 * scale.coerceAtLeast(1) - scale.coerceAtLeast(1)
    }

    fun drawTextCentered(y0: Int, text: String, r: Int, g: Int, b: Int, scale: Int = 1, centerX: Int = width / 2) {
        val tw = textWidth(text, scale)
        drawText((centerX - tw / 2).coerceAtLeast(1), y0, text, r, g, b, scale)
    }

    fun drawProgressBar(x0: Int, y0: Int, w: Int, h: Int, fraction: Float, fgR: Int, fgG: Int, fgB: Int, bgR: Int = 20, bgG: Int = 26, bgB: Int = 34) {
        if (w <= 0 || h <= 0) return
        fillRect(x0, y0, w, h, bgR, bgG, bgB)
        val fw = (w * fraction.coerceIn(0f, 1f)).roundToInt().coerceIn(0, w)
        if (fw > 0) fillRect(x0, y0, fw, h, fgR, fgG, fgB)
    }

    fun drawSparkline(x0: Int, y0: Int, w: Int, h: Int, values: List<Double>, r: Int, g: Int, b: Int) {
        if (values.size < 2 || w < 4 || h < 4) return
        val minV = values.minOrNull() ?: return
        val maxV = values.maxOrNull() ?: return
        val span = (maxV - minV).let { if (it < 1e-6) 1.0 else it }
        var prevX = x0
        var prevY = y0 + h - 1 - (((values[0] - minV) / span) * (h - 1)).roundToInt()
        for (i in 1 until values.size) {
            val nx = x0 + (i * (w - 1)) / (values.size - 1)
            val ny = y0 + h - 1 - (((values[i] - minV) / span) * (h - 1)).roundToInt()
            drawLine(prevX, prevY, nx, ny, r, g, b)
            prevX = nx
            prevY = ny
        }
    }

    companion object {
        private val FONT_5X7: Map<Char, IntArray> = mapOf(
            '0' to intArrayOf(0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E),
            '1' to intArrayOf(0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E),
            '2' to intArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F),
            '3' to intArrayOf(0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E),
            '4' to intArrayOf(0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02),
            '5' to intArrayOf(0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E),
            '6' to intArrayOf(0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E),
            '7' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08),
            '8' to intArrayOf(0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E),
            '9' to intArrayOf(0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C),
            ':' to intArrayOf(0x00, 0x04, 0x04, 0x00, 0x04, 0x04, 0x00),
            '.' to intArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x04),
            ',' to intArrayOf(0x00, 0x00, 0x00, 0x00, 0x04, 0x04, 0x08),
            '-' to intArrayOf(0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00),
            '+' to intArrayOf(0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00),
            '/' to intArrayOf(0x01, 0x02, 0x02, 0x04, 0x08, 0x08, 0x10),
            '%' to intArrayOf(0x18, 0x19, 0x02, 0x04, 0x08, 0x13, 0x03),
            '$' to intArrayOf(0x04, 0x0F, 0x14, 0x0E, 0x05, 0x1E, 0x04),
            '!' to intArrayOf(0x04, 0x04, 0x04, 0x04, 0x04, 0x00, 0x04),
            '?' to intArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x00, 0x04),
            '(' to intArrayOf(0x02, 0x04, 0x08, 0x08, 0x08, 0x04, 0x02),
            ')' to intArrayOf(0x08, 0x04, 0x02, 0x02, 0x02, 0x04, 0x08),
            '*' to intArrayOf(0x00, 0x15, 0x0E, 0x1F, 0x0E, 0x15, 0x00),
            '_' to intArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1F),
            '\'' to intArrayOf(0x04, 0x04, 0x08, 0x00, 0x00, 0x00, 0x00),
            '#' to intArrayOf(0x0A, 0x0A, 0x1F, 0x0A, 0x1F, 0x0A, 0x0A),
            '°' to intArrayOf(0x06, 0x09, 0x09, 0x06, 0x00, 0x00, 0x00),
            ' ' to intArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            'A' to intArrayOf(0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
            'B' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E),
            'C' to intArrayOf(0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E),
            'D' to intArrayOf(0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C),
            'E' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F),
            'F' to intArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10),
            'G' to intArrayOf(0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F),
            'H' to intArrayOf(0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
            'I' to intArrayOf(0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
            'J' to intArrayOf(0x07, 0x02, 0x02, 0x02, 0x12, 0x12, 0x0C),
            'K' to intArrayOf(0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11),
            'L' to intArrayOf(0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F),
            'M' to intArrayOf(0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11),
            'N' to intArrayOf(0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11),
            'O' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'P' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10),
            'Q' to intArrayOf(0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D),
            'R' to intArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11),
            'S' to intArrayOf(0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E),
            'T' to intArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04),
            'U' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'V' to intArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04),
            'W' to intArrayOf(0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11),
            'X' to intArrayOf(0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11),
            'Y' to intArrayOf(0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04),
            'Z' to intArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F),
        )
    }
}
