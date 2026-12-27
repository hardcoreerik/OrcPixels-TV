package com.oregonradiocompany.orcpixelstv.feeds

import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.offline.CryptoData
import com.oregonradiocompany.orcpixelstv.offline.FeedSnapshot
import com.oregonradiocompany.orcpixelstv.offline.GithubData
import com.oregonradiocompany.orcpixelstv.offline.IssData
import com.oregonradiocompany.orcpixelstv.offline.SolarData
import com.oregonradiocompany.orcpixelstv.offline.StandaloneFeedFetcher
import com.oregonradiocompany.orcpixelstv.offline.WeatherData

/** The keyless public feeds the TV already had, moved onto the Feed framework (same URLs and poll times). */
object StandaloneFeeds {
    const val WEATHER = "weather"
    const val SOLAR = "solar"
    const val CRYPTO = "crypto"
    const val ISS = "iss"
    const val GITHUB = "github"

    class WeatherFeed(private val f: StandaloneFeedFetcher) : Feed<WeatherData>(WEATHER, FeedPolicy(pollMs = 10 * 60_000L)) {
        override fun fetch(settings: SyncedSettings, nowMs: Long) = f.fetchWeather(settings, nowMs)
    }

    class SolarFeed(private val f: StandaloneFeedFetcher) : Feed<SolarData>(SOLAR, FeedPolicy(pollMs = 15 * 60_000L)) {
        override fun fetch(settings: SyncedSettings, nowMs: Long) = f.fetchSolar(nowMs)
    }

    class CryptoFeed(private val f: StandaloneFeedFetcher) : Feed<CryptoData>(CRYPTO, FeedPolicy(pollMs = 3 * 60_000L)) {
        override fun fetch(settings: SyncedSettings, nowMs: Long) = f.fetchCrypto(settings.cryptoCoins, nowMs)
    }

    class IssFeed(private val f: StandaloneFeedFetcher) : Feed<IssData>(ISS, FeedPolicy(pollMs = 30_000L, maxStaleMs = 5 * 60_000L)) {
        override fun fetch(settings: SyncedSettings, nowMs: Long) = f.fetchIss(nowMs)
    }

    class GithubFeed(private val f: StandaloneFeedFetcher) : Feed<GithubData>(GITHUB, FeedPolicy(pollMs = 15 * 60_000L)) {
        override fun enabled(settings: SyncedSettings) = settings.githubUser.isNotBlank()
        override fun fetch(settings: SyncedSettings, nowMs: Long) =
            f.fetchGithub(settings.githubUser, settings.githubToken, nowMs)
    }

    fun scheduler(fetcher: StandaloneFeedFetcher = StandaloneFeedFetcher()): FeedScheduler = FeedScheduler(
        listOf(WeatherFeed(fetcher), SolarFeed(fetcher), CryptoFeed(fetcher), IssFeed(fetcher), GithubFeed(fetcher)),
    )

    @Suppress("UNCHECKED_CAST")
    fun snapshot(s: FeedScheduler, nowMs: Long): FeedSnapshot = FeedSnapshot(
        weather = s.feed(WEATHER)?.current(nowMs) as WeatherData?,
        solar = s.feed(SOLAR)?.current(nowMs) as SolarData?,
        crypto = s.feed(CRYPTO)?.current(nowMs) as CryptoData?,
        iss = s.feed(ISS)?.current(nowMs) as IssData?,
        github = s.feed(GITHUB)?.current(nowMs) as GithubData?,
    )
}
