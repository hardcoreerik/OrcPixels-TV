package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.video.VideoProtocol
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoProtocolTests {
    private fun header(flags: Int, session: Int, seq: Long, pts: Long): ByteArray {
        val b = ByteArray(18)
        b[0] = 'O'.code.toByte(); b[1] = 'V'.code.toByte(); b[2] = 1; b[3] = flags.toByte()
        b[4] = (session and 0xFF).toByte(); b[5] = (session shr 8).toByte()
        for (i in 0 until 4) b[6 + i] = ((seq shr (8 * i)) and 0xFF).toByte()
        for (i in 0 until 8) b[10 + i] = ((pts shr (8 * i)) and 0xFF).toByte()
        return b
    }

    @Test
    fun parsesPacketHeader() {
        val pts = 1_798_000_000_123_456L
        val payload = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
        val p = VideoProtocol.parsePacket(header(3, 0xBEEF, 4_000_000_001L, pts) + payload, 42L)
        assertTrue(p.key)
        assertTrue(p.config)
        assertEquals(0xBEEF, p.session)
        assertEquals(4_000_000_001L, p.seq)
        assertEquals(pts, p.ptsUs)
        assertEquals(18, p.offset)
        assertEquals(payload.size, p.length)
        assertEquals(42L, p.rxNanos)
    }

    @Test
    fun opFramesAreNotVideo() {
        val op = byteArrayOf(0x4F, 0x50, 2, 4, 0, 4, 0) + ByteArray(20)
        assertFalse(VideoProtocol.isVideoPacket(op))
        assertFalse(VideoProtocol.isVideoPacket(byteArrayOf(0x4F, 0x56)))
    }

    @Test
    fun startMessage() {
        val s = VideoProtocol.parseStart(JSONObject("""{"type":"video_start","session":7,"codec":"h264","width":1280,"height":720,"fps":60}"""))
        assertNotNull(s)
        assertEquals(7, s!!.id)
        assertTrue(s.isH264)
        assertEquals(1280, s.width)
        assertNull(VideoProtocol.parseStart(JSONObject("""{"codec":"vp9","width":1280,"height":720}""")))
        assertNull(VideoProtocol.parseStart(JSONObject("""{"codec":"hevc","width":7680,"height":4320}""")))
        val uhd = VideoProtocol.parseStart(JSONObject("""{"type":"video_start","session":9,"codec":"hevc","width":3840,"height":2160,"fps":60}"""))
        assertNotNull(uhd)
        assertTrue(uhd!!.isHevc)
        assertTrue(uhd.isMediaCodec)
        assertEquals("video/hevc", uhd.mime)
        assertNotNull(VideoProtocol.parseStart(JSONObject("""{"codec":"h264","width":3840,"height":2160}""")))
        assertEquals("mjpeg", VideoProtocol.parseStart(JSONObject("""{"codec":"mjpeg","width":640,"height":360}"""))!!.codec)
    }

    @Test
    fun splitsSpsPpsForCsd() {
        val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x1F)
        val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xEE.toByte(), 0x3C)
        val idr = byteArrayOf(0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte())
        val au = sps + pps + idr
        val nals = VideoProtocol.nalUnits(au, 0, au.size)
        assertEquals(listOf(7, 8, 5), nals.map { it[0] })
        val cfg = VideoProtocol.codecConfig(au, 0, au.size)
        assertNotNull(cfg)
        assertArrayEquals(sps, cfg!!.first)
        assertArrayEquals(pps, cfg.second)
        assertNull(VideoProtocol.codecConfig(idr, 0, idr.size))
    }

    @Test
    fun splitsHevcVpsSpsPpsForCsd() {
        val vps = byteArrayOf(0, 0, 0, 1, 0x40, 0x01, 0x0C) // nal type 32
        val sps = byteArrayOf(0, 0, 0, 1, 0x42, 0x01, 0x01) // nal type 33
        val pps = byteArrayOf(0, 0, 0, 1, 0x44, 0x01, 0xC0.toByte()) // nal type 34
        val idr = byteArrayOf(0, 0, 1, 0x26, 0x01, 0xAF.toByte()) // nal type 19
        val au = vps + sps + pps + idr
        val nals = VideoProtocol.hevcNalUnits(au, 0, au.size)
        assertEquals(listOf(32, 33, 34, 19), nals.map { it[0] })
        val csd = VideoProtocol.hevcCodecConfig(au, 0, au.size)
        assertNotNull(csd)
        assertArrayEquals(vps + sps + pps, csd)
        assertNull(VideoProtocol.hevcCodecConfig(idr, 0, idr.size))
    }
}
