package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.content.AssetSource
import com.oregonradiocompany.orcpixelstv.content.ContentLibrary
import com.oregonradiocompany.orcpixelstv.content.OpxClip
import com.oregonradiocompany.orcpixelstv.content.PresetCard
import com.oregonradiocompany.orcpixelstv.content.TinyFont3x5
import com.oregonradiocompany.orcpixelstv.feeds.Backoff
import com.oregonradiocompany.orcpixelstv.feeds.Feed
import com.oregonradiocompany.orcpixelstv.feeds.FeedHealth
import com.oregonradiocompany.orcpixelstv.feeds.FeedPolicy
import com.oregonradiocompany.orcpixelstv.feeds.FeedScheduler
import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.rotation.Playlist
import com.oregonradiocompany.orcpixelstv.rotation.PlaylistItem
import com.oregonradiocompany.orcpixelstv.rotation.Rotation
import com.oregonradiocompany.orcpixelstv.screens.ScreenInfo
import com.oregonradiocompany.orcpixelstv.screens.ScreenRegistry
import com.oregonradiocompany.orcpixelstv.setup.PinCheck
import com.oregonradiocompany.orcpixelstv.setup.SetupApi
import com.oregonradiocompany.orcpixelstv.setup.SetupSessions
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import kotlin.random.Random

/** Bundled assets on disk (unit tests run in the app module or the repo root). */
object TestAssets : AssetSource {
    private val root: File = listOf(File("src/main/assets/standalone"), File("app/src/main/assets/standalone"))
        .firstOrNull { it.isDirectory } ?: File("src/main/assets/standalone")

    override fun read(path: String): ByteArray? = File(root, path).takeIf { it.isFile }?.readBytes()

    fun golden(name: String): ByteArray = listOf(File("src/test/resources/golden/$name"), File("app/src/test/resources/golden/$name"))
        .first { it.isFile }.readBytes()

    val library by lazy { ContentLibrary(this) }
    val registry by lazy { ScreenRegistry(library) }
}

class StandaloneP0Tests {

    // ---------------------------------------------------------------- OPXA

    private fun opxa(w: Int, h: Int, durs: IntArray, palette: ByteArray?, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        out.write("OPXA".toByteArray()); out.write(1); u16(w); u16(h); u16(durs.size)
        durs.forEach { u16(it) }
        u16(if (palette == null) 0 else palette.size / 3)
        if (palette != null) out.write(palette)
        val d = Deflater(9); d.setInput(payload); d.finish()
        val buf = ByteArray(payload.size + 64); val n = d.deflate(buf); d.end()
        out.write(buf, 0, n)
        return out.toByteArray()
    }

    @Test
    fun opxaPaletteAndRawDecodeAndTime() {
        val pal = byteArrayOf(0, 0, 0, 255.toByte(), 0, 0)
        val idx = byteArrayOf(0, 1, 1, 0, /* frame 2 */ 1, 1, 0, 0)
        val c = OpxClip.decode(opxa(2, 2, intArrayOf(100, 50), pal, idx))
        assertEquals(2, c.frameCount)
        assertEquals(150L, c.loopMs)
        assertEquals(0xFF0000, c.pixel(0, 1, 0))
        assertEquals(0, c.pixel(1, 0, 1))
        assertEquals(0 to 100L, c.frameAt(0))
        assertEquals(1 to 50L, c.frameAt(100))
        assertEquals(0 to 100L, c.frameAt(150))          // wraps exactly at the loop length
        assertEquals(1 to 1L, c.frameAt(150L * 1000 + 149))
        val raw = ByteArray(2 * 1 * 3) { (it * 40).toByte() }
        val r = OpxClip.decode(opxa(2, 1, intArrayOf(80), null, raw))
        assertArrayEquals(raw, r.rgb(0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun opxaRejectsPaletteIndexOutOfRange() {
        OpxClip.decode(opxa(1, 1, intArrayOf(100), byteArrayOf(1, 2, 3), byteArrayOf(5)))
    }

    // ---------------------------------------------------------------- bundled content

    @Test
    fun bundledContentIsCompleteAndDecodes() {
        val lib = TestAssets.library
        assertEquals(106, lib.presets.size)
        assertEquals(20, lib.loops.size)
        assertEquals(16, lib.loops.count { it.kind == "tv_native" })
        assertEquals(4, lib.loops.count { it.kind == "scene" })
        for (p in lib.presets) {
            val hero = lib.presetClip(p.id, "64x64")
            val banner = lib.presetClip(p.id, "64x16")
            assertNotNull(p.id, hero); assertNotNull(p.id, banner)
            assertEquals(64, hero!!.width); assertEquals(64, hero.height)
            assertEquals(64, banner!!.width); assertEquals(16, banner.height)
        }
        for (l in lib.loops) {
            assertEquals(l.id, listOf("128x72", "160x90", "192x108"), l.sizes)
            for (s in l.sizes) {
                val (w, h) = ContentLibrary.parseSize(s)!!
                val c = lib.loopClip(l.id, w, h)
                assertNotNull("${l.id} $s", c)
                assertEquals(w, c!!.width); assertEquals(h, c.height)
            }
        }
    }

    /** Ids that appear in an index.json (presets or loops). */
    private fun bundledIds(indexJson: String): Set<String> {
        val o = org.json.JSONObject(indexJson); val out = HashSet<String>()
        for (key in listOf("presets", "loops")) {
            val a = o.optJSONArray(key) ?: continue
            for (i in 0 until a.length()) out += a.getJSONObject(i).getString("id")
        }
        return out
    }

    /** Optional local exclusion list (gitignored, see tools/build_standalone_assets.py). */
    private fun localExcludes(): Set<String> {
        val f = listOf("../tools/excluded_presets.local.json", "tools/excluded_presets.local.json")
            .map { java.io.File(it) }.firstOrNull { it.isFile } ?: return emptySet()
        val t = f.readText().trim()
        return if (t.startsWith("[")) org.json.JSONArray(t).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        else org.json.JSONObject(t).keys().asSequence().toSet()
    }

    @Test
    fun exclusionCheckCatchesAFakePrivateId() {
        val fake = """{"schema":1,"presets":[{"id":"p_amb_plasma"},{"id":"p_fake_private"}],"loops":[]}"""
        val leaked = setOf("p_fake_private", "p_other_fake") intersect bundledIds(fake)
        assertEquals(setOf("p_fake_private"), leaked)
    }

    @Test
    fun excludedPresetsAreNotBundled() {
        val raw = String(TestAssets.read("index.json")!!, Charsets.UTF_8)
        val ids = bundledIds(raw)
        assertTrue(ids.size > 100)
        for (bad in localExcludes()) assertFalse(bad, bad in ids)
        val idx = raw.lowercase()
        for (word in listOf("@gmail", "@theorc", "192.168.", "c:\\users")) assertFalse(word, word in idx)
    }

    @Test
    fun presetCardMatchesPcComposerPixelForPixel() {
        val lib = TestAssets.library
        for (id in listOf("p_orco_marquee", "orcsdr_style10", "p_amb_plasma")) {
            val info = lib.preset(id)!!
            val hero = lib.presetClip(id, "64x64")!!
            val banner = lib.presetClip(id, "64x16")!!
            for ((w, h) in listOf(128 to 72, 160 to 90, 192 to 108)) {
                val got = PresetCard.compose(hero, 1 % hero.frameCount, banner, 1 % banner.frameCount, info.title, info.family, w, h, 0.5f)
                val want = TestAssets.golden("card_${id}_${w}x${h}.rgb")
                assertEquals(want.size, got.size)
                var diff = 0
                for (i in want.indices) if (want[i] != got[i]) diff++
                assertEquals("$id ${w}x$h differing bytes", 0, diff)
            }
        }
    }

    @Test
    fun tinyFontWrapMatchesPc() {
        assertEquals(listOf("OREGON RADIO CO", "MARQUEE"), TinyFont3x5.wrap("OREGON RADIO CO marquee", 60, 2))
        assertEquals(11, TinyFont3x5.textWidth("ABC"))
        assertEquals(9, TinyFont3x5.textWidth("A.B"))
    }

    // ---------------------------------------------------------------- playlist + rotation

    private val known = { id: String -> TestAssets.registry.has(id) }

    @Test
    fun defaultPlaylistOnlyUsesBundledScreens() {
        for (it in Playlist.DEFAULT.items) assertTrue(it.screen, TestAssets.registry.has(it.screen))
        assertTrue(Playlist.DEFAULT.items.any { it.screen.startsWith("live:") })
        assertTrue(Playlist.DEFAULT.items.any { it.screen.startsWith("loop:") })
        assertTrue(Playlist.DEFAULT.items.any { it.screen.startsWith("preset:") })
    }

    @Test
    fun playlistParseValidatesAndRoundTrips() {
        val raw = """{"schema":1,"shuffle":true,"default_seconds":40,"items":[
            {"screen":"live:clock","seconds":2},{"screen":"loop:tv_16x9_aurora"},{"screen":"preset:nope_missing"},
            {"screen":"../etc"},"preset:p_orco_marquee",{"screen":"loop:tv_16x9_plasma","seconds":99999}]}"""
        val p = Playlist.parse(raw, known)
        assertNull(p.error)
        assertEquals(listOf("live:clock", "loop:tv_16x9_aurora", "preset:p_orco_marquee", "loop:tv_16x9_plasma"), p.playlist.items.map { it.screen })
        assertEquals(listOf(5, 40, 40, 3600), p.playlist.items.map { it.seconds })
        assertEquals(listOf("preset:nope_missing", "../etc"), p.dropped)
        assertTrue(p.playlist.shuffle)
        val again = Playlist.parse(p.playlist.toJson().toString(), known)
        assertEquals(p.playlist, again.playlist)
        assertEquals("invalid JSON", Playlist.parse("{nope", known).error)
        assertEquals("no playable screens", Playlist.parse("""{"items":["preset:zzz_missing"]}""", known).error)
        assertEquals(Playlist.DEFAULT.items, Playlist.load(null, known).items)
    }

    @Test
    fun rotationAdvancesByItemTime() {
        val p = Playlist(listOf(PlaylistItem("live:clock", 10), PlaylistItem("live:weather", 20), PlaylistItem("live:iss", 5)))
        val r = Rotation(p, 0L)
        assertEquals("live:clock", r.current(0).item.screen)
        assertEquals(0.5f, r.current(5_000).fraction, 1e-6f)
        assertEquals("live:weather", r.current(10_000).item.screen)
        assertEquals("live:iss", r.current(30_000).item.screen)
        assertEquals("live:clock", r.current(35_000).item.screen)
        r.step(-1, 36_000)
        assertEquals("live:iss", r.current(36_000).item.screen)
        assertTrue(r.jumpTo("live:weather", 37_000))
        assertEquals("live:weather", r.current(37_000).item.screen)
        assertFalse(r.jumpTo("live:github", 37_000))
        r.setPaused(true, 38_000)
        assertEquals("live:weather", r.current(500_000).item.screen)   // paused holds the screen
        r.setPaused(false, 500_000)
        assertEquals("live:weather", r.current(500_000 + 18_000).item.screen)
        assertEquals("live:iss", r.current(500_000 + 19_000).item.screen)
    }

    @Test
    fun shufflePlaysEveryItemOncePerCycleWithoutBackToBackRepeats() {
        val items = (0 until 7).map { PlaylistItem(Playlist.DEFAULT.items[it].screen, 10) }
        val r = Rotation(Playlist(items, shuffle = true), 0L, Random(42))
        val seen = ArrayList<String>()
        for (k in 0 until 70) seen.add(r.current(k * 10_000L).item.screen)
        for (c in 0 until 10) assertEquals(items.map { it.screen }.toSet(), seen.subList(c * 7, c * 7 + 7).toSet())
        for (k in 1 until seen.size) assertTrue("repeat at $k", seen[k] != seen[k - 1])
    }

    // ---------------------------------------------------------------- feeds

    private class FakeFeed(id: String, var next: String?, policy: FeedPolicy = FeedPolicy(pollMs = 60_000L)) : Feed<String>(id, policy) {
        var calls = 0
        var on = true
        override fun enabled(settings: SyncedSettings) = on
        override fun fetch(settings: SyncedSettings, nowMs: Long): String? { calls++; return next }
    }

    @Test
    fun feedTimingBackoffAndStaleness() {
        val f = FakeFeed("x", "v1")
        val s = FeedScheduler(listOf(f)) { 0.5 }
        val st = SyncedSettings()
        assertEquals(FeedHealth.NEVER, f.health(0))
        assertEquals(listOf("x"), s.tick(0, setOf("x"), st))
        assertEquals(FeedHealth.FRESH, f.health(1_000))
        assertEquals(emptyList<String>(), s.tick(59_000, setOf("x"), st))      // not due yet
        f.next = null
        s.tick(60_000, setOf("x"), st)                                          // fails: retry in 15 s
        assertEquals(60_000L + 15_000L, f.nextDueMs)
        s.tick(75_000, setOf("x"), st)                                          // fails again: 30 s
        assertEquals(75_000L + 30_000L, f.nextDueMs)
        assertEquals(FeedHealth.FRESH, f.health(150_000))
        assertEquals(FeedHealth.FAILING, f.health(200_000))                     // older than 3 polls + errors
        assertEquals("v1", f.current(200_000))
        assertNull(f.current(60_000L * 12 + 1))                                 // past maxStale: hidden
        assertEquals(30 * 60_000L, Backoff.delayMs(30, f.policy, 1.0))          // capped
    }

    @Test
    fun schedulerOnlyRunsWantedEnabledFeedsAndResetsOnSettingsChange() {
        val a = FakeFeed("a", "x"); val b = FakeFeed("b", "y"); b.on = false
        val s = FeedScheduler(listOf(a, b)) { 0.0 }
        s.tick(0, setOf("a", "b"), SyncedSettings())
        assertEquals(1, a.calls); assertEquals(0, b.calls)
        s.tick(1_000, setOf("b"), SyncedSettings())
        assertEquals(1, a.calls)
        s.tick(2_000, setOf("a"), SyncedSettings(weatherCity = "Bend"))          // settings changed
        assertEquals(2, a.calls)
    }

    // ---------------------------------------------------------------- setup API

    private class FakeHost : SetupApi.Host {
        var pin = "123456"
        var saved: Playlist? = null
        var mode = "standalone"
        override fun checkPin(pin: String, nowMs: Long) = if (pin == this.pin) PinCheck.OK else PinCheck.BAD
        override fun isPcToken(token: String?) = token == "pc-token"
        override fun catalog() = listOf(ScreenInfo("live:clock", "Clock Wall", "live", "Live"))
        override fun isKnownScreen(id: String) = id == "live:clock" || id == "loop:tv_16x9_aurora"
        override fun playlist() = saved ?: Playlist(listOf(PlaylistItem("live:clock", 20)))
        override fun savePlaylist(p: Playlist) { saved = p }
        override fun mode() = mode
        override fun setMode(mode: String): Boolean = (mode == "standalone" || mode == "lan").also { if (it) this.mode = mode }
        override fun rotationCommand(action: String, screen: String?) = action in setOf("next", "prev", "pause", "resume")
        override fun status() = JSONObject().put("version", "0.5.0")
        override fun secretSlots() = emptyList<Pair<String, Boolean>>()
    }

    @Test
    fun setupPageNeedsPinOrPcTokenAndValidates() {
        val host = FakeHost()
        val api = SetupApi(host)
        val page = api.handle("GET", "/setup", emptyMap(), "", 0)
        assertEquals(200, page.code)
        assertTrue(page.contentType.startsWith("text/html"))
        assertEquals(401, api.handle("GET", "/api/setup/state", emptyMap(), "", 0).code)
        assertEquals(403, api.handle("POST", "/api/setup/login", emptyMap(), """{"pin":"000000"}""", 0).code)
        val login = api.handle("POST", "/api/setup/login", emptyMap(), """{"pin":"123456"}""", 0)
        assertEquals(200, login.code)
        val tok = JSONObject(String(login.body)).getString("token")
        val auth = mapOf("authorization" to "Bearer $tok")
        val state = JSONObject(String(api.handle("GET", "/api/setup/state", auth, "", 1).body))
        assertEquals("standalone", state.getString("mode"))
        assertEquals(0, state.getJSONArray("secrets").length())
        assertEquals(200, api.handle("GET", "/api/setup/state", mapOf("authorization" to "Bearer pc-token"), "", 1).code)
        val bad = api.handle("POST", "/api/setup/playlist", auth, """{"items":["preset:zzz"]}""", 2)
        assertEquals(400, bad.code)
        assertNull(host.saved)
        val ok = api.handle("POST", "/api/setup/playlist", auth, """{"items":[{"screen":"loop:tv_16x9_aurora","seconds":30}]}""", 3)
        assertEquals(200, ok.code)
        assertEquals("loop:tv_16x9_aurora", host.saved!!.items.single().screen)
        assertEquals(400, api.handle("POST", "/api/setup/mode", auth, """{"mode":"cloud"}""", 4).code)
        assertEquals(200, api.handle("POST", "/api/setup/mode", auth, """{"mode":"lan"}""", 4).code)
        assertEquals("lan", host.mode)
        assertEquals(200, api.handle("POST", "/api/setup/logout", auth, "{}", 5).code)
        assertEquals(401, api.handle("GET", "/api/setup/state", auth, "", 6).code)
        assertFalse(SetupApi(host).handles("/api/info"))
    }

    @Test
    fun setupSessionsExpireAndAreCapped() {
        val s = SetupSessions(ttlMs = 1_000L, maxSessions = 2)
        val a = s.issue(0)
        assertTrue(s.verify(a, 999))
        assertFalse(s.verify(a, 1_000))
        val b = s.issue(2_000); val c = s.issue(2_001); val d = s.issue(2_002)
        assertFalse(s.verify(b, 2_003))                 // oldest dropped at the cap
        assertTrue(s.verify(c, 2_003)); assertTrue(s.verify(d, 2_003))
        assertFalse(s.verify("", 2_003)); assertFalse(s.verify(null, 2_003))
    }

    @Test
    fun setupPageHasNoExternalResources() {
        val html = com.oregonradiocompany.orcpixelstv.setup.SetupPage.HTML
        assertFalse(html.contains("http://") || html.contains("https://"))
        assertFalse(html.contains("innerHTML"))
    }

    // ---------------------------------------------------------------- registry

    @Test
    fun registryCountsAndIdsAreUnique() {
        val r = TestAssets.registry
        assertEquals(8, r.count("live"))
        assertEquals(16, r.count("tv_native"))
        assertEquals(4, r.count("scene"))
        assertEquals(106, r.count("preset"))
        val ids = r.catalog().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }
}
