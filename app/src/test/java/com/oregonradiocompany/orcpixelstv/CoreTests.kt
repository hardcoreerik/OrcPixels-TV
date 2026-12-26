package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.net.FrameProtocol
import com.oregonradiocompany.orcpixelstv.offline.CoinQuote
import com.oregonradiocompany.orcpixelstv.offline.CryptoData
import com.oregonradiocompany.orcpixelstv.offline.FeedSnapshot
import com.oregonradiocompany.orcpixelstv.offline.GithubData
import com.oregonradiocompany.orcpixelstv.offline.IssData
import com.oregonradiocompany.orcpixelstv.offline.OfflineClockRenderer
import com.oregonradiocompany.orcpixelstv.offline.PixelCanvas
import com.oregonradiocompany.orcpixelstv.offline.SolarData
import com.oregonradiocompany.orcpixelstv.offline.StandaloneWallRenderer
import com.oregonradiocompany.orcpixelstv.offline.WeatherData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.zip.Deflater

class CoreTests {

    @Test
    fun decodeRawAndZlibOpFrames() {
        val w = 8
        val h = 4
        val rgb = ByteArray(w * h * 3) { (it % 251).toByte() }

        val rawPkt = ByteArray(FrameProtocol.HEADER_LEN + rgb.size)
        rawPkt[0] = 'O'.code.toByte()
        rawPkt[1] = 'P'.code.toByte()
        rawPkt[2] = FrameProtocol.TYPE_RAW_RGB24.toByte()
        rawPkt[3] = (w and 0xFF).toByte()
        rawPkt[4] = ((w ushr 8) and 0xFF).toByte()
        rawPkt[5] = (h and 0xFF).toByte()
        rawPkt[6] = ((h ushr 8) and 0xFF).toByte()
        System.arraycopy(rgb, 0, rawPkt, FrameProtocol.HEADER_LEN, rgb.size)

        val d1 = FrameProtocol.decodeOpFrame(rawPkt)
        assertEquals(w, d1.width)
        assertEquals(h, d1.height)
        assertArrayEquals(rgb, d1.rgb)

        val def = Deflater()
        def.setInput(rgb)
        def.finish()
        val comp = ByteArray(256)
        val clen = def.deflate(comp)
        def.end()

        val zPkt = ByteArray(FrameProtocol.HEADER_LEN + clen)
        System.arraycopy(rawPkt, 0, zPkt, 0, FrameProtocol.HEADER_LEN)
        zPkt[2] = FrameProtocol.TYPE_ZLIB_RGB24.toByte()
        System.arraycopy(comp, 0, zPkt, FrameProtocol.HEADER_LEN, clen)

        val d2 = FrameProtocol.decodeOpFrame(zPkt)
        assertArrayEquals(rgb, d2.rgb)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectZipBombFrame() {
        val w = 4
        val h = 4
        val huge = ByteArray(4096) { 7 }
        val def = Deflater()
        def.setInput(huge)
        def.finish()
        val comp = ByteArray(4096)
        val clen = def.deflate(comp)
        def.end()

        val pkt = ByteArray(FrameProtocol.HEADER_LEN + clen)
        pkt[0] = 'O'.code.toByte()
        pkt[1] = 'P'.code.toByte()
        pkt[2] = FrameProtocol.TYPE_ZLIB_RGB24.toByte()
        pkt[3] = w.toByte()
        pkt[5] = h.toByte()
        System.arraycopy(comp, 0, pkt, FrameProtocol.HEADER_LEN, clen)
        FrameProtocol.decodeOpFrame(pkt)
    }

    @Test
    fun rfc6455AcceptKeyVector() {
        // RFC 6455 Section 1.3 test vector
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            FrameProtocol.wsAcceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test
    fun wsMaskedFrameRoundTrip() {
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6)
        val mask = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val out = ByteArrayOutputStream()
        out.write(0x82) // FIN + binary
        out.write(0x80 or payload.size)
        out.write(mask)
        for (i in payload.indices) {
            out.write(payload[i].toInt() xor mask[i % 4].toInt())
        }
        val msg = FrameProtocol.readWsMessage(ByteArrayInputStream(out.toByteArray()))!!
        assertEquals(2, msg.opcode)
        assertArrayEquals(payload, msg.payload)
    }

    @Test
    fun privateLanAddressCheck() {
        assertTrue(FrameProtocol.isPrivateLanAddress(InetAddress.getByName("192.168.1.128")))
        assertTrue(FrameProtocol.isPrivateLanAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(FrameProtocol.isPrivateLanAddress(InetAddress.getByName("172.16.4.2")))
        assertTrue(FrameProtocol.isPrivateLanAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(FrameProtocol.isPrivateLanAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun offlineClockRendersAllPresets() {
        for (preset in LayoutPreset.entries) {
            val rgb = OfflineClockRenderer.render(
                width = preset.width,
                height = preset.height,
                nowMs = 1_760_000_000_000L,
                paired = false,
                localIp = "192.168.1.50",
                port = 18766,
                pin = "123456",
            )
            assertEquals(preset.width * preset.height * 3, rgb.size)
            assertTrue(rgb.any { it.toInt() != 0 })
        }
    }

    @Test
    fun syncedSettingsParsesValidClampsAndFallbacks() {
        val def = SyncedSettings.fromJson("not json at all")
        assertEquals(SyncedSettings.DEFAULT_FEEDS, def.feeds)
        assertEquals(25, def.rotateSeconds)

        val parsed = SyncedSettings.fromJson(
            """{"feeds":["clock","weather","invalid_feed"],"rotate_seconds":5,"weather_city":"Seattle","temp_unit":"c","clock_24h":true}"""
        )
        assertEquals(listOf("clock", "weather"), parsed.feeds)
        assertEquals(10, parsed.rotateSeconds)
        assertEquals("Seattle", parsed.weatherCity)
        assertEquals("C", parsed.tempUnit)
        assertTrue(parsed.clock24h)
    }

    @Test
    fun pixelCanvasBoundsSafe() {
        val c = PixelCanvas(16, 8)
        c.setPixel(-5, -2, 255, 0, 0)
        c.setPixel(99, 99, 0, 255, 0)
        c.fillRect(-2, -2, 6, 4, 10, 20, 30)
        c.drawLine(-3, -3, 20, 12, 255, 255, 255)
        c.drawSparkline(0, 0, 16, 8, listOf(10.0, 20.0, 15.0), 0, 200, 255)
        assertEquals(16 * 8 * 3, c.rgb.size)
        assertTrue(c.rgb.any { it.toInt() != 0 })
    }

    @Test
    fun standaloneWallRendersAllFeedsAndPresets() {
        val settings = SyncedSettings(githubUser = "octocat")
        val snap = FeedSnapshot(
            weather = WeatherData("Portland", 64.2, "F", 70.0, 48.0, 6.0, "CLEAR", listOf(55.0, 60.0, 64.0), 1L),
            solar = SolarData(152, 2.3, "G0", "GOOD", 1L),
            crypto = CryptoData(listOf(CoinQuote("BTC", 96500.0, 2.4)), 1L),
            iss = IssData(45.5, -122.6, 418.0, 27600.0, "DAYLIGHT", 1L),
            github = GithubData("octocat", 12, 340, 1L),
        )
        for (preset in LayoutPreset.entries) {
            for (feed in SyncedSettings.ALLOWED_FEEDS) {
                val rgb = StandaloneWallRenderer.render(
                    width = preset.width,
                    height = preset.height,
                    nowMs = 1_760_000_000_000L,
                    feedId = feed,
                    settings = settings,
                    snap = snap,
                    rotateFraction = 0.4f,
                )
                assertEquals(preset.width * preset.height * 3, rgb.size)
                assertTrue(rgb.any { it.toInt() != 0 })
            }
        }
    }

    @Test
    fun ledStylesAndAnimatedFeedsWork() {
        assertEquals(LedStyle.HUB75_SMD, LedStyle.fromId("hub75_smd"))
        assertEquals(6, LedStyle.entries.map { it.shaderMode }.distinct().size)

        val parsed = SyncedSettings.fromJson("""{"feeds":["aurora","starfield"]}""")
        assertEquals(listOf("aurora", "starfield"), parsed.feeds)

        val f1 = StandaloneWallRenderer.render(160, 90, 1_000L, "aurora", parsed, FeedSnapshot())
        val f2 = StandaloneWallRenderer.render(160, 90, 2_500L, "aurora", parsed, FeedSnapshot())
        assertFalse(f1.contentEquals(f2))

        val s1 = StandaloneWallRenderer.render(160, 90, 1_000L, "starfield", parsed, FeedSnapshot())
        val s2 = StandaloneWallRenderer.render(160, 90, 2_500L, "starfield", parsed, FeedSnapshot())
        assertFalse(s1.contentEquals(s2))
    }
}
