package com.oregonradiocompany.orcpixelstv.rotation

import kotlin.random.Random

/**
 * Plays a [Playlist]: which item is on screen, how long it has been up, and the fraction of its time used.
 * Shuffle plays every item once per cycle in a fresh random order and never repeats the same screen across a
 * cycle boundary. Thread-safe; time is passed in so tests can drive it.
 */
class Rotation(playlist: Playlist, nowMs: Long, private val random: Random = Random.Default) {
    data class Current(val item: PlaylistItem, val position: Int, val elapsedMs: Long, val fraction: Float)

    @Volatile var playlist: Playlist = playlist
        private set
    @Volatile var paused = false
        private set

    private var order: IntArray = IntArray(0)
    private var pos = 0
    private var startedAtMs = nowMs
    private var pausedAtMs = 0L

    init {
        order = newOrder(-1)
    }

    @Synchronized
    fun setPlaylist(p: Playlist, nowMs: Long) {
        playlist = p
        pos = 0
        order = newOrder(-1)
        startedAtMs = nowMs
        if (paused) pausedAtMs = nowMs
    }

    @Synchronized
    fun current(nowMs: Long): Current {
        val items = playlist.items
        if (!paused && items.size > 1) {
            var guard = 0
            while (guard++ < MAX_ADVANCE) {
                val durMs = items[order[pos]].seconds * 1000L
                if (nowMs - startedAtMs < durMs) break
                startedAtMs += durMs
                advance()
            }
            if (nowMs - startedAtMs >= items[order[pos]].seconds * 1000L) startedAtMs = nowMs   // long sleep: resync
        }
        val item = items[order[pos]]
        val at = if (paused) pausedAtMs else nowMs
        val elapsed = (at - startedAtMs).coerceAtLeast(0L)
        val frac = (elapsed.toFloat() / (item.seconds * 1000f)).coerceIn(0f, 1f)
        return Current(item, order[pos], elapsed, frac)
    }

    @Synchronized
    fun step(delta: Int, nowMs: Long) {
        current(nowMs)
        val n = order.size
        if (n == 0) return
        if (delta > 0) repeat(delta) { advance() } else repeat(-delta) { pos = (pos - 1 + n) % n }
        startedAtMs = nowMs
        if (paused) pausedAtMs = nowMs
    }

    /** Jumps to the first playlist item showing [screen]; false if it is not in the playlist. */
    @Synchronized
    fun jumpTo(screen: String, nowMs: Long): Boolean {
        val idx = playlist.items.indexOfFirst { it.screen == screen }
        if (idx < 0) return false
        pos = order.indexOf(idx).coerceAtLeast(0)
        startedAtMs = nowMs
        if (paused) pausedAtMs = nowMs
        return true
    }

    @Synchronized
    fun setPaused(p: Boolean, nowMs: Long) {
        if (p == paused) return
        if (p) {
            pausedAtMs = nowMs
        } else {
            startedAtMs += nowMs - pausedAtMs   // keep the time already shown
        }
        paused = p
    }

    private fun advance() {
        pos++
        if (pos >= order.size) {
            val last = order.lastOrNull() ?: -1
            order = newOrder(last)
            pos = 0
        }
    }

    private fun newOrder(previousLast: Int): IntArray {
        val n = playlist.items.size
        val o = IntArray(n) { it }
        if (!playlist.shuffle || n < 2) return o
        for (i in n - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val t = o[i]; o[i] = o[j]; o[j] = t
        }
        if (o[0] == previousLast) {
            val t = o[0]; o[0] = o[1]; o[1] = t
        }
        return o
    }

    companion object {
        private const val MAX_ADVANCE = 10_000
    }
}
