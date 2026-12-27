package com.oregonradiocompany.orcpixelstv.feeds

import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import kotlin.math.min
import kotlin.math.pow

/** How old a feed's data is, for screens and /api/setup/state. */
enum class FeedHealth(val id: String) {
    NEVER("never"),       // nothing fetched yet
    FRESH("fresh"),       // last fetch ok and younger than staleMs
    STALE("stale"),       // data older than staleMs (still shown until maxStaleMs)
    FAILING("failing"),   // recent fetches failed and the data is stale or missing
}

/**
 * Per-feed timing, the same contract as the PC's livefeeds.Feed: poll politely, back off on errors, mark data
 * stale, and stop showing it once it is too old.
 */
data class FeedPolicy(
    val pollMs: Long,
    val staleMs: Long = pollMs * 3,
    val maxStaleMs: Long = pollMs * 12,
    val retryMinMs: Long = 15_000L,
    val retryMaxMs: Long = 30 * 60_000L,
)

object Backoff {
    /** Exponential retry delay after [failures] consecutive errors, +/-20 % jitter ([rnd] in 0..1). */
    fun delayMs(failures: Int, p: FeedPolicy, rnd: Double): Long {
        val n = (failures - 1).coerceIn(0, 20)
        val base = min(p.retryMaxMs.toDouble(), p.retryMinMs * 2.0.pow(n))
        val jitter = 0.8 + 0.4 * rnd.coerceIn(0.0, 1.0)
        return (base * jitter).toLong().coerceIn(1_000L, p.retryMaxMs)
    }
}

abstract class Feed<T : Any>(val id: String, val policy: FeedPolicy) {
    @Volatile var value: T? = null
        private set
    @Volatile var lastOkMs = 0L
        private set
    @Volatile var lastAttemptMs = 0L
        private set
    @Volatile var failures = 0
        private set
    @Volatile var nextDueMs = 0L
        private set
    @Volatile var everOk = false
        private set

    /** One blocking fetch; null means it failed (network, HTTP or parse error). */
    abstract fun fetch(settings: SyncedSettings, nowMs: Long): T?

    /** A feed that needs a setting (a user name, later a token) stays idle without it. */
    open fun enabled(settings: SyncedSettings): Boolean = true

    fun isDue(nowMs: Long): Boolean = nowMs >= nextDueMs

    fun run(settings: SyncedSettings, nowMs: Long, rnd: Double): Boolean {
        lastAttemptMs = nowMs
        val v = try {
            fetch(settings, nowMs)
        } catch (_: Exception) {
            null
        }
        return if (v != null) {
            value = v
            lastOkMs = nowMs
            everOk = true
            failures = 0
            nextDueMs = nowMs + policy.pollMs
            true
        } else {
            failures++
            nextDueMs = nowMs + Backoff.delayMs(failures, policy, rnd)
            false
        }
    }

    /** Data to show: null once it is older than maxStaleMs. */
    fun current(nowMs: Long): T? {
        val v = value ?: return null
        return if (nowMs - lastOkMs <= policy.maxStaleMs) v else null
    }

    fun health(nowMs: Long): FeedHealth {
        if (!everOk) return if (failures > 0) FeedHealth.FAILING else FeedHealth.NEVER
        val age = nowMs - lastOkMs
        return when {
            age <= policy.staleMs -> FeedHealth.FRESH
            failures > 0 -> FeedHealth.FAILING
            else -> FeedHealth.STALE
        }
    }

    /** Settings changed (city, coins, ...): fetch again on the next tick and forget the old data. */
    fun invalidate() {
        nextDueMs = 0L
        value = null
        lastOkMs = 0L
        everOk = false
        failures = 0
    }

    /** Test hook: pretend a fetch already happened. */
    internal fun seed(v: T?, okAtMs: Long) {
        value = v
        lastOkMs = if (v != null) okAtMs else 0L
        everOk = v != null
        nextDueMs = okAtMs + policy.pollMs
    }
}

/**
 * Runs the feeds the current playlist needs. Only due, wanted and enabled feeds are fetched; a change of the
 * synced settings invalidates every feed. Call [tick] from one background thread.
 */
class FeedScheduler(
    val feeds: List<Feed<*>>,
    private val rnd: () -> Double = { Math.random() },
) {
    private var settingsHash: Int? = null

    fun feed(id: String): Feed<*>? = feeds.firstOrNull { it.id == id }

    /** Returns the ids fetched this tick. */
    fun tick(nowMs: Long, wanted: Set<String>, settings: SyncedSettings): List<String> {
        val h = settings.hashCode()
        if (settingsHash != null && settingsHash != h) feeds.forEach { it.invalidate() }
        settingsHash = h
        val ran = ArrayList<String>()
        for (f in feeds) {
            if (f.id !in wanted || !f.enabled(settings) || !f.isDue(nowMs)) continue
            f.run(settings, nowMs, rnd())
            ran.add(f.id)
        }
        return ran
    }

    fun health(nowMs: Long): Map<String, FeedHealth> = feeds.associate { it.id to it.health(nowMs) }
}
