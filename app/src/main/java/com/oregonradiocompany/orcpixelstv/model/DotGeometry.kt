package com.oregonradiocompany.orcpixelstv.model

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * CPU reference for the GLES "LED dots" shader (LedMatrixRenderer modes 4 and 5). The shader runs the
 * same integer math per screen pixel; the unit tests use this to prove the dots are crisp (every output
 * pixel is exactly a source colour, the unlit colour or the gap colour: no filtering or blur), that all
 * dots have the same size, and that cell edges snap to whole screen pixels.
 *
 * Geometry, per axis, for an active area of A screen pixels showing G logical cells:
 *   cellPx = A / G (may be fractional)
 *   cell c covers screen pixels [round(c * cellPx), round((c + 1) * cellPx))  -> spans differ by at most 1 px
 *   base   = max(1, floor(min(cellPx.x, cellPx.y)))     one dot pitch, same for every cell and both axes
 *   dotPx  = clamp(round(base * (1 - gap)), 1, base)    gap > 0; with gap == 0 a square dot fills its cell
 *   the dot is centred in its cell (lead = floor((span - dotPx) / 2)), the rest is dark gap
 *   round: keep pixels whose centre is within dotPx / 2 of the dot centre (has an effect from 4 px dots)
 */
object DotGeometry {
    const val GAP_EPS = 0.001f

    fun cellStart(c: Int, cellPx: Double): Int = floor(c * cellPx + 0.5).toInt()

    /** Which cell screen pixel [p] (0-based) belongs to. */
    fun cellOf(p: Int, cellPx: Double, cells: Int): Int {
        var c = (ceil((p + 0.5) / cellPx) - 1.0).toInt()
        if (p < cellStart(c, cellPx)) c -= 1
        if (p >= cellStart(c + 1, cellPx)) c += 1
        return c.coerceIn(0, cells - 1)
    }

    fun basePx(cellPxX: Double, cellPxY: Double): Int = max(1, floor(min(cellPxX, cellPxY)).toInt())

    fun dotPx(base: Int, gap: Float): Int {
        if (gap <= GAP_EPS) return base
        return floor(base * (1.0 - gap) + 0.5).toInt().coerceIn(1, base)
    }

    /** True when screen pixel (px, py) is lit by its cell's dot (false = dark gap). */
    fun insideDot(
        px: Int, py: Int,
        gridW: Int, gridH: Int,
        activeW: Int, activeH: Int,
        gap: Float, round: Boolean,
    ): Boolean {
        val cx = activeW.toDouble() / gridW
        val cy = activeH.toDouble() / gridH
        val c = cellOf(px, cx, gridW)
        val r = cellOf(py, cy, gridH)
        val sx = cellStart(c, cx)
        val sy = cellStart(r, cy)
        val spanX = cellStart(c + 1, cx) - sx
        val spanY = cellStart(r + 1, cy) - sy
        val base = basePx(cx, cy)
        val squareFill = gap <= GAP_EPS && !round
        if (squareFill) return true
        val d = dotPx(base, gap)
        val dx = px - sx - floor((spanX - d) * 0.5).toInt()
        val dy = py - sy - floor((spanY - d) * 0.5).toInt()
        if (dx < 0 || dy < 0 || dx > d - 1 || dy > d - 1) return false
        if (round && d >= 4) {
            val qx = dx + 0.5 - d * 0.5
            val qy = dy + 0.5 - d * 0.5
            val rr = d * 0.5
            return qx * qx + qy * qy <= rr * rr
        }
        return true
    }

    /**
     * Render [rgb] (gridW x gridH RGB24) as LED dots into an activeW x activeH ARGB image, exactly like
     * the shader (brightness 1). [unlit] is the off-LED level 0..0.25.
     */
    fun rasterize(
        rgb: ByteArray, gridW: Int, gridH: Int,
        activeW: Int, activeH: Int,
        gap: Float, round: Boolean, unlit: Float,
    ): IntArray {
        val out = IntArray(activeW * activeH)
        val cx = activeW.toDouble() / gridW
        val cy = activeH.toDouble() / gridH
        val gapArgb = gapColor()
        val unlitArgb = unlitColor(unlit)
        for (y in 0 until activeH) {
            val r = cellOf(y, cy, gridH)
            for (x in 0 until activeW) {
                val c = cellOf(x, cx, gridW)
                val i = (r * gridW + c) * 3
                val red = rgb[i].toInt() and 0xFF
                val green = rgb[i + 1].toInt() and 0xFF
                val blue = rgb[i + 2].toInt() and 0xFF
                val lit = if (max(red, max(green, blue)) < LIT_THRESHOLD) unlitArgb
                else (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                out[y * activeW + x] = if (insideDot(x, y, gridW, gridH, activeW, activeH, gap, round)) lit else gapArgb
            }
        }
        return out
    }

    /** Pixels darker than this (max channel, 0..255) show as an unlit LED: matches step(0.02, luma) in the shader. */
    const val LIT_THRESHOLD = 6

    fun gapColor(): Int = argb(0.008f, 0.009f, 0.011f)

    fun unlitColor(unlit: Float): Int = argb(unlit * 0.9f, unlit, unlit * 1.1f)

    private fun argb(r: Float, g: Float, b: Float): Int {
        fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /**
     * Integer-pixel active rectangle (aspect-fit, centred) for a grid inside a viewport.
     * Returns [x0, y0, w, h]. Integer edges keep every dot on whole screen pixels.
     */
    fun activeRect(viewW: Int, viewH: Int, gridW: Int, gridH: Int): IntArray {
        val vpAspect = viewW.toDouble() / viewH
        val gridAspect = gridW.toDouble() / gridH
        val w: Int
        val h: Int
        if (gridAspect > vpAspect) {
            w = viewW
            h = max(1, floor(viewW / gridAspect + 0.5).toInt().coerceAtMost(viewH))
        } else {
            h = viewH
            w = max(1, floor(viewH * gridAspect + 0.5).toInt().coerceAtMost(viewW))
        }
        return intArrayOf((viewW - w) / 2, (viewH - h) / 2, w, h)
    }
}
