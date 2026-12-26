package com.oregonradiocompany.orcpixelstv.model

import org.json.JSONObject

/** LED dot shape for the parametric "LED dots" renderer (v0.4.0). */
enum class DotShape(val id: String) {
    SQUARE("square"),
    ROUND("round");

    companion object {
        fun fromId(id: String?): DotShape? {
            val k = id?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.id == k }
        }
    }
}

/**
 * The PC's render_style control (see tv-protocol.md):
 * {"type":"render_style","dot":"square"|"round","gap":0.0-0.5,"logical_w":W,"logical_h":H}
 *
 * Every logical pixel of the incoming frame is drawn as one LED dot. [gap] is the fraction of one
 * cell that is dark gap (0 = touching, 0.5 = the dot is half the cell). [unlit] is the brightness
 * (0..0.25) of an "off" LED, so a dark area still reads as an LED panel; 0 = pure black.
 */
data class RenderStyle(
    val dot: DotShape = DotShape.SQUARE,
    val gap: Float = GAP_DEFAULT,
    val logicalW: Int = 0,
    val logicalH: Int = 0,
    val unlit: Float = UNLIT_DEFAULT,
) {
    val ledStyle: LedStyle
        get() = if (dot == DotShape.ROUND) LedStyle.DOT_ROUND else LedStyle.DOT_SQUARE

    companion object {
        const val GAP_MIN = 0f
        const val GAP_MAX = 0.5f
        const val GAP_DEFAULT = 0.2f
        const val UNLIT_MAX = 0.25f
        const val UNLIT_DEFAULT = 0.06f
        const val TYPE = "render_style"

        fun clampGap(g: Double): Float =
            if (g.isNaN() || g.isInfinite()) GAP_DEFAULT else g.coerceIn(GAP_MIN.toDouble(), GAP_MAX.toDouble()).toFloat()

        fun clampUnlit(u: Double): Float =
            if (u.isNaN() || u.isInfinite()) UNLIT_DEFAULT else u.coerceIn(0.0, UNLIT_MAX.toDouble()).toFloat()

        /**
         * Parse a render_style (or the same keys inside a "config" body). Missing keys keep [current].
         * Returns null when "dot" is present but not a known shape (the whole message is ignored), or when
         * neither "dot" nor "gap" is present.
         */
        fun fromJson(obj: JSONObject, current: RenderStyle = RenderStyle()): RenderStyle? {
            val hasDot = obj.has("dot")
            val hasGap = obj.has("gap")
            if (!hasDot && !hasGap) return null
            val dot = if (hasDot) DotShape.fromId(obj.optString("dot", "")) ?: return null else current.dot
            val gap = if (hasGap) clampGap(obj.optDouble("gap", Double.NaN)) else current.gap
            val unlit = if (obj.has("unlit")) clampUnlit(obj.optDouble("unlit", Double.NaN)) else current.unlit
            val lw = obj.optInt("logical_w", current.logicalW).coerceIn(0, 65535)
            val lh = obj.optInt("logical_h", current.logicalH).coerceIn(0, 65535)
            return RenderStyle(dot, gap, lw, lh, unlit)
        }
    }
}
