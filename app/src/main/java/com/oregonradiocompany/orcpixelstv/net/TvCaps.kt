package com.oregonradiocompany.orcpixelstv.net

import com.oregonradiocompany.orcpixelstv.model.RenderStyle
import com.oregonradiocompany.orcpixelstv.model.StatsSnapshot
import com.oregonradiocompany.orcpixelstv.model.TvUiState
import org.json.JSONArray
import org.json.JSONObject

/** Capability + status JSON (see tv-protocol.md). Pure, so it is unit tested. */
object TvCaps {
    /** [maxTexture] = GL_MAX_TEXTURE_SIZE once known (0 = not known yet; every GLES2 TV GPU has >= 2048). */
    fun caps(appVersion: String, maxTexture: Int = 0): JSONObject {
        val texCap = if (maxTexture > 0) maxTexture else Int.MAX_VALUE
        return JSONObject().apply {
            put("app_version", appVersion)
            put("max_frame_w", minOf(FrameProtocol.MAX_FRAME_W, texCap))
            put("max_frame_h", minOf(FrameProtocol.MAX_FRAME_H, texCap))
            put("max_pixels", FrameProtocol.MAX_PIXELS)
            put("max_ws_payload", FrameProtocol.MAX_WS_PAYLOAD)
            put("frame_types", JSONArray(listOf(FrameProtocol.TYPE_RAW_RGB24, FrameProtocol.TYPE_ZLIB_RGB24)))
            put("dot_shapes", JSONArray(listOf("square", "round")))
            put("gap", true)
            put("gap_range", JSONArray(listOf(RenderStyle.GAP_MIN.toDouble(), RenderStyle.GAP_MAX.toDouble())))
            put("unlit", true)
            put("render_style", true)
            put("status", true)
            put("stats_overlay", true)
            put("latest_wins", true)
            // Full screen video (OrcPixels "Full screen video" display style); older PCs ignore it.
            put("video", com.oregonradiocompany.orcpixelstv.video.VideoCaps.json())
        }
    }

    fun stats(s: StatsSnapshot): JSONObject = JSONObject().apply {
        put("in_fps", r1(s.inFps))
        put("decode_fps", r1(s.decodeFps))
        put("show_fps", r1(s.showFps))
        put("draw_fps", r1(s.drawFps))
        put("decode_ms", r1(s.decodeMs))
        put("kbps", r1(s.kbps))
        put("dropped_net", s.netDroppedTotal)
        put("dropped_render", s.glDroppedTotal)
        put("frame_w", s.w)
        put("frame_h", s.h)
        put("video_active", s.videoActive)
        if (s.videoActive || s.videoDecoder.isNotEmpty()) {
            put("video_codec", s.videoCodec)
            put("video_w", s.videoW)
            put("video_h", s.videoH)
            put("video_fps", r1(s.videoFps))
            put("video_kbps", r1(s.videoKbps))
            put("video_latency_ms", r1(s.videoLatencyMs))
            put("video_dropped", s.videoDropped)
            put("video_decoder", s.videoDecoder)
            if (s.videoError.isNotEmpty()) put("video_error", s.videoError)
        }
    }

    fun renderStyle(st: TvUiState): JSONObject = JSONObject().apply {
        put("led_style", st.ledStyle.id)
        put("dot", when (st.ledStyle.id) { "dot_round" -> "round"; "dot_square" -> "square"; else -> JSONObject.NULL })
        put("gap", r2(st.dotGap))
        put("unlit", r2(st.dotUnlit))
        put("logical_w", st.logicalW)
        put("logical_h", st.logicalH)
    }

    /** WS reply to {"type":"status"} (and to a render_style that asked for "ack":true). */
    fun status(appVersion: String, maxTexture: Int, st: TvUiState): JSONObject = JSONObject().apply {
        put("type", "status")
        put("version", appVersion)
        put("caps", caps(appVersion, maxTexture))
        put("render_style", renderStyle(st))
        put("stats", stats(st.stats))
        put("stats_overlay", st.statsOverlay)
        put("launch_on_boot", st.launchOnBoot)
    }

    private fun r1(v: Float): Double = Math.round(v * 10.0) / 10.0
    private fun r2(v: Float): Double = Math.round(v * 100.0) / 100.0
}
