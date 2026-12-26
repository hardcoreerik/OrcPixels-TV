package com.oregonradiocompany.orcpixelstv.setup

import com.oregonradiocompany.orcpixelstv.rotation.Playlist
import com.oregonradiocompany.orcpixelstv.screens.ScreenInfo
import org.json.JSONArray
import org.json.JSONObject

enum class PinCheck { OK, BAD, LOCKED }

/**
 * The TV setup page (GET /setup) and its JSON API (/api/setup/...), independent of sockets so it is unit tested.
 * Auth: a session from POST /api/setup/login {pin} (the PIN shown on the TV) or the paired PC's token.
 * Nothing here ever returns a stored secret: the token slots report only whether they are set.
 */
class SetupApi(private val host: Host, private val sessions: SetupSessions = SetupSessions()) {
    interface Host {
        fun checkPin(pin: String, nowMs: Long): PinCheck
        fun isPcToken(token: String?): Boolean
        fun catalog(): List<ScreenInfo>
        fun isKnownScreen(id: String): Boolean
        fun playlist(): Playlist
        fun savePlaylist(p: Playlist)
        fun mode(): String
        fun setMode(mode: String): Boolean
        fun rotationCommand(action: String, screen: String?): Boolean
        fun status(): JSONObject
        fun secretSlots(): List<Pair<String, Boolean>>
    }

    class Response(val code: Int, val contentType: String, val body: ByteArray) {
        companion object {
            fun json(code: Int, obj: JSONObject) = Response(code, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))
            fun err(code: Int, msg: String) = json(code, JSONObject().put("error", msg))
        }
    }

    fun handles(path: String): Boolean = path == "/setup" || path == "/setup/" || path.startsWith("/api/setup/")

    fun handle(method: String, path: String, headers: Map<String, String>, body: String, nowMs: Long = System.currentTimeMillis()): Response {
        if (path == "/setup" || path == "/setup/") {
            return if (method == "GET") Response(200, "text/html; charset=utf-8", SetupPage.HTML.toByteArray(Charsets.UTF_8))
            else Response.err(405, "GET only")
        }
        if (method == "POST" && path == "/api/setup/login") {
            val pin = try {
                JSONObject(body).optString("pin", "")
            } catch (_: Exception) {
                return Response.err(400, "Invalid JSON")
            }
            return when (host.checkPin(pin.trim(), nowMs)) {
                PinCheck.OK -> Response.json(200, JSONObject().put("token", sessions.issue(nowMs)).put("expires_in_s", 12 * 3600))
                PinCheck.LOCKED -> Response.err(429, "Too many wrong PINs; wait 30 s")
                PinCheck.BAD -> Response.err(403, "Wrong PIN")
            }
        }
        val token = headers["authorization"]?.removePrefix("Bearer ")?.trim()
        if (!sessions.verify(token, nowMs) && !host.isPcToken(token)) return Response.err(401, "Log in with the PIN shown on the TV")

        return when {
            method == "GET" && path == "/api/setup/state" -> Response.json(200, state())
            method == "POST" && path == "/api/setup/playlist" -> {
                val parsed = Playlist.parse(body) { host.isKnownScreen(it) }
                if (parsed.error != null) {
                    Response.json(400, JSONObject().put("error", parsed.error).put("dropped", JSONArray(parsed.dropped)))
                } else {
                    host.savePlaylist(parsed.playlist)
                    Response.json(200, JSONObject().put("ok", true).put("playlist", parsed.playlist.toJson()).put("dropped", JSONArray(parsed.dropped)))
                }
            }
            method == "POST" && path == "/api/setup/mode" -> {
                val mode = try {
                    JSONObject(body).optString("mode", "")
                } catch (_: Exception) {
                    ""
                }
                if (host.setMode(mode)) Response.json(200, JSONObject().put("ok", true).put("mode", host.mode()))
                else Response.err(400, "mode must be standalone or lan")
            }
            method == "POST" && path == "/api/setup/rotation" -> {
                val obj = try {
                    JSONObject(body)
                } catch (_: Exception) {
                    return Response.err(400, "Invalid JSON")
                }
                val action = obj.optString("action", "")
                val screen = obj.optString("screen", "").ifBlank { null }
                if (host.rotationCommand(action, screen)) Response.json(200, JSONObject().put("ok", true))
                else Response.err(400, "action must be next, prev, pause, resume or show (with a screen in the playlist)")
            }
            method == "POST" && path == "/api/setup/logout" -> {
                sessions.revoke(token)
                Response.json(200, JSONObject().put("ok", true))
            }
            else -> Response.err(404, "Not found")
        }
    }

    private fun state(): JSONObject = JSONObject().apply {
        put("status", host.status())
        put("mode", host.mode())
        put("modes", JSONArray().put("standalone").put("lan"))
        put("playlist", host.playlist().toJson())
        put("limits", JSONObject().put("min_seconds", Playlist.MIN_SECONDS).put("max_seconds", Playlist.MAX_SECONDS).put("max_items", Playlist.MAX_ITEMS))
        put("screens", JSONArray().apply {
            for (s in host.catalog()) put(JSONObject().put("id", s.id).put("title", s.title).put("kind", s.kind).put("group", s.group))
        })
        // Structure only for now: which account/token slots exist and whether each is set. Values never leave the TV.
        put("secrets", JSONArray().apply {
            for ((slot, set) in host.secretSlots()) put(JSONObject().put("slot", slot).put("set", set))
        })
    }
}
