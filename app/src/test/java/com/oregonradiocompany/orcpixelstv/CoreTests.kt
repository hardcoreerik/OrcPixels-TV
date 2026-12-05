package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.net.FrameProtocol
import com.oregonradiocompany.orcpixelstv.offline.OfflineClockRenderer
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
}
