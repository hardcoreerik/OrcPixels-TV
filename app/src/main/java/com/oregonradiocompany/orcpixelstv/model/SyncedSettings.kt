package com.oregonradiocompany.orcpixelstv.model

import org.json.JSONArray
import org.json.JSONObject

data class SyncedSettings(
    val feeds: List<String> = DEFAULT_FEEDS,
    val rotateSeconds: Int = 25,
    val weatherCity: String = "Portland",
    val weatherLat: Double = 45.5152,
    val weatherLon: Double = -122.6784,
    val tempUnit: String = "F",
    val clock24h: Boolean = false,
    val cryptoCoins: List<String> = DEFAULT_COINS,
    val githubUser: String = "",
    val githubToken: String = "",
) {
    companion object {
        val ALLOWED_FEEDS = listOf("clock", "weather", "solar", "crypto", "iss", "aurora", "starfield", "github")
        val DEFAULT_FEEDS = listOf("clock", "weather", "solar", "crypto", "iss")
        val DEFAULT_COINS = listOf("bitcoin", "ethereum", "solana")

        fun feedTitle(id: String): String = when (id) {
            "clock" -> "Clock Wall"
            "weather" -> "Weather"
            "solar" -> "Solar / HF"
            "crypto" -> "Crypto"
            "iss" -> "ISS Tracker"
            "aurora" -> "Aurora"
            "starfield" -> "Starfield"
            "github" -> "GitHub"
            else -> id.replaceFirstChar { it.uppercaseChar() }
        }

        fun fromJson(raw: String?): SyncedSettings {
            if (raw.isNullOrBlank()) return SyncedSettings()
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return SyncedSettings()
            }
            val parsedFeeds = parseStringList(obj.optJSONArray("feeds"))
                .map { it.trim().lowercase() }
                .filter { it in ALLOWED_FEEDS }
                .distinct()
            val feeds = parsedFeeds.ifEmpty { DEFAULT_FEEDS }
            val rotate = obj.optInt("rotate_seconds", 25).coerceIn(10, 300)
            val city = obj.optString("weather_city", "Portland").trim().ifBlank { "Portland" }.take(40)
            val lat = obj.optDouble("weather_lat", 45.5152).let { if (it.isNaN()) 45.5152 else it.coerceIn(-90.0, 90.0) }
            val lon = obj.optDouble("weather_lon", -122.6784).let { if (it.isNaN()) -122.6784 else it.coerceIn(-180.0, 180.0) }
            val unit = obj.optString("temp_unit", "F").trim().uppercase().let { if (it == "C") "C" else "F" }
            val clock24h = obj.optBoolean("clock_24h", false)
            val coins = parseStringList(obj.optJSONArray("crypto_coins"))
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(6)
                .ifEmpty { DEFAULT_COINS }
            val ghUser = obj.optString("github_user", "").trim().take(40)
            val ghToken = obj.optString("github_token", "").trim()
            return SyncedSettings(
                feeds = feeds,
                rotateSeconds = rotate,
                weatherCity = city,
                weatherLat = lat,
                weatherLon = lon,
                tempUnit = unit,
                clock24h = clock24h,
                cryptoCoins = coins,
                githubUser = ghUser,
                githubToken = ghToken,
            )
        }

        private fun parseStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }
    }
}
