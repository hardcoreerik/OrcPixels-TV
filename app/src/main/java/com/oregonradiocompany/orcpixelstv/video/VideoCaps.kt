package com.oregonradiocompany.orcpixelstv.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import org.json.JSONArray
import org.json.JSONObject

/** What full screen video this TV can show (caps.video in /api/info and the WS status). */
object VideoCaps {
    const val PROTOCOL = 1

    data class Decoder(val name: String, val maxW: Int, val maxH: Int)

    @Volatile
    private var cachedH264: Decoder? = null

    @Volatile
    private var cachedHevc: Decoder? = null

    @Volatile
    private var probed = false

    fun isSoftware(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.") || n.contains("ffmpeg")
    }

    @Synchronized
    private fun ensureProbed() {
        if (probed) return
        probed = true
        cachedH264 = probe("video/avc")
        cachedHevc = probe("video/hevc")
    }

    private fun probe(mime: String): Decoder? = try {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            .filter { !it.name.lowercase().endsWith(".secure") }
            .sortedBy { if (isSoftware(it.name)) 1 else 0 }
        var best: Decoder? = null
        for (info in infos) {
            val vc = try {
                info.getCapabilitiesForType(mime).videoCapabilities
            } catch (_: Exception) {
                null
            } ?: continue
            for ((w, h) in listOf(3840 to 2160, 1920 to 1080, 1280 to 720)) {
                if (fits(vc, w, h)) {
                    best = Decoder(info.name, w, h)
                    break
                }
            }
            if (best != null) break
        }
        best
    } catch (_: Exception) {
        null
    }

    /** Best H.264 decoder: hardware first, not secure, largest 60 fps size up to 3840x2160. */
    fun h264(): Decoder? {
        ensureProbed()
        return cachedH264
    }

    /** Best HEVC decoder: hardware first, not secure, largest 60 fps size up to 3840x2160. */
    fun hevc(): Decoder? {
        ensureProbed()
        return cachedHevc
    }

    fun decoderFor(codec: String): Decoder? = when (codec.lowercase()) {
        "hevc" -> hevc()
        "h264" -> h264()
        else -> null
    }

    private fun fits(vc: MediaCodecInfo.VideoCapabilities, w: Int, h: Int): Boolean = try {
        vc.isSizeSupported(w, h) && (vc.areSizeAndRateSupported(w, h, 60.0) || vc.areSizeAndRateSupported(w, h, 50.0))
    } catch (_: Exception) {
        false
    }

    fun json(): JSONObject {
        val h265 = hevc()
        val avc = h264()
        val codecs = ArrayList<String>()
        val codecCaps = JSONObject()
        if (h265 != null) {
            codecs.add("hevc")
            codecCaps.put("hevc", JSONObject().apply {
                put("max_w", h265.maxW)
                put("max_h", h265.maxH)
                put("decoder", h265.name)
            })
        }
        if (avc != null) {
            codecs.add("h264")
            codecCaps.put("h264", JSONObject().apply {
                put("max_w", avc.maxW)
                put("max_h", avc.maxH)
                put("decoder", avc.name)
            })
        }
        codecs.add("mjpeg")                         // BitmapFactory, always there
        val bestW = maxOf(h265?.maxW ?: 0, avc?.maxW ?: 0).takeIf { it > 0 } ?: 1280
        val bestH = maxOf(h265?.maxH ?: 0, avc?.maxH ?: 0).takeIf { it > 0 } ?: 720
        val bestDec = (h265 ?: avc)?.name ?: "bitmap"
        return JSONObject().apply {
            put("protocol", PROTOCOL)
            put("codecs", JSONArray(codecs))
            put("max_w", bestW)
            put("max_h", bestH)
            put("max_fps", 60)
            put("decoder", bestDec)
            put("codec_caps", codecCaps)
        }
    }
}
