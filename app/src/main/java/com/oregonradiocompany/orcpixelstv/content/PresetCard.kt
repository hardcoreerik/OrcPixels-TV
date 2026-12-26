package com.oregonradiocompany.orcpixelstv.content

/**
 * Kotlin port of orcpixels/tv_presets.compose_tv_card: a 16:9 TV card pairing a preset's 64x64 hero with its
 * 64x16 banner, title and family. Pixel-for-pixel equal to the PC for 128x72, 160x90 and 192x108 (golden test).
 * Other sizes show the 64x64 hero centred, like the PC's fit().
 */
object PresetCard {
    val BG = RgbImage.rgb(4, 5, 7)
    private val DEFAULT_ACCENT = RgbImage.rgb(40, 210, 90)
    private val TITLE = RgbImage.rgb(235, 244, 255)
    private val TRACK = RgbImage.rgb(18, 22, 28)

    fun isCardSize(w: Int, h: Int): Boolean = (w == 128 && h == 72) || (w == 160 && h == 90) || (w == 192 && h == 108)

    /** tv_presets._accent_color: brightest + most saturated pixel of the hero, first one wins ties. */
    fun accent(hero: OpxClip, frame: Int): Int {
        var best = DEFAULT_ACCENT
        var bestScore = 40
        for (y in 0 until hero.height) for (x in 0 until hero.width) {
            val c = hero.pixel(frame, x, y)
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val mx = maxOf(r, g, b)
            val score = mx + (mx - minOf(r, g, b))
            if (mx > 60 && score > bestScore) {
                bestScore = score
                best = c
            }
        }
        return best
    }

    private fun dim(c: Int, f: Double): Int = RgbImage.rgb(
        (((c shr 16) and 0xFF) * f).toInt(),
        (((c shr 8) and 0xFF) * f).toInt(),
        ((c and 0xFF) * f).toInt(),
    )

    fun compose(
        hero: OpxClip,
        heroFrame: Int,
        banner: OpxClip?,
        bannerFrame: Int,
        title: String,
        subtitle: String,
        w: Int,
        h: Int,
        progress: Float,
    ): ByteArray {
        val img = RgbImage(w, h, BG)
        val accent = accent(hero, heroFrame)
        val border = dim(accent, 0.35)
        val prog = progress.toDouble().coerceIn(0.05, 1.0)
        val sub = subtitle.uppercase()
        val bannerClip = banner ?: hero
        val bFrame = if (banner == null) heroFrame else bannerFrame
        when {
            w == 160 && h == 90 -> {
                img.outlineRect(7, 12, 72, 77, border)
                img.paste(hero, heroFrame, 8, 13)
                TinyFont3x5.wrap(title, 76, 2).forEachIndexed { li, ln -> TinyFont3x5.draw(img, 78, 14 + li * 7, ln, TITLE) }
                TinyFont3x5.draw(img, 78, 30, sub.take(18), accent)
                img.outlineRect(83, 39, 148, 56, border)
                pasteBanner(img, bannerClip, bFrame, 84, 40, 1)
                val barW = maxOf(8, (70 * prog).toInt())
                img.fillRect(78, 66, 148, 67, TRACK)
                img.fillRect(78, 66, 78 + barW, 67, accent)
            }
            w == 128 && h == 72 -> {
                img.paste(hero, heroFrame, 0, 4)
                TinyFont3x5.wrap(title, 60, 2).forEachIndexed { li, ln -> TinyFont3x5.draw(img, 66, 6 + li * 7, ln, TITLE) }
                pasteBanner(img, bannerClip, bFrame, 64, 28, 1)
                TinyFont3x5.draw(img, 66, 52, sub.take(14), accent)
                img.fillRect(66, 61, 124, 62, TRACK)
                img.fillRect(66, 61, 66 + (58 * prog).toInt(), 62, accent)
            }
            w == 192 && h == 108 -> {
                img.outlineRect(11, 5, 76, 70, border)
                img.paste(hero, heroFrame, 12, 6)
                TinyFont3x5.wrap(title, 96, 2).forEachIndexed { li, ln -> TinyFont3x5.draw(img, 86, 10 + li * 7, ln, TITLE) }
                TinyFont3x5.draw(img, 86, 28, sub.take(22), accent)
                img.fillRect(86, 46, 180, 48, TRACK)
                img.fillRect(86, 46, 86 + (94 * prog).toInt(), 48, accent)
                img.outlineRect(31, 73, 160, 106, border)
                pasteBanner(img, bannerClip, bFrame, 32, 74, 2)
            }
            else -> {
                val full = RgbImage(w, h)
                full.paste(hero, heroFrame, (w - hero.width) / 2, (h - hero.height) / 2)
                return full.rgb
            }
        }
        return img.rgb
    }

    /** The banner is 64x16; a missing banner falls back to the hero squeezed like fit() would (top rows). */
    private fun pasteBanner(img: RgbImage, clip: OpxClip, frame: Int, x: Int, y: Int, scale: Int) {
        if (clip.width == 64 && clip.height == 16) {
            img.paste(clip, frame, x, y, scale)
            return
        }
        // fit(64x64 -> 64x16): box downscale by 4 into 16x16, centred
        val small = RgbImage.fitDown(clip.rgb(frame), clip.width, clip.height, 64, 16)
        for (yy in 0 until 16) for (xx in 0 until 64) {
            val i = (yy * 64 + xx) * 3
            val c = RgbImage.rgb(small[i].toInt(), small[i + 1].toInt(), small[i + 2].toInt())
            for (sy in 0 until scale) for (sx in 0 until scale) img.set(x + xx * scale + sx, y + yy * scale + sy, c)
        }
    }
}
