package com.oregonradiocompany.orcpixelstv.rotation

import org.json.JSONArray
import org.json.JSONObject

data class PlaylistItem(val screen: String, val seconds: Int)

/**
 * The one rotation format, shared by the app, the screensaver, the setup page and (later) the PC:
 *   {"schema": 1, "shuffle": false, "default_seconds": 25,
 *    "items": [{"screen": "loop:tv_16x9_aurora", "seconds": 30}, {"screen": "live:clock"}]}
 * Screen ids: live:<feed>, loop:<id>, preset:<id>. Unknown screens are dropped when parsed against a catalog.
 */
data class Playlist(
    val items: List<PlaylistItem>,
    val shuffle: Boolean = false,
    val defaultSeconds: Int = DEFAULT_SECONDS,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", SCHEMA)
        put("shuffle", shuffle)
        put("default_seconds", defaultSeconds)
        put("items", JSONArray().apply {
            for (it in items) put(JSONObject().put("screen", it.screen).put("seconds", it.seconds))
        })
    }

    companion object {
        const val SCHEMA = 1
        const val MIN_SECONDS = 5
        const val MAX_SECONDS = 3600
        const val DEFAULT_SECONDS = 25
        const val MAX_ITEMS = 500
        private val ID = Regex("^(live|loop|preset):[a-z0-9_]{2,64}$")

        val DEFAULT = Playlist(
            listOf(
                PlaylistItem("live:clock", 20),
                PlaylistItem("loop:tv_16x9_aurora", 30),
                PlaylistItem("preset:orcsdr_style10", 20),
                PlaylistItem("live:weather", 20),
                PlaylistItem("loop:adaptive_orcsdr_waterfall", 30),
                PlaylistItem("preset:p_orco_marquee", 20),
                PlaylistItem("loop:tv_16x9_synthwave", 30),
                PlaylistItem("live:solar", 20),
                PlaylistItem("preset:p_sig_spectrum", 20),
                PlaylistItem("loop:tv_16x9_matrix", 30),
                PlaylistItem("live:crypto", 20),
                PlaylistItem("preset:p_orco_waterfall", 20),
                PlaylistItem("loop:tv_16x9_fireplace", 30),
                PlaylistItem("live:iss", 20),
                PlaylistItem("preset:p_amb_aurora", 20),
                PlaylistItem("loop:tv_16x9_plasma", 30),
            ),
        )

        data class Parsed(val playlist: Playlist, val dropped: List<String>, val error: String?)

        /** Strict parse for the setup page: returns an error for bad JSON or an empty result. */
        fun parse(raw: String?, known: (String) -> Boolean): Parsed {
            if (raw.isNullOrBlank()) return Parsed(DEFAULT, emptyList(), "empty")
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return Parsed(DEFAULT, emptyList(), "invalid JSON")
            }
            val def = obj.optInt("default_seconds", DEFAULT_SECONDS).coerceIn(MIN_SECONDS, MAX_SECONDS)
            val arr = obj.optJSONArray("items") ?: return Parsed(DEFAULT, emptyList(), "missing items")
            val out = ArrayList<PlaylistItem>()
            val dropped = ArrayList<String>()
            for (i in 0 until minOf(arr.length(), MAX_ITEMS)) {
                val o = arr.optJSONObject(i)
                val id = (o?.optString("screen") ?: arr.optString(i, "")).trim()
                if (!ID.matches(id) || !known(id)) {
                    if (id.isNotEmpty()) dropped.add(id.take(80))
                    continue
                }
                val secs = if (o != null && o.has("seconds")) o.optInt("seconds", def) else def
                out.add(PlaylistItem(id, secs.coerceIn(MIN_SECONDS, MAX_SECONDS)))
            }
            if (out.isEmpty()) return Parsed(DEFAULT, dropped, "no playable screens")
            return Parsed(Playlist(out, obj.optBoolean("shuffle", false), def), dropped, null)
        }

        /** Lenient load for stored data: anything unusable becomes the default playlist. */
        fun load(raw: String?, known: (String) -> Boolean): Playlist {
            val p = parse(raw, known)
            return if (p.error == null) p.playlist else DEFAULT.copy(items = DEFAULT.items.filter { known(it.screen) }
                .ifEmpty { listOf(PlaylistItem("live:clock", DEFAULT_SECONDS)) })
        }
    }
}
