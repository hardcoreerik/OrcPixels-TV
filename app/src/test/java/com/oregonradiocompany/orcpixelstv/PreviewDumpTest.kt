package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.feeds.FeedHealth
import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.offline.CoinQuote
import com.oregonradiocompany.orcpixelstv.offline.CryptoData
import com.oregonradiocompany.orcpixelstv.offline.FeedSnapshot
import com.oregonradiocompany.orcpixelstv.offline.GithubData
import com.oregonradiocompany.orcpixelstv.offline.IssData
import com.oregonradiocompany.orcpixelstv.offline.SolarData
import com.oregonradiocompany.orcpixelstv.offline.WeatherData
import com.oregonradiocompany.orcpixelstv.rotation.Playlist
import com.oregonradiocompany.orcpixelstv.screens.RenderCtx
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Renders every screen and a short run of the default rotation with the real Kotlin code into
 * build/tv-previews (raw RGB + JSON manifest) for the preview contact sheets. Live screens use sample data.
 */
class PreviewDumpTest {
    private val w = 192
    private val h = 108
    private val now0 = ZonedDateTime.of(2026, 12, 26, 10, 10, 0, 0, ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()

    private fun sample(now: Long) = FeedSnapshot(
        weather = WeatherData("Portland", 47.0, "F", 52.0, 41.0, 6.0, "RAIN", listOf(44.0, 45.0, 47.0, 49.0, 52.0, 51.0, 49.0, 46.0, 44.0, 43.0, 42.0, 41.0), now),
        solar = SolarData(142, 2.33, "G0", "GOOD", now),
        crypto = CryptoData(listOf(CoinQuote("BTC", 97250.0, 1.8), CoinQuote("ETH", 3410.0, -0.6), CoinQuote("SOL", 188.4, 3.1)), now),
        iss = IssData(21.4, -97.2, 421.0, 27580.0, "DAYLIGHT", now),
        github = GithubData("demo", 12, 34, now),
    )

    private fun outDir(): File = File("build/tv-previews").also { it.mkdirs() }

    @Test
    fun dumpScreensAndRotation() {
        val reg = TestAssets.registry
        val settings = SyncedSettings(githubUser = "demo")
        val health = emptyMap<String, FeedHealth>()
        val dir = outDir()

        val manifest = JSONArray()
        FileOutputStream(File(dir, "screens.rgb")).use { out ->
            for (info in reg.catalog()) {
                val s = reg.get(info.id)!!
                val loopMs = reg.library.loop(info.id.removePrefix("loop:"))?.loopMs ?: 0
                val elapsed = if (loopMs > 0) loopMs / 3L else 1_500L
                val f = s.render(RenderCtx(w, h, now0, elapsed, 0.4f, settings, sample(now0), health))
                assertNotNull(info.id, f)
                assertEquals(w * h * 3, f!!.rgb.size)
                out.write(f.rgb)
                manifest.put(JSONObject().put("id", info.id).put("title", info.title).put("kind", info.kind).put("group", info.group))
            }
        }
        File(dir, "screens.json").writeText(JSONObject().put("w", w).put("h", h).put("screens", manifest).toString(1))

        // Default rotation, each screen compressed to 1.6 s, sampled every 100 ms.
        val frames = JSONArray()
        val per = 1_600L
        val step = 100L
        FileOutputStream(File(dir, "rotation.rgb")).use { out ->
            for (item in Playlist.DEFAULT.items) {
                val s = reg.get(item.screen)!!
                var t = 0L
                while (t < per) {
                    val now = now0 + frames.length() * step
                    val f = s.render(RenderCtx(w, h, now, t, t.toFloat() / per, settings, sample(now), health))!!
                    out.write(f.rgb)
                    frames.put(JSONObject().put("screen", item.screen).put("ms", step))
                    t += step
                }
            }
        }
        File(dir, "rotation.json").writeText(JSONObject().put("w", w).put("h", h).put("frames", frames).toString())
    }
}
