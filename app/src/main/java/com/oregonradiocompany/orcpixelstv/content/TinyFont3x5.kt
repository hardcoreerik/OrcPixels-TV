package com.oregonradiocompany.orcpixelstv.content

/**
 * The OrcPixels 3x5 pixel font (orcpixels/tinyfont.py), glyph for glyph, so TV cards match the PC's.
 * Generated from tinyfont.py; narrow glyphs are drawn one column to the left and advance 2 px.
 */
object TinyFont3x5 {
    const val GLYPH_W = 3
    const val GLYPH_H = 5
    const val ADVANCE = 4

    private val NARROW = mapOf('.' to 2, ':' to 2, ' ' to 2, '!' to 2, '\'' to 2)

    private val GLYPHS: Map<Char, String> = mapOf(
        '0' to "111101101101111",
        '1' to "010110010010111",
        '2' to "111001111100111",
        '3' to "111001111001111",
        '4' to "101101111001001",
        '5' to "111100111001111",
        '6' to "111100111101111",
        '7' to "111001010010010",
        '8' to "111101111101111",
        '9' to "111101111001111",
        'A' to "010101111101101",
        'B' to "110101110101110",
        'C' to "011100100100011",
        'D' to "110101101101110",
        'E' to "111100110100111",
        'F' to "111100110100100",
        'G' to "011100101101011",
        'H' to "101101111101101",
        'I' to "111010010010111",
        'J' to "001001001101010",
        'K' to "101101110101101",
        'L' to "100100100100111",
        'M' to "101111111101101",
        'N' to "110101101101101",
        'O' to "010101101101010",
        'P' to "110101110100100",
        'Q' to "010101101110011",
        'R' to "110101110101101",
        'S' to "011100010001110",
        'T' to "111010010010010",
        'U' to "101101101101111",
        'V' to "101101101101010",
        'W' to "101101111111101",
        'X' to "101101010101101",
        'Y' to "101101010010010",
        'Z' to "111001010100111",
        '.' to "000000000000010",
        '-' to "000000111000000",
        ':' to "000010000010000",
        '/' to "001001010100100",
        '+' to "000010111010000",
        ' ' to "000000000000000",
        '?' to "111001011000010",
        '%' to "101001010100101",
        '!' to "010010010000010",
        ',' to "000000000010100",
        '\'' to "010010000000000",
        '<' to "001010100010001",
        '>' to "100010001010100",
        '(' to "010100100100010",
        ')' to "010001001001010",
        '*' to "000101010101000",
        '#' to "101111101111101",
        '=' to "000111000111000",
        '&' to "010101010101011",
        '_' to "000000000000111",
        '\u00b0' to "010101010000000",
    )

    private fun upper(text: String): String = text.uppercase()

    fun advance(ch: Char): Int = NARROW[ch] ?: ADVANCE

    fun textWidth(text: String): Int {
        var w = 0
        for (ch in upper(text)) w += advance(ch)
        return maxOf(0, w - 1)
    }

    /** Draws text with its top-left at (x, y); returns x after the last glyph (tinyfont.draw_text). */
    fun draw(img: RgbImage, x0: Int, y: Int, text: String, color: Int): Int {
        var x = x0
        for (ch in upper(text)) {
            val g = GLYPHS[ch] ?: GLYPHS.getValue('?')
            val narrow = ch in NARROW
            for (r in 0 until GLYPH_H) {
                for (c in 0 until GLYPH_W) {
                    if (g[r * 3 + c] == '1') {
                        img.set(x + (if (narrow) c - 1 else c), y + r, color)
                    }
                }
            }
            x += advance(ch)
        }
        return x
    }

    /** tv_presets._wrap_3x5: greedy word wrap, over-long words cut to fit. */
    fun wrap(text: String, maxPx: Int, maxLines: Int = 2): List<String> {
        val words = upper(text).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = ArrayList<String>()
        var cur = ""
        for (w in words) {
            val cand = "$cur $w".trim()
            if (textWidth(cand) <= maxPx) {
                cur = cand
                continue
            }
            if (cur.isNotEmpty()) lines.add(cur)
            cur = w
            while (cur.isNotEmpty() && textWidth(cur) > maxPx) cur = cur.dropLast(1)
            if (lines.size >= maxLines) break
        }
        if (cur.isNotEmpty() && lines.size < maxLines) lines.add(cur)
        return lines.take(maxLines)
    }
}
