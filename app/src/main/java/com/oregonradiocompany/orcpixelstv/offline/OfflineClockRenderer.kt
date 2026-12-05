package com.oregonradiocompany.orcpixelstv.offline

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object OfflineClockRenderer {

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
        '-' to intArrayOf(0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00),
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

    fun render(
        width: Int,
        height: Int,
        nowMs: Long,
        paired: Boolean,
        localIp: String,
        port: Int,
        pin: String,
    ): ByteArray {
        val rgb = ByteArray(width * height * 3)
        val dt = Date(nowMs)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
        val secFmt = SimpleDateFormat("ss", Locale.US)
        val dateFmt = SimpleDateFormat("EEE MMM dd", Locale.US)

        val hhmm = timeFmt.format(dt)
        val sec = secFmt.format(dt).toIntOrNull() ?: 0
        val colonOn = (nowMs / 1000L) % 2L == 0L
        val clockStr = if (colonOn) hhmm else hhmm.replace(':', ' ')
        val dateStr = dateFmt.format(dt).uppercase(Locale.US)

        // Subtle header
        if (width >= 100) {
            drawText(rgb, width, height, 4, 3, "ORCPIXELS TV", 40, 210, 90, 1)
            val badge = if (paired) "READY" else "PAIR"
            val bx = (width - badge.length * 6 - 3).coerceAtLeast(4)
            drawText(rgb, width, height, bx, 3, badge, 30, 140, 255, 1)
            fillRect(rgb, width, height, 0, 12, width, 1, 14, 34, 22)
        } else {
            drawText(rgb, width, height, 2, 2, "ORC TV", 40, 210, 90, 1)
            fillRect(rgb, width, height, 0, 10, width, 1, 14, 34, 22)
        }

        // Main big clock
        val clockScale = if (width >= 160 && height >= 80) 4 else if (width >= 120) 3 else 2
        val clockW = clockStr.length * 6 * clockScale - clockScale
        val clockX = ((width - clockW) / 2).coerceAtLeast(2)
        val topReserve = if (!paired && width >= 120) 10 else 4
        val clockY = (height / 2 - (7 * clockScale) / 2 - topReserve).coerceAtLeast(14)
        drawText(rgb, width, height, clockX, clockY, clockStr, 255, 236, 190, clockScale)

        // Seconds progress bar
        val barReserve = if (!paired && width >= 140 && height >= 85) 28 else if (!paired && width >= 120) 20 else 14
        val barY = (clockY + 7 * clockScale + 3).coerceAtMost(height - barReserve)
        val barX = 6
        val barW = (width - 12).coerceAtLeast(10)
        fillRect(rgb, width, height, barX, barY, barW, 2, 22, 26, 32)
        val fillW = ((sec / 59.0) * barW).toInt().coerceIn(1, barW)
        fillRect(rgb, width, height, barX, barY, fillW, 2, 40, 210, 90)

        // Date / Pairing info
        val infoY = (barY + 5).coerceAtMost(height - 9)
        if (!paired) {
            if (width >= 120) {
                val addrTxt = "$localIp:$port"
                val ax = ((width - addrTxt.length * 6) / 2).coerceAtLeast(2)
                drawText(rgb, width, height, ax, infoY, addrTxt, 120, 200, 255, 1)

                val pinTxt = "PIN $pin"
                val pinScale = if (width >= 140 && height >= 85) 2 else 1
                val pinW = pinTxt.length * 6 * pinScale - pinScale
                val px = ((width - pinW) / 2).coerceAtLeast(2)
                val py = (infoY + 9).coerceAtMost(height - 7 * pinScale - 1)
                drawText(rgb, width, height, px, py, pinTxt, 255, 168, 20, pinScale)
            } else {
                val pinTxt = "PIN $pin"
                val px = ((width - pinTxt.length * 6) / 2).coerceAtLeast(2)
                drawText(rgb, width, height, px, infoY, pinTxt, 255, 168, 20, 1)
            }
        } else {
            val dx = ((width - dateStr.length * 6) / 2).coerceAtLeast(2)
            drawText(rgb, width, height, dx, infoY, dateStr, 120, 200, 255, 1)
        }
        return rgb
    }

    private fun drawText(
        rgb: ByteArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        text: String,
        r: Int,
        g: Int,
        b: Int,
        scale: Int,
    ) {
        var cx = x0
        for (ch in text) {
            val rows = FONT_5X7[ch.uppercaseChar()] ?: FONT_5X7[' ']!!
            for (ry in 0 until 7) {
                val bits = rows[ry]
                for (rx in 0 until 5) {
                    if ((bits and (1 shl (4 - rx))) != 0) {
                        fillRect(rgb, w, h, cx + rx * scale, y0 + ry * scale, scale, scale, r, g, b)
                    }
                }
            }
            cx += 6 * scale
        }
    }

    private fun fillRect(
        rgb: ByteArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        r: Int,
        g: Int,
        b: Int,
    ) {
        val xEnd = (x0 + rw).coerceAtMost(w)
        val yEnd = (y0 + rh).coerceAtMost(h)
        val xStart = x0.coerceAtLeast(0)
        val yStart = y0.coerceAtLeast(0)
        for (y in yStart until yEnd) {
            var idx = (y * w + xStart) * 3
            for (x in xStart until xEnd) {
                rgb[idx++] = r.toByte()
                rgb[idx++] = g.toByte()
                rgb[idx++] = b.toByte()
            }
        }
    }
}
