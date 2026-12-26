package com.oregonradiocompany.orcpixelstv.offline

import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference

data class WeatherData(
    val city: String,
    val temp: Double,
    val unit: String,
    val high: Double,
    val low: Double,
    val wind: Double,
    val condition: String,
    val hourlyTemps: List<Double>,
    val updatedAtMs: Long,
)

data class SolarData(
    val sfi: Int,
    val kp: Double,
    val gScale: String,
    val bandCondition: String,
    val updatedAtMs: Long,
)

data class CoinQuote(
    val symbol: String,
    val priceUsd: Double,
    val change24h: Double,
)

data class CryptoData(
    val coins: List<CoinQuote>,
    val updatedAtMs: Long,
)

data class IssData(
    val lat: Double,
    val lon: Double,
    val altKm: Double,
    val velKmh: Double,
    val visibility: String,
    val updatedAtMs: Long,
)

data class GithubData(
    val user: String,
    val repos: Int,
    val stars: Int,
    val updatedAtMs: Long,
)

data class FeedSnapshot(
    val weather: WeatherData? = null,
    val solar: SolarData? = null,
    val crypto: CryptoData? = null,
    val iss: IssData? = null,
    val github: GithubData? = null,
)

class StandaloneFeedFetcher {
    private val ref = AtomicReference(FeedSnapshot())
    private var lastWeatherAt = 0L
    private var lastSolarAt = 0L
    private var lastCryptoAt = 0L
    private var lastIssAt = 0L
    private var lastGithubAt = 0L
    private var lastSettingsHash = 0

    fun snapshot(): FeedSnapshot = ref.get()

    fun refreshDue(settings: SyncedSettings, nowMs: Long = System.currentTimeMillis()) {
        val hash = settings.hashCode()
        if (hash != lastSettingsHash) {
            lastWeatherAt = 0L
            lastCryptoAt = 0L
            lastGithubAt = 0L
            lastSettingsHash = hash
        }
        val enabled = settings.feeds.toSet()

        if (("weather" in enabled || "clock" in enabled) && nowMs - lastWeatherAt >= WEATHER_TTL_MS) {
            lastWeatherAt = nowMs
            fetchWeather(settings, nowMs)?.let { w -> update { it.copy(weather = w) } }
        }
        if (("solar" in enabled || "clock" in enabled) && nowMs - lastSolarAt >= SOLAR_TTL_MS) {
            lastSolarAt = nowMs
            fetchSolar(nowMs)?.let { s -> update { it.copy(solar = s) } }
        }
        if (("crypto" in enabled || "clock" in enabled) && nowMs - lastCryptoAt >= CRYPTO_TTL_MS) {
            lastCryptoAt = nowMs
            fetchCrypto(settings.cryptoCoins, nowMs)?.let { c -> update { it.copy(crypto = c) } }
        }
        if ("iss" in enabled && nowMs - lastIssAt >= ISS_TTL_MS) {
            lastIssAt = nowMs
            fetchIss(nowMs)?.let { iss -> update { it.copy(iss = iss) } }
        }
        if ("github" in enabled && settings.githubUser.isNotBlank() && nowMs - lastGithubAt >= GITHUB_TTL_MS) {
            lastGithubAt = nowMs
            fetchGithub(settings.githubUser, settings.githubToken, nowMs)?.let { gh -> update { it.copy(github = gh) } }
        }
    }

    private fun update(fn: (FeedSnapshot) -> FeedSnapshot) {
        while (true) {
            val cur = ref.get()
            if (ref.compareAndSet(cur, fn(cur))) return
        }
    }

    internal fun fetchWeather(s: SyncedSettings, nowMs: Long): WeatherData? {
        val unitParam = if (s.tempUnit == "C") "celsius" else "fahrenheit"
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${s.weatherLat}&longitude=${s.weatherLon}" +
            "&current=temperature_2m,wind_speed_10m,weather_code" +
            "&daily=temperature_2m_max,temperature_2m_min" +
            "&hourly=temperature_2m&forecast_days=1" +
            "&temperature_unit=$unitParam&wind_speed_unit=mph&timezone=auto"
        val raw = httpGet(url) ?: return null
        return try {
            val obj = JSONObject(raw)
            val cur = obj.getJSONObject("current")
            val daily = obj.optJSONObject("daily")
            val hi = daily?.optJSONArray("temperature_2m_max")?.optDouble(0, cur.getDouble("temperature_2m"))
                ?: cur.getDouble("temperature_2m")
            val lo = daily?.optJSONArray("temperature_2m_min")?.optDouble(0, cur.getDouble("temperature_2m"))
                ?: cur.getDouble("temperature_2m")
            val hourlyArr = obj.optJSONObject("hourly")?.optJSONArray("temperature_2m")
            val temps = ArrayList<Double>(12)
            if (hourlyArr != null) {
                val step = (hourlyArr.length() / 12).coerceAtLeast(1)
                var i = 0
                while (i < hourlyArr.length() && temps.size < 12) {
                    val v = hourlyArr.optDouble(i, Double.NaN)
                    if (!v.isNaN()) temps.add(v)
                    i += step
                }
            }
            WeatherData(
                city = s.weatherCity,
                temp = cur.getDouble("temperature_2m"),
                unit = s.tempUnit,
                high = hi,
                low = lo,
                wind = cur.optDouble("wind_speed_10m", 0.0),
                condition = wmoCondition(cur.optInt("weather_code", 0)),
                hourlyTemps = temps,
                updatedAtMs = nowMs,
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun fetchSolar(nowMs: Long): SolarData? {
        val fluxRaw = httpGet("https://services.swpc.noaa.gov/products/summary/10cm-flux.json") ?: return null
        val kpRaw = httpGet("https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json") ?: return null
        return try {
            val fluxObj = JSONObject(fluxRaw)
            val sfi = fluxObj.optString("Flux", "0").toDoubleOrNull()?.toInt()
                ?: fluxObj.optInt("Flux", 0)
            val kpArr = JSONArray(kpRaw)
            var kp = 0.0
            if (kpArr.length() > 1) {
                val last = kpArr.optJSONArray(kpArr.length() - 1)
                if (last != null && last.length() >= 2) {
                    kp = last.optString(1, "0").toDoubleOrNull() ?: last.optDouble(1, 0.0)
                }
            }
            val gScale = when {
                kp >= 9.0 -> "G5"
                kp >= 8.0 -> "G4"
                kp >= 7.0 -> "G3"
                kp >= 6.0 -> "G2"
                kp >= 5.0 -> "G1"
                else -> "G0"
            }
            val band = when {
                kp >= 5.0 -> "POOR"
                kp >= 3.5 -> "FAIR"
                else -> "GOOD"
            }
            SolarData(sfi = sfi, kp = kp, gScale = gScale, bandCondition = band, updatedAtMs = nowMs)
        } catch (_: Exception) {
            null
        }
    }

    internal fun fetchCrypto(coins: List<String>, nowMs: Long): CryptoData? {
        val ids = URLEncoder.encode(coins.joinToString(","), "UTF-8")
        val url = "https://api.coingecko.com/api/v3/simple/price?ids=$ids&vs_currencies=usd&include_24hr_change=true"
        val raw = httpGet(url) ?: return null
        return try {
            val obj = JSONObject(raw)
            val list = ArrayList<CoinQuote>()
            for (id in coins) {
                val item = obj.optJSONObject(id) ?: continue
                val usd = item.optDouble("usd", Double.NaN)
                if (usd.isNaN()) continue
                val chg = item.optDouble("usd_24h_change", 0.0).let { if (it.isNaN()) 0.0 else it }
                list.add(CoinQuote(symbol = coinSymbol(id), priceUsd = usd, change24h = chg))
            }
            if (list.isEmpty()) null else CryptoData(coins = list, updatedAtMs = nowMs)
        } catch (_: Exception) {
            null
        }
    }

    internal fun fetchIss(nowMs: Long): IssData? {
        val raw = httpGet("https://api.wheretheiss.at/v1/satellites/25544") ?: return null
        return try {
            val obj = JSONObject(raw)
            IssData(
                lat = obj.getDouble("latitude"),
                lon = obj.getDouble("longitude"),
                altKm = obj.optDouble("altitude", 420.0),
                velKmh = obj.optDouble("velocity", 27600.0),
                visibility = obj.optString("visibility", "daylight").uppercase(),
                updatedAtMs = nowMs,
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun fetchGithub(user: String, token: String, nowMs: Long): GithubData? {
        val encUser = URLEncoder.encode(user, "UTF-8")
        val headers = if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        val raw = httpGet("https://api.github.com/users/$encUser/repos?per_page=100", headers) ?: return null
        return try {
            val arr = JSONArray(raw)
            var stars = 0
            for (i in 0 until arr.length()) {
                stars += arr.optJSONObject(i)?.optInt("stargazers_count", 0) ?: 0
            }
            GithubData(user = user, repos = arr.length(), stars = stars, updatedAtMs = nowMs)
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, extraHeaders: Map<String, String> = emptyMap()): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "OrcPixelsTV/0.2.0")
                setRequestProperty("Accept", "application/json")
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val WEATHER_TTL_MS = 10 * 60_000L
        private const val SOLAR_TTL_MS = 15 * 60_000L
        private const val CRYPTO_TTL_MS = 3 * 60_000L
        private const val ISS_TTL_MS = 30_000L
        private const val GITHUB_TTL_MS = 15 * 60_000L

        private fun coinSymbol(id: String): String = when (id.lowercase()) {
            "bitcoin" -> "BTC"
            "ethereum" -> "ETH"
            "solana" -> "SOL"
            "dogecoin" -> "DOGE"
            "cardano" -> "ADA"
            "ripple" -> "XRP"
            else -> id.uppercase().take(4)
        }

        private fun wmoCondition(code: Int): String = when (code) {
            0 -> "CLEAR"
            1, 2 -> "PARTLY CLD"
            3 -> "OVERCAST"
            45, 48 -> "FOG"
            51, 53, 55, 61, 63, 65, 80, 81, 82 -> "RAIN"
            71, 73, 75, 85, 86 -> "SNOW"
            95, 96, 99 -> "STORM"
            else -> "CLOUDY"
        }
    }
}
