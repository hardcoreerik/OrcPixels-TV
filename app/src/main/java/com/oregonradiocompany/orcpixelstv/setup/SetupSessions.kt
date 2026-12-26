package com.oregonradiocompany.orcpixelstv.setup

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Browser sessions for the setup page. Logging in with the on-screen PIN issues a session token that is
 * separate from the paired PC's token, so using the setup page never unpairs the PC. Tokens live in memory
 * only (a restart logs the browser out) and expire after [ttlMs].
 */
class SetupSessions(
    private val ttlMs: Long = 12 * 60 * 60_000L,
    private val maxSessions: Int = 8,
    private val rng: SecureRandom = SecureRandom(),
) {
    private val sessions = LinkedHashMap<String, Long>()   // token -> expiresAtMs

    @Synchronized
    fun issue(nowMs: Long): String {
        prune(nowMs)
        while (sessions.size >= maxSessions) sessions.remove(sessions.keys.first())
        val raw = ByteArray(24)
        rng.nextBytes(raw)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        sessions[token] = nowMs + ttlMs
        return token
    }

    @Synchronized
    fun verify(token: String?, nowMs: Long): Boolean {
        if (token.isNullOrBlank()) return false
        prune(nowMs)
        val cand = token.toByteArray(Charsets.UTF_8)
        var ok = false
        for (k in sessions.keys) {
            if (MessageDigest.isEqual(cand, k.toByteArray(Charsets.UTF_8))) ok = true
        }
        return ok
    }

    @Synchronized
    fun revoke(token: String?) {
        if (token != null) sessions.remove(token)
    }

    @Synchronized
    fun count(nowMs: Long): Int {
        prune(nowMs)
        return sessions.size
    }

    private fun prune(nowMs: Long) {
        val it = sessions.entries.iterator()
        while (it.hasNext()) if (it.next().value <= nowMs) it.remove()
    }
}
