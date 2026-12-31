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
    private var cached: Decoder? = null

    @Volatile
    private var probed = false

    fun isSoftware(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw.") || n.contains("ffmpeg")
    }

    /** Best H.264 decoder: hardware first, not secure, largest 60 fps size up to 1920x1080 (computed once). */
    @Synchronized
    fun h264(): Decoder? {
        if (probed) return cached
        probed = true
        cached = try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }
                .filter { !it.name.lowercase().endsWith(".secure") }
                .sortedBy { if (isSoftware(it.name)) 1 else 0 }
            var best: Decoder? = null
            for (info in infos) {
                val vc = try {
                    info.getCapabilitiesForType("video/avc").videoCapabilities
                } catch (_: Exception) {
                    null
                } ?: continue
                for ((w, h) in listOf(1920 to 1080, 1280 to 720)) {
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
        return cached
    }

    private fun fits(vc: MediaCodecInfo.VideoCapabilities, w: Int, h: Int): Boolean = try {
        vc.isSizeSupported(w, h) && (vc.areSizeAndRateSupported(w, h, 60.0) || vc.areSizeAndRateSupported(w, h, 50.0))
    } catch (_: Exception) {
        false
    }

    fun json(): JSONObject {
        val d = h264()
        val codecs = ArrayList<String>()
        if (d != null) codecs.add("h264")
        codecs.add("mjpeg")                         // BitmapFactory, always there
        return JSONObject().apply {
            put("protocol", PROTOCOL)
            put("codecs", JSONArray(codecs))
            put("max_w", d?.maxW ?: 1280)
            put("max_h", d?.maxH ?: 720)
            put("max_fps", 60)
            put("decoder", d?.name ?: "bitmap")
        }
    }
}
