package com.oregonradiocompany.orcpixelstv.screens

import com.oregonradiocompany.orcpixelstv.content.ContentLibrary
import com.oregonradiocompany.orcpixelstv.content.LoopInfo
import com.oregonradiocompany.orcpixelstv.content.PresetCard
import com.oregonradiocompany.orcpixelstv.content.PresetInfo
import com.oregonradiocompany.orcpixelstv.content.RgbImage
import com.oregonradiocompany.orcpixelstv.feeds.FeedHealth
import com.oregonradiocompany.orcpixelstv.feeds.StandaloneFeeds
import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.offline.FeedSnapshot
import com.oregonradiocompany.orcpixelstv.offline.StandaloneWallRenderer

/** What the setup page lists: id (live:/loop:/preset:), title, kind and a group heading. */
data class ScreenInfo(val id: String, val title: String, val kind: String, val group: String)

/** Everything a screen may use to draw one frame. */
class RenderCtx(
    val width: Int,
    val height: Int,
    val nowMs: Long,
    val elapsedMs: Long,
    val fraction: Float,
    val settings: SyncedSettings,
    val snapshot: FeedSnapshot,
    val health: Map<String, FeedHealth> = emptyMap(),
)

/** One rendered frame and how long until the screen wants to draw again. */
class ScreenFrame(val rgb: ByteArray, val nextMs: Long)

interface Screen {
    val info: ScreenInfo
    /** Feed ids this screen reads (the scheduler only polls feeds the playlist needs). */
    val feeds: Set<String>
    fun render(ctx: RenderCtx): ScreenFrame?
}

/** A pre-rendered TV loop (tv_16x9_* animations and adaptive scenes), played by wall-clock time. */
class LoopScreen(private val lib: ContentLibrary, loop: LoopInfo) : Screen {
    override val info = ScreenInfo("loop:${loop.id}", loop.title, loop.kind, if (loop.kind == "scene") "Scenes" else "Animations")
    override val feeds: Set<String> = emptySet()
    private val id = loop.id

    override fun render(ctx: RenderCtx): ScreenFrame? {
        val clip = lib.loopClip(id, ctx.width, ctx.height) ?: return null
        val (fi, left) = clip.frameAt(ctx.elapsedMs)
        val rgb = clip.rgb(fi)
        val out = when {
            clip.width == ctx.width && clip.height == ctx.height -> rgb
            clip.width >= ctx.width || clip.height >= ctx.height -> RgbImage.fitDown(rgb, clip.width, clip.height, ctx.width, ctx.height)
            else -> centre(rgb, clip.width, clip.height, ctx.width, ctx.height)
        }
        return ScreenFrame(out, left)
    }

    private fun centre(src: ByteArray, sw: Int, sh: Int, w: Int, h: Int): ByteArray {
        val img = RgbImage(w, h)
        val ox = (w - sw) / 2
        val oy = (h - sh) / 2
        for (y in 0 until sh) System.arraycopy(src, y * sw * 3, img.rgb, ((oy + y) * w + ox) * 3, sw * 3)
        return img.rgb
    }
}

/** A classic OrcPixels preset: the PC's 16:9 TV card (hero + banner + title), hero and banner each looping. */
class PresetScreen(private val lib: ContentLibrary, preset: PresetInfo) : Screen {
    override val info = ScreenInfo("preset:${preset.id}", preset.title, "preset", familyLabel(preset.family))
    override val feeds: Set<String> = emptySet()
    private val id = preset.id
    private val title = preset.title
    private val family = preset.family

    override fun render(ctx: RenderCtx): ScreenFrame? {
        val hero = lib.presetClip(id, "64x64") ?: return null
        val banner = lib.presetClip(id, "64x16")
        val (hf, hl) = hero.frameAt(ctx.elapsedMs)
        val (bf, bl) = banner?.frameAt(ctx.elapsedMs) ?: (0 to Long.MAX_VALUE)
        // The progress bar shows the time left on this screen, so it never jumps inside a loop.
        val rgb = PresetCard.compose(hero, hf, banner, bf, title, family, ctx.width, ctx.height, ctx.fraction)
        return ScreenFrame(rgb, minOf(hl, bl, 200L))
    }

    companion object {
        fun familyLabel(f: String): String = when (f) {
            "orc_co" -> "Oregon Radio Co"
            "orc" -> "Orc"
            "rf" -> "Radio"
            "rf_sig" -> "Signals"
            "proj" -> "Projects"
            "code" -> "Code"
            "hw" -> "Hardware"
            "amb" -> "Ambient"
            else -> "OrcPixels & OrcSDR"
        }
    }
}

/** The built-in live wall screens (clock, weather, solar, crypto, ISS, aurora, starfield, GitHub). */
class LiveScreen(private val feedId: String) : Screen {
    override val info = ScreenInfo("live:$feedId", SyncedSettings.feedTitle(feedId), "live", "Live")
    override val feeds: Set<String> = when (feedId) {
        "clock" -> setOf(StandaloneFeeds.WEATHER, StandaloneFeeds.SOLAR, StandaloneFeeds.CRYPTO)
        "weather" -> setOf(StandaloneFeeds.WEATHER)
        "solar" -> setOf(StandaloneFeeds.SOLAR)
        "crypto" -> setOf(StandaloneFeeds.CRYPTO)
        "iss" -> setOf(StandaloneFeeds.ISS)
        "github" -> setOf(StandaloneFeeds.GITHUB)
        else -> emptySet()
    }

    override fun render(ctx: RenderCtx): ScreenFrame {
        val rgb = StandaloneWallRenderer.render(
            width = ctx.width,
            height = ctx.height,
            nowMs = ctx.nowMs,
            feedId = feedId,
            settings = ctx.settings,
            snap = ctx.snapshot,
            rotateFraction = ctx.fraction,
        )
        if (feeds.any { ctx.health[it] == FeedHealth.STALE || ctx.health[it] == FeedHealth.FAILING }) {
            staleMark(rgb, ctx.width, ctx.height)
        }
        val next = if (StandaloneWallRenderer.isAnimatedFeed(feedId)) 66L else (1000L - ctx.nowMs % 1000L).coerceIn(50L, 1000L)
        return ScreenFrame(rgb, next)
    }

    /** 2x2 amber dot, bottom right above the progress bar: the data on screen is old. */
    private fun staleMark(rgb: ByteArray, w: Int, h: Int) {
        for (y in h - 6 until h - 4) for (x in w - 4 until w - 2) {
            if (x < 0 || y < 0) continue
            val i = (y * w + x) * 3
            rgb[i] = 255.toByte(); rgb[i + 1] = 170.toByte(); rgb[i + 2] = 0
        }
    }

    companion object {
        val IDS = listOf("clock", "weather", "solar", "crypto", "iss", "aurora", "starfield", "github")
    }
}

/** Every playable screen, by id. */
class ScreenRegistry(val library: ContentLibrary) {
    private val screens: LinkedHashMap<String, Screen> = LinkedHashMap()

    init {
        for (id in LiveScreen.IDS) add(LiveScreen(id))
        for (l in library.loops) add(LoopScreen(library, l))
        for (p in library.presets) add(PresetScreen(library, p))
    }

    private fun add(s: Screen) {
        screens[s.info.id] = s
    }

    fun get(id: String): Screen? = screens[id]
    fun has(id: String): Boolean = screens.containsKey(id)
    fun catalog(): List<ScreenInfo> = screens.values.map { it.info }
    fun count(kind: String): Int = screens.values.count { it.info.kind == kind }
    fun feedsFor(ids: Collection<String>): Set<String> = ids.flatMap { screens[it]?.feeds ?: emptySet() }.toSet()
}
