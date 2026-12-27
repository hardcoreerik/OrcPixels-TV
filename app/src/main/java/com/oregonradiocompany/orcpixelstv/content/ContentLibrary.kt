package com.oregonradiocompany.orcpixelstv.content

import org.json.JSONObject

/** Where bundled content comes from: the APK's assets on the TV, a folder in unit tests. */
fun interface AssetSource {
    /** Bytes of assets/standalone/<path>, or null when missing. */
    fun read(path: String): ByteArray?
}

data class PresetInfo(val id: String, val title: String, val family: String)

data class LoopInfo(val id: String, val title: String, val kind: String, val sizes: List<String>, val loopMs: Int)

/**
 * The bundled standalone content (assets/standalone): 64x64 + 64x16 preset masters and pre-rendered TV loops,
 * listed in index.json. Clips decode on first use and stay in a small byte-bounded LRU cache.
 */
class ContentLibrary(private val source: AssetSource, private val cacheBytes: Int = 24 * 1024 * 1024) {
    val presets: List<PresetInfo>
    val loops: List<LoopInfo>

    private val cache = object : LinkedHashMap<String, OpxClip>(16, 0.75f, true) {}
    private var cachedBytes = 0

    init {
        val raw = source.read("index.json")
        val obj = try {
            if (raw == null) JSONObject() else JSONObject(String(raw, Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
        val pl = ArrayList<PresetInfo>()
        obj.optJSONArray("presets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (!SAFE_ID.matches(id)) continue
                pl.add(PresetInfo(id, o.optString("title", id).ifBlank { id }, o.optString("family", "preset")))
            }
        }
        val ll = ArrayList<LoopInfo>()
        obj.optJSONArray("loops")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (!SAFE_ID.matches(id)) continue
                val sizes = ArrayList<String>()
                o.optJSONArray("sizes")?.let { s -> for (k in 0 until s.length()) sizes.add(s.optString(k)) }
                ll.add(LoopInfo(id, o.optString("title", id).ifBlank { id }, o.optString("kind", "loop"), sizes, o.optInt("loop_ms", 0)))
            }
        }
        presets = pl
        loops = ll
    }

    fun preset(id: String): PresetInfo? = presets.firstOrNull { it.id == id }
    fun loop(id: String): LoopInfo? = loops.firstOrNull { it.id == id }

    /** 64x64 hero ("64x64") or 64x16 banner ("64x16") of a preset. */
    fun presetClip(id: String, size: String): OpxClip? = clip("presets/$id.$size.opx")

    /** Best loop file for a canvas: the exact size, else the largest one that fits, else the smallest. */
    fun loopClip(id: String, w: Int, h: Int): OpxClip? {
        val info = loop(id) ?: return null
        val sizes = info.sizes.mapNotNull { parseSize(it) }
        if (sizes.isEmpty()) return null
        val pick = sizes.firstOrNull { it.first == w && it.second == h }
            ?: sizes.filter { it.first <= w && it.second <= h }.maxByOrNull { it.first * it.second }
            ?: sizes.minByOrNull { it.first * it.second }!!
        return clip("loops/$id.${pick.first}x${pick.second}.opx")
    }

    @Synchronized
    fun clip(path: String): OpxClip? {
        cache[path]?.let { return it }
        val bytes = source.read(path) ?: return null
        val c = try {
            OpxClip.decode(bytes)
        } catch (_: Exception) {
            return null
        }
        cache[path] = c
        cachedBytes += c.byteSize
        val it = cache.entries.iterator()
        while (cachedBytes > cacheBytes && cache.size > 1 && it.hasNext()) {
            val e = it.next()
            if (e.key == path) continue
            cachedBytes -= e.value.byteSize
            it.remove()
        }
        return c
    }

    companion object {
        val SAFE_ID = Regex("^[a-z0-9_]{2,64}$")

        fun parseSize(s: String): Pair<Int, Int>? {
            val p = s.split('x')
            if (p.size != 2) return null
            val w = p[0].toIntOrNull() ?: return null
            val h = p[1].toIntOrNull() ?: return null
            return w to h
        }
    }
}
