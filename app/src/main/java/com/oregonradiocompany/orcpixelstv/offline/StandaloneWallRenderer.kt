package com.oregonradiocompany.orcpixelstv.offline

import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

object StandaloneWallRenderer {

    fun isAnimatedFeed(feedId: String): Boolean = feedId == "aurora" || feedId == "starfield"

    fun render(
        width: Int,
        height: Int,
        nowMs: Long,
        feedId: String,
        settings: SyncedSettings,
        snap: FeedSnapshot,
        rotateFraction: Float = 0f,
    ): ByteArray {
        val c = PixelCanvas(width, height)
        val dt = Date(nowMs)
        val hhmm = SimpleDateFormat(if (settings.clock24h) "HH:mm" else "hh:mm", Locale.US).format(dt)
        val badge = SyncedSettings.feedTitle(feedId).uppercase(Locale.US)

        // Top header bar
        if (width >= 100) {
            c.drawText(3, 2, "ORCPIXELS TV", 40, 210, 90, 1)
            val rightTxt = "$badge $hhmm"
            val rx = (width - c.textWidth(rightTxt, 1) - 3).coerceAtLeast(60)
            c.drawText(rx, 2, rightTxt, 70, 175, 255, 1)
            c.fillRect(0, 11, width, 1, 14, 38, 24)
        } else {
            c.drawText(2, 1, badge.take(9), 40, 210, 90, 1)
            c.fillRect(0, 9, width, 1, 14, 38, 24)
        }

        val topY = if (width >= 100) 13 else 11
        val bodyH = (height - topY - 3).coerceAtLeast(20)

        when (feedId) {
            "weather" -> renderWeather(c, topY, bodyH, settings, snap.weather)
            "solar" -> renderSolar(c, topY, bodyH, snap.solar)
            "crypto" -> renderCrypto(c, topY, bodyH, snap.crypto)
            "iss" -> renderIss(c, topY, bodyH, nowMs, snap.iss)
            "aurora" -> renderAurora(c, topY, bodyH, nowMs)
            "starfield" -> renderStarfield(c, topY, bodyH, nowMs)
            "github" -> renderGithub(c, topY, bodyH, settings, snap.github)
            else -> renderClockWall(c, topY, bodyH, nowMs, settings, snap)
        }

        // Bottom rotation progress bar
        c.drawProgressBar(0, height - 2, width, 2, rotateFraction, 40, 210, 90, 12, 18, 16)
        return c.rgb
    }

    private fun renderClockWall(
        c: PixelCanvas,
        topY: Int,
        bodyH: Int,
        nowMs: Long,
        settings: SyncedSettings,
        snap: FeedSnapshot,
    ) {
        val dt = Date(nowMs)
        val timeFmt = SimpleDateFormat(if (settings.clock24h) "HH:mm" else "hh:mm", Locale.US)
        val amPm = if (settings.clock24h) "" else SimpleDateFormat("a", Locale.US).format(dt)
        val sec = SimpleDateFormat("ss", Locale.US).format(dt).toIntOrNull() ?: 0
        val colon = (nowMs / 1000L) % 2L == 0L
        val hhmm = timeFmt.format(dt).let { if (colon) it else it.replace(':', ' ') }
        val dateStr = SimpleDateFormat("EEE MMM dd", Locale.US).format(dt).uppercase(Locale.US)

        if (c.width >= 120) {
            // Left panel: clock; Right panel: 3 live summary tiles
            val splitX = (c.width * 58) / 100
            c.fillRect(splitX, topY, 1, bodyH, 16, 36, 26)

            val clockScale = if (splitX >= 100) 3 else 2
            val cy = topY + (bodyH / 2 - (7 * clockScale) / 2 - 7).coerceAtLeast(3)
            // Centre the time and its AM/PM together so the suffix never overlaps the last digit.
            val timeW = c.textWidth(hhmm, clockScale)
            val amW = if (amPm.isNotEmpty()) c.textWidth(amPm, 1) + 3 else 0
            if (amW > 0 && timeW + amW <= splitX - 4) {
                val x0 = ((splitX - timeW - amW) / 2).coerceAtLeast(1)
                c.drawText(x0, cy, hhmm, 255, 236, 190, clockScale)
                c.drawText(x0 + timeW + 3, cy + 7 * clockScale - 7, amPm, 130, 180, 150, 1)
            } else {
                c.drawTextCentered(cy, hhmm, 255, 236, 190, clockScale, centerX = splitX / 2)
                if (amPm.isNotEmpty()) c.drawText(splitX - 16, cy, amPm, 130, 180, 150, 1)
            }
            val barY = cy + 7 * clockScale + 4
            c.drawProgressBar(5, barY, splitX - 10, 2, sec / 59f, 40, 210, 90)
            c.drawTextCentered(barY + 5, dateStr, 110, 195, 255, 1, centerX = splitX / 2)

            // Right stacked tiles
            val rx = splitX + 3
            val rw = c.width - rx - 2
            val tileH = ((bodyH - 4) / 3).coerceAtLeast(14)

            // Tile 1: Weather
            drawTile(c, rx, topY + 1, rw, tileH - 1, 12, 22, 34)
            c.drawText(rx + 2, topY + 3, "WX", 90, 185, 255, 1)
            val wxTxt = snap.weather?.let { "${it.temp.roundToInt()}°${it.unit}" } ?: "--"
            c.drawText(rx + 18, topY + 3, wxTxt, 255, 230, 140, 1)
            val cond = snap.weather?.condition?.take(9) ?: "SYNCING"
            c.drawText(rx + 2, topY + 12, cond, 160, 190, 210, 1)

            // Tile 2: Solar
            val t2y = topY + tileH + 1
            drawTile(c, rx, t2y, rw, tileH - 1, 28, 20, 12)
            c.drawText(rx + 2, t2y + 2, "SFI", 255, 175, 60, 1)
            val sfiTxt = snap.solar?.let { "${it.sfi} K${String.format(Locale.US, "%.0f", it.kp)}" } ?: "--"
            c.drawText(rx + 22, t2y + 2, sfiTxt, 255, 236, 180, 1)
            val band = snap.solar?.bandCondition ?: "WAIT"
            val bc = if (band == "GOOD") Triple(50, 225, 110) else if (band == "FAIR") Triple(255, 190, 50) else Triple(255, 80, 80)
            c.drawText(rx + 2, t2y + 11, "HF $band", bc.first, bc.second, bc.third, 1)

            // Tile 3: Crypto
            val t3y = topY + tileH * 2 + 1
            drawTile(c, rx, t3y, rw, tileH - 1, 14, 28, 20)
            val btc = snap.crypto?.coins?.firstOrNull()
            c.drawText(rx + 2, t3y + 2, btc?.symbol ?: "BTC", 70, 225, 130, 1)
            val pTxt = btc?.let { formatUsdShort(it.priceUsd) } ?: "--"
            c.drawText(rx + 2, t3y + 11, pTxt, 230, 250, 235, 1)
        } else {
            val cy = topY + 10
            c.drawTextCentered(cy, hhmm, 255, 236, 190, 2)
            c.drawProgressBar(4, cy + 18, c.width - 8, 2, sec / 59f, 40, 210, 90)
            c.drawTextCentered(cy + 24, dateStr, 110, 195, 255, 1)
        }
    }

    private fun renderWeather(c: PixelCanvas, topY: Int, bodyH: Int, s: SyncedSettings, w: WeatherData?) {
        val city = (w?.city ?: s.weatherCity).uppercase(Locale.US).take(14)
        c.drawText(4, topY + 2, city, 120, 200, 255, 1)
        if (w == null) {
            c.drawTextCentered(topY + bodyH / 2 - 4, "FETCHING WX...", 180, 195, 210, 1)
            return
        }
        val tempStr = "${w.temp.roundToInt()}°${w.unit}"
        val scale = if (c.width >= 120) 3 else 2
        c.drawText(4, topY + 13, tempStr, 255, 225, 110, scale)
        val rightX = if (c.width >= 120) (c.width * 54) / 100 else 4
        val condY = if (c.width >= 120) topY + 13 else topY + 32
        c.drawText(rightX, condY, w.condition, 90, 225, 150, 1)
        c.drawText(rightX, condY + 10, "H:${w.high.roundToInt()} L:${w.low.roundToInt()}", 200, 215, 230, 1)
        c.drawText(rightX, condY + 20, "W:${w.wind.roundToInt()}MPH", 140, 180, 220, 1)

        if (w.hourlyTemps.size >= 2 && bodyH >= 52) {
            val sy = topY + bodyH - 22
            c.drawRect(3, sy - 2, c.width - 6, 21, 20, 35, 50)
            c.drawSparkline(5, sy, c.width - 10, 17, w.hourlyTemps, 80, 200, 255)
        }
    }

    private fun renderSolar(c: PixelCanvas, topY: Int, bodyH: Int, s: SolarData?) {
        c.drawText(4, topY + 2, "NOAA SPACE WX", 255, 180, 50, 1)
        if (s == null) {
            c.drawTextCentered(topY + bodyH / 2 - 4, "FETCHING SOLAR...", 180, 195, 210, 1)
            return
        }
        val scale = if (c.width >= 120) 2 else 1
        c.drawText(4, topY + 14, "SFI ${s.sfi}", 255, 230, 140, scale)
        c.drawText(4, topY + 14 + 7 * scale + 5, "KP ${String.format(Locale.US, "%.1f", s.kp)}  ${s.gScale}", 110, 200, 255, 1)

        val bc = if (s.bandCondition == "GOOD") Triple(50, 225, 110) else if (s.bandCondition == "FAIR") Triple(255, 190, 50) else Triple(255, 80, 80)
        c.drawText(4, topY + 14 + 7 * scale + 16, "HF COND: ${s.bandCondition}", bc.first, bc.second, bc.third, 1)

        // Kp bar gauge 0..9
        val gy = topY + bodyH - 14
        val gw = c.width - 8
        c.drawProgressBar(4, gy, gw, 7, (s.kp / 9.0).toFloat(), bc.first, bc.second, bc.third, 24, 28, 36)
        c.drawRect(4, gy, gw, 7, 50, 60, 75)
    }

    private fun renderCrypto(c: PixelCanvas, topY: Int, bodyH: Int, cr: CryptoData?) {
        c.drawText(4, topY + 2, "CRYPTO USD 24H", 70, 225, 130, 1)
        if (cr == null || cr.coins.isEmpty()) {
            c.drawTextCentered(topY + bodyH / 2 - 4, "FETCHING MARKET...", 180, 195, 210, 1)
            return
        }
        val rowH = ((bodyH - 14) / cr.coins.size.coerceAtLeast(1)).coerceAtMost(20)
        cr.coins.forEachIndexed { idx, q ->
            val y = topY + 14 + idx * rowH
            if (y + 8 >= topY + bodyH) return@forEachIndexed
            c.drawText(4, y, q.symbol, 245, 245, 220, 1)
            c.drawText(34, y, formatUsdShort(q.priceUsd), 255, 255, 255, 1)
            val up = q.change24h >= 0.0
            val sign = if (up) "+" else ""
            val chgTxt = "$sign${String.format(Locale.US, "%.1f", q.change24h)}%"
            val col = if (up) Triple(50, 230, 110) else Triple(255, 85, 85)
            val cx = (c.width - c.textWidth(chgTxt, 1) - 4).coerceAtLeast(80)
            c.drawText(cx, y, chgTxt, col.first, col.second, col.third, 1)
        }
    }

    private fun renderIss(c: PixelCanvas, topY: Int, bodyH: Int, nowMs: Long, iss: IssData?) {
        val mapH = (bodyH - 18).coerceAtLeast(24)
        val mapY = topY + 2
        val mapW = c.width - 8
        val mapX = 4

        // Equator + prime meridian grid
        c.drawRect(mapX, mapY, mapW, mapH, 20, 50, 42)
        c.fillRect(mapX + 1, mapY + mapH / 2, mapW - 2, 1, 14, 34, 30)
        c.fillRect(mapX + mapW / 2, mapY + 1, 1, mapH - 2, 14, 34, 30)

        // Coarse pixel continent blocks (lon -180..180, lat 90..-90)
        for (box in CONTINENT_BOXES) {
            val x1 = mapX + (((box[0] + 180.0) / 360.0) * (mapW - 2)).roundToInt() + 1
            val x2 = mapX + (((box[2] + 180.0) / 360.0) * (mapW - 2)).roundToInt() + 1
            val y1 = mapY + (((90.0 - box[1]) / 180.0) * (mapH - 2)).roundToInt() + 1
            val y2 = mapY + (((90.0 - box[3]) / 180.0) * (mapH - 2)).roundToInt() + 1
            c.fillRect(x1, y1, (x2 - x1).coerceAtLeast(2), (y2 - y1).coerceAtLeast(2), 26, 78, 48)
        }

        val infoY = mapY + mapH + 3
        if (iss == null) {
            c.drawText(4, infoY, "ISS: LOCATING...", 150, 210, 230, 1)
            return
        }

        val ix = mapX + (((iss.lon + 180.0) / 360.0) * (mapW - 2)).roundToInt().coerceIn(1, mapW - 2)
        val iy = mapY + (((90.0 - iss.lat) / 180.0) * (mapH - 2)).roundToInt().coerceIn(1, mapH - 2)
        val pulse = ((nowMs / 500L) % 2L) == 0L
        c.drawLine(ix - 4, iy, ix + 4, iy, 40, 170, 220)
        c.drawLine(ix, iy - 4, ix, iy + 4, 40, 170, 220)
        c.fillCircle(ix, iy, if (pulse) 2 else 1, 255, 235, 80)

        val latStr = String.format(Locale.US, "%.1f", iss.lat)
        val lonStr = String.format(Locale.US, "%.1f", iss.lon)
        c.drawText(4, infoY, "ISS $latStr,$lonStr", 110, 220, 255, 1)
        if (c.width >= 120) {
            val altStr = "${iss.altKm.roundToInt()}KM"
            c.drawText(c.width - c.textWidth(altStr, 1) - 4, infoY, altStr, 255, 200, 90, 1)
        }
    }

    private fun renderGithub(c: PixelCanvas, topY: Int, bodyH: Int, s: SyncedSettings, gh: GithubData?) {
        val user = (gh?.user ?: s.githubUser).ifBlank { "NOT SET" }.uppercase(Locale.US).take(14)
        c.drawText(4, topY + 2, "GITHUB: $user", 170, 150, 255, 1)
        if (s.githubUser.isBlank()) {
            c.drawTextCentered(topY + bodyH / 2 - 4, "SYNC USER FROM PC", 180, 190, 210, 1)
            return
        }
        if (gh == null) {
            c.drawTextCentered(topY + bodyH / 2 - 4, "FETCHING REPOS...", 180, 190, 210, 1)
            return
        }
        val scale = if (c.width >= 120) 2 else 1
        c.drawText(4, topY + 16, "REPOS ${gh.repos}", 110, 225, 255, scale)
        c.drawText(4, topY + 16 + 7 * scale + 6, "STARS *${gh.stars}", 255, 210, 70, scale)
    }

    private fun renderAurora(c: PixelCanvas, topY: Int, bodyH: Int, nowMs: Long) {
        val t = (nowMs % 600_000L) / 1000.0
        val yEnd = topY + bodyH
        for (y in topY until yEnd) {
            val ny = (y - topY).toDouble() / bodyH.coerceAtLeast(1)
            for (x in 0 until c.width) {
                val nx = x.toDouble() / c.width.coerceAtLeast(1)
                val w1 = 0.36 + 0.16 * sin(nx * 5.2 + t * 0.9) + 0.08 * cos(nx * 11.0 - t * 1.4)
                val w2 = 0.56 + 0.14 * cos(nx * 4.1 - t * 0.7) + 0.07 * sin(nx * 9.3 + t * 1.1)
                val d1 = kotlin.math.abs(ny - w1)
                val d2 = kotlin.math.abs(ny - w2)
                val b1 = (1.0 - (d1 * 4.5)).coerceIn(0.0, 1.0)
                val b2 = (1.0 - (d2 * 5.0)).coerceIn(0.0, 1.0)
                val r = (4 + 28 * b2 + 42 * b2 * b2).roundToInt()
                val g = (8 + 205 * b1 + 65 * b2).roundToInt()
                val b = (18 + 115 * b1 + 195 * b2).roundToInt()
                c.setPixel(x, y, r, g, b)
            }
        }
        // Subtle twinkling stars in upper sky
        for (i in 0 until 22) {
            val sx = ((i * 73 + 17) % c.width)
            val sy = topY + ((i * 29 + 5) % (bodyH / 2).coerceAtLeast(4))
            val tw = 0.55 + 0.45 * sin(t * 2.1 + i * 1.7)
            val v = (140 * tw).roundToInt()
            c.setPixel(sx, sy, v, v + 15, (v + 35).coerceAtMost(255))
        }
    }

    private fun renderStarfield(c: PixelCanvas, topY: Int, bodyH: Int, nowMs: Long) {
        c.fillRect(0, topY, c.width, bodyH, 2, 4, 9)
        val t = (nowMs % 600_000L) / 1000.0
        val cx = c.width / 2.0
        val cy = topY + bodyH / 2.0
        val halfW = (c.width / 2.0).coerceAtLeast(8.0)
        val halfH = (bodyH / 2.0).coerceAtLeast(8.0)
        for (i in 0 until 64) {
            val angle = i * 2.399963
            val dirX = cos(angle)
            val dirY = sin(angle)
            val speed = 0.28 + (i % 5) * 0.08
            val phase = ((i * 0.173) + t * speed) % 1.0
            val z = 1.0 - phase
            val proj = 0.18 / z.coerceAtLeast(0.08)
            val sx = (cx + dirX * halfW * proj).roundToInt()
            val sy = (cy + dirY * halfH * proj).roundToInt()
            if (sx in 0 until c.width && sy in topY until (topY + bodyH)) {
                val bright = (phase * 235.0 + 20.0).roundToInt().coerceIn(20, 255)
                val cyanTint = if (i % 3 == 0) 255 else bright
                c.setPixel(sx, sy, bright, bright, cyanTint)
                if (phase > 0.72) {
                    c.setPixel(sx + 1, sy, bright / 2, bright / 2, cyanTint / 2)
                }
            }
        }
    }

    private fun drawTile(c: PixelCanvas, x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int) {
        c.fillRect(x, y, w, h, r, g, b)
        c.drawRect(x, y, w, h, (r * 2).coerceAtMost(255), (g * 2).coerceAtMost(255), (b * 2).coerceAtMost(255))
    }

    private fun formatUsdShort(v: Double): String = when {
        v >= 10_000.0 -> "$${(v / 1000.0).let { String.format(Locale.US, "%.1fK", it) }}"
        v >= 100.0 -> "$${v.roundToInt()}"
        else -> "$${String.format(Locale.US, "%.2f", v)}"
    }

    // [lonMin, latMax, lonMax, latMin]
    private val CONTINENT_BOXES = arrayOf(
        doubleArrayOf(-160.0, 70.0, -55.0, 15.0),   // N America
        doubleArrayOf(-82.0, 12.0, -35.0, -54.0),   // S America
        doubleArrayOf(-10.0, 70.0, 40.0, 36.0),     // Europe
        doubleArrayOf(-17.0, 35.0, 50.0, -34.0),    // Africa
        doubleArrayOf(42.0, 72.0, 145.0, 10.0),     // Asia
        doubleArrayOf(113.0, -11.0, 153.0, -40.0),  // Australia
    )
}
