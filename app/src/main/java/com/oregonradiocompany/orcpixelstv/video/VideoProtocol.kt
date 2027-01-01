package com.oregonradiocompany.orcpixelstv.video

import org.json.JSONObject

/**
 * Full screen video from the PC (OrcPixels tv_video.py), on the same /ws as OP frames.
 *
 *   text   {"type":"video_start","session":n,"codec":"h264"|"mjpeg","width":w,"height":h,"fps":f}
 *   binary "OV" ver(1)=1 flags(1: bit0 keyframe, bit1 codec config inside) session(u16) seq(u32)
 *          pts_us(u64, PC wall clock of the visual moment) | payload        (little endian, 18 bytes)
 *          h264 payload = one Annex-B access unit; mjpeg payload = one JPEG
 *   text   {"type":"video_stop","session":n}
 *
 * Pure (no Android classes), so it is unit tested.
 */
object VideoProtocol {
    const val MAGIC_0: Byte = 0x4F // 'O'
    const val MAGIC_1: Byte = 0x56 // 'V'
    const val VERSION = 1
    const val HEADER_LEN = 18
    const val FLAG_KEY = 0x01
    const val FLAG_CONFIG = 0x02
    const val MAX_DIM_W = 3840
    const val MAX_DIM_H = 2176

    data class Session(val id: Int, val codec: String, val width: Int, val height: Int, val fps: Float) {
        val isH264: Boolean get() = codec == "h264"
        val isHevc: Boolean get() = codec == "hevc"
        val isMediaCodec: Boolean get() = isH264 || isHevc
        val mime: String get() = if (isHevc) "video/hevc" else "video/avc"
    }

    class Packet(
        val session: Int,
        val seq: Long,
        val key: Boolean,
        val config: Boolean,
        val ptsUs: Long,
        val data: ByteArray,
        val offset: Int,
        val length: Int,
        val rxNanos: Long,
    )

    fun isVideoPacket(b: ByteArray): Boolean = b.size >= HEADER_LEN && b[0] == MAGIC_0 && b[1] == MAGIC_1

    fun parsePacket(b: ByteArray, rxNanos: Long = 0L): Packet {
        require(isVideoPacket(b)) { "Not a video packet" }
        val ver = b[2].toInt() and 0xFF
        require(ver == VERSION) { "Unsupported video packet version " + ver }
        val flags = b[3].toInt() and 0xFF
        val session = u16(b, 4)
        val seq = u32(b, 6)
        val pts = u64(b, 10)
        return Packet(session, seq, flags and FLAG_KEY != 0, flags and FLAG_CONFIG != 0, pts, b, HEADER_LEN,
            b.size - HEADER_LEN, rxNanos)
    }

    /** video_start -> Session, or null if it is not something this app can show. */
    fun parseStart(obj: JSONObject): Session? {
        val codec = obj.optString("codec", "").lowercase()
        if (codec != "h264" && codec != "hevc" && codec != "mjpeg") return null
        val w = obj.optInt("width", 0)
        val h = obj.optInt("height", 0)
        if (w < 16 || h < 16 || w > MAX_DIM_W || h > MAX_DIM_H) return null
        val fps = obj.optDouble("fps", 60.0).toFloat().coerceIn(1f, 120f)
        return Session(obj.optInt("session", 0) and 0xFFFF, codec, w, h, fps)
    }

    /** NAL units in an Annex-B buffer: (nal type, index of its start code, end) triples. */
    fun nalUnits(b: ByteArray, off: Int, len: Int): List<IntArray> {
        val end = off + len
        val starts = ArrayList<Int>()      // index of the first byte after a start code
        val codeAt = ArrayList<Int>()      // index of the start code itself (00 00 01 or 00 00 00 01)
        var i = off
        while (i + 3 <= end) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) {
                codeAt.add(if (i > off && b[i - 1].toInt() == 0) i - 1 else i)
                starts.add(i + 3)
                i += 3
                continue
            }
            i++
        }
        val out = ArrayList<IntArray>(starts.size)
        for (k in starts.indices) {
            val s = starts[k]
            if (s >= end) continue
            val e = if (k + 1 < starts.size) codeAt[k + 1] else end
            out.add(intArrayOf(b[s].toInt() and 0x1F, codeAt[k], e))
        }
        return out
    }

    /** SPS and PPS (with start codes) from a keyframe access unit, for csd-0 / csd-1; null if missing. */
    fun codecConfig(b: ByteArray, off: Int, len: Int): Pair<ByteArray, ByteArray>? {
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (n in nalUnits(b, off, len)) {
            if (n[0] == 7 && sps == null) sps = b.copyOfRange(n[1], n[2])
            if (n[0] == 8 && pps == null) pps = b.copyOfRange(n[1], n[2])
        }
        return if (sps != null && pps != null) sps to pps else null
    }

    /** HEVC NAL units in an Annex-B buffer: (nal type 0..63, start code index, end) triples. */
    fun hevcNalUnits(b: ByteArray, off: Int, len: Int): List<IntArray> {
        val end = off + len
        val starts = ArrayList<Int>()
        val codeAt = ArrayList<Int>()
        var i = off
        while (i + 3 <= end) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) {
                codeAt.add(if (i > off && b[i - 1].toInt() == 0) i - 1 else i)
                starts.add(i + 3)
                i += 3
                continue
            }
            i++
        }
        val out = ArrayList<IntArray>(starts.size)
        for (k in starts.indices) {
            val s = starts[k]
            if (s >= end) continue
            val e = if (k + 1 < starts.size) codeAt[k + 1] else end
            out.add(intArrayOf((b[s].toInt() ushr 1) and 0x3F, codeAt[k], e))
        }
        return out
    }

    /** Concatenated VPS (optional) + SPS + PPS (with start codes) for HEVC MediaCodec csd-0; null if missing SPS/PPS. */
    fun hevcCodecConfig(b: ByteArray, off: Int, len: Int): ByteArray? {
        var vps: ByteArray? = null
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (n in hevcNalUnits(b, off, len)) {
            when (n[0]) {
                32 -> if (vps == null) vps = b.copyOfRange(n[1], n[2])
                33 -> if (sps == null) sps = b.copyOfRange(n[1], n[2])
                34 -> if (pps == null) pps = b.copyOfRange(n[1], n[2])
            }
        }
        if (sps == null || pps == null) return null
        val total = (vps?.size ?: 0) + sps.size + pps.size
        val out = ByteArray(total)
        var pos = 0
        if (vps != null) {
            System.arraycopy(vps, 0, out, pos, vps.size)
            pos += vps.size
        }
        System.arraycopy(sps, 0, out, pos, sps.size)
        pos += sps.size
        System.arraycopy(pps, 0, out, pos, pps.size)
        return out
    }

    private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Long = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)
    private fun u64(b: ByteArray, o: Int): Long = u32(b, o) or (u32(b, o + 4) shl 32)
}
