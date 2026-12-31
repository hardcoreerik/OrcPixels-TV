package com.oregonradiocompany.orcpixelstv.net

import android.os.Build
import com.oregonradiocompany.orcpixelstv.data.TvVault
import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LatestSlot
import com.oregonradiocompany.orcpixelstv.model.FrameBufferRing
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.RenderStats
import com.oregonradiocompany.orcpixelstv.model.TvUiState
import com.oregonradiocompany.orcpixelstv.setup.SetupApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Inflater

class TvLanServer(
    private val vault: TvVault,
    private val port: Int = 18766,
    private val getState: () -> TvUiState,
    private val onFrame: (Int, Int, ByteArray) -> Unit,
    private val onConfig: (LedStyle?, LayoutPreset?, Int?, Boolean?, Boolean?) -> Unit,
    private val onPaired: () -> Unit,
    private val onLanClientChanged: (Boolean) -> Unit,
    private val onSynced: () -> Unit = {},
    private val getSyncedFeeds: () -> List<String> = { emptyList() },
    private val appVersion: String = "0.4.0",
    private val stats: RenderStats = RenderStats(),
    private val getMaxTexture: () -> Int = { 0 },
    private val onRenderStyle: (JSONObject) -> Unit = {},
    private val onStatsOverlay: (Boolean) -> Unit = {},
    private val onLaunchOnBoot: (Boolean) -> Unit = {},
    private val setupApi: SetupApi? = null,
    /** Full screen video (video/VideoProtocol.kt): start / stop a session, and its packets. */
    private val onVideoStart: (JSONObject) -> Boolean = { false },
    private val onVideoStop: (Int) -> Unit = {},
    private val onVideoPacket: (ByteArray) -> Unit = {},
) {
    private val wsClients = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        pool.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                // Room for a few 640x360+ frames in flight before TCP pushes back on the PC.
                ss.receiveBufferSize = 1 shl 20
                ss.bind(InetSocketAddress(port))
                serverSocket = ss
                while (running.get()) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        if (!running.get()) break
                        continue
                    }
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        pool.shutdownNow()
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            if (!FrameProtocol.isPrivateLanAddress(s.inetAddress)) {
                return
            }
            s.soTimeout = 15_000
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
            } catch (_: Exception) {
            }
            val input = BufferedInputStream(s.getInputStream(), 65536)
            val output = s.getOutputStream()

            val head = readHttpHeader(input) ?: return
            val lines = head.split("\r\n")
            if (lines.isEmpty()) return
            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) return
            val method = reqParts[0].uppercase()
            val fullPath = reqParts[1]
            val qIdx = fullPath.indexOf('?')
            val path = if (qIdx >= 0) fullPath.substring(0, qIdx) else fullPath
            val query = if (qIdx >= 0) parseQuery(fullPath.substring(qIdx + 1)) else emptyMap()

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            if (method == "GET" && path == "/api/info") {
                val st = getState()
                val json = JSONObject().apply {
                    put("id", vault.deviceId())
                    put("name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                    put("model", Build.MODEL)
                    put("width", st.layoutPreset.width)
                    put("height", st.layoutPreset.height)
                    put("led_style", st.ledStyle.id)
                    put("layout_mode", st.layoutPreset.id)
                    put("brightness", st.brightness)
                    put("oled_shift", st.oledShiftEnabled)
                    put("power", st.powerOn)
                    put("paired", vault.isPaired())
                    put("version", appVersion)
                    put("caps", TvCaps.caps(appVersion, getMaxTexture()))
                    put("render_style", TvCaps.renderStyle(st))
                    put("stats_overlay", st.statsOverlay)
                    put("launch_on_boot", st.launchOnBoot)
                    put("stats", TvCaps.stats(st.stats))
                    put("mode", st.mode)
                    put("rotation_paused", st.rotationPaused)
                    put("standalone_feed", st.standaloneFeedLabel)
                    put("standalone_feeds", JSONArray(getSyncedFeeds()))
                    put("display_mode", st.displayMode)
                    put("setup_path", "/setup")
                }
                sendJson(output, 200, json.toString())
                return
            }

            if (method == "POST" && path == "/api/pair") {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
                val body = FrameProtocol.readExact(input, len).toString(Charsets.UTF_8)
                val req = try {
                    JSONObject(body)
                } catch (_: Exception) {
                    sendJson(output, 400, """{"error":"Invalid JSON"}""")
                    return
                }
                val now = System.currentTimeMillis()
                if (now < vault.getLockedUntilMs()) {
                    sendJson(output, 429, """{"error":"Too many wrong PINs; wait 30s"}""")
                    return
                }
                val pin = req.optString("pin", "")
                val token = vault.verifyAndPair(pin, now)
                if (token == null) {
                    sendJson(output, 403, """{"error":"Invalid PIN"}""")
                    return
                }
                onPaired()
                val resp = JSONObject().apply {
                    put("token", token)
                    put("id", vault.deviceId())
                    put("name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                }
                sendJson(output, 200, resp.toString())
                return
            }

            // Setup page + API (own PIN login / session tokens, or the PC token); see SetupApi.
            val setup = setupApi
            if (setup != null && setup.handles(path)) {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 262_144) ?: 0
                val body = if (len > 0) FrameProtocol.readExact(input, len).toString(Charsets.UTF_8) else ""
                val resp = try {
                    setup.handle(method, path, headers, body)
                } catch (e: Exception) {
                    SetupApi.Response.err(500, "Setup error")
                }
                sendRaw(output, resp.code, resp.contentType, resp.body)
                return
            }

            // Authenticated routes
            val bearer = headers["authorization"]?.removePrefix("Bearer ")?.trim()
            val tok = bearer ?: query["token"]
            if (!vault.verifyToken(tok)) {
                sendJson(output, 401, """{"error":"Unauthorized"}""")
                return
            }

            if (method == "GET" && path == "/ws" &&
                headers["upgrade"]?.lowercase() == "websocket"
            ) {
                val wsKey = headers["sec-websocket-key"]
                if (wsKey.isNullOrBlank()) {
                    sendJson(output, 400, """{"error":"Missing Sec-WebSocket-Key"}""")
                    return
                }
                val accept = FrameProtocol.wsAcceptKey(wsKey)
                val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                output.write(upgradeResp.toByteArray(Charsets.US_ASCII))
                output.flush()
                handleWebSocket(s, input, output)
                return
            }

            if (method == "POST" && path == "/api/frame") {
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                if (len <= 0 || len > FrameProtocol.MAX_WS_PAYLOAD) {
                    sendJson(output, 400, """{"error":"Invalid frame length"}""")
                    return
                }
                val raw = FrameProtocol.readExact(input, len)
                stats.netFrames.incrementAndGet()
                stats.netBytes.addAndGet(len.toLong())
                try {
                    val decoded = FrameProtocol.decodeOpFrame(raw)
                    stats.decoded.incrementAndGet()
                    onFrame(decoded.width, decoded.height, decoded.rgb)
                    sendJson(output, 200, """{"ok":true}""")
                } catch (e: Exception) {
                    sendJson(output, 400, JSONObject().put("error", e.message ?: "Bad frame").toString())
                }
                return
            }

            if (method == "POST" && path == "/api/config") {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
                val body = FrameProtocol.readExact(input, len).toString(Charsets.UTF_8)
                val req = try {
                    JSONObject(body)
                } catch (_: Exception) {
                    sendJson(output, 400, """{"error":"Invalid JSON"}""")
                    return
                }
                applyConfigJson(req)
                val st = getState()
                val resp = JSONObject().apply {
                    put("ok", true)
                    put("led_style", st.ledStyle.id)
                    put("layout_mode", st.layoutPreset.id)
                    put("brightness", st.brightness)
                    put("oled_shift", st.oledShiftEnabled)
                    put("power", st.powerOn)
                }
                sendJson(output, 200, resp.toString())
                return
            }

            if (method == "POST" && path == "/api/sync") {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 524_288) ?: 0
                val body = FrameProtocol.readExact(input, len).toString(Charsets.UTF_8)
                try {
                    JSONObject(body)
                } catch (_: Exception) {
                    sendJson(output, 400, """{"error":"Invalid JSON"}""")
                    return
                }
                vault.saveSyncedConfig(body)
                onSynced()
                sendJson(output, 200, """{"ok":true}""")
                return
            }

            sendJson(output, 404, """{"error":"Not found"}""")
        }
    }

    /**
     * One persistent PC connection. The socket thread only reads; OP frames go through a latest-wins slot to a
     * decoder thread, so if decode ever falls behind, stale frames are dropped instead of queued. The TV never
     * sends unsolicited messages here (the v0.3.0+ PC driver does not read the socket); it only answers
     * "ping" and "status".
     */
    private fun handleWebSocket(sock: Socket, input: InputStream, output: OutputStream) {
        sock.soTimeout = 45_000
        wsClients.incrementAndGet()
        onLanClientChanged(true)
        val slot = LatestSlot<ByteArray>()
        val open = AtomicBoolean(true)
        val writeLock = Any()
        val dropBase = stats.netDropped.get()
        pool.execute {
            val inflater = Inflater()
            val ring = FrameBufferRing(3)
            try {
                while (open.get() && running.get()) {
                    val payload = slot.take(250L) ?: continue
                    stats.netDropped.set(dropBase + slot.dropped.get())
                    try {
                        val t0 = System.nanoTime()
                        val decoded = FrameProtocol.decodeOpFrame(payload, payload.size, inflater) { ring.next(it) }
                        stats.decodeNanos.addAndGet(System.nanoTime() - t0)
                        stats.decoded.incrementAndGet()
                        onFrame(decoded.width, decoded.height, decoded.rgb)
                    } catch (_: Exception) {
                        // bad frame: skip it, keep the connection
                    }
                }
            } finally {
                inflater.end()
            }
        }
        fun reply(obj: JSONObject) = synchronized(writeLock) {
            FrameProtocol.writeWsFrame(output, 0x1, obj.toString().toByteArray(Charsets.UTF_8))
        }
        try {
            while (running.get()) {
                val msg = FrameProtocol.readWsMessage(input) ?: break
                when (msg.opcode) {
                    0x2 -> {
                        if (com.oregonradiocompany.orcpixelstv.video.VideoProtocol.isVideoPacket(msg.payload)) {
                            onVideoPacket(msg.payload) // full screen video: its own decoder, never the LED slot
                        } else { // binary OP frame
                            stats.netFrames.incrementAndGet()
                            stats.netBytes.addAndGet(msg.payload.size.toLong())
                            slot.offer(msg.payload)
                        }
                    }
                    0x1 -> { // text JSON control
                        val obj = try {
                            JSONObject(msg.payload.toString(Charsets.UTF_8))
                        } catch (_: Exception) {
                            null
                        }
                        if (obj != null) {
                            when (obj.optString("type")) {
                                "config" -> applyConfigJson(obj)
                                "sync_settings" -> {
                                    vault.saveSyncedConfig(obj.toString())
                                    onSynced()
                                }
                                "ping" -> synchronized(writeLock) {
                                    FrameProtocol.writeWsFrame(
                                        output,
                                        0x1,
                                        """{"type":"pong"}""".toByteArray(Charsets.UTF_8),
                                    )
                                }
                                "render_style" -> {
                                    onRenderStyle(obj)
                                    if (obj.optBoolean("ack", false)) {
                                        reply(TvCaps.status(appVersion, getMaxTexture(), getState()))
                                    }
                                }
                                "status", "hello", "caps" ->
                                    reply(TvCaps.status(appVersion, getMaxTexture(), getState()))
                                "stats_overlay" -> onStatsOverlay(obj.optBoolean("on", true))
                                "video_start" -> {
                                    val ok = onVideoStart(obj)
                                    if (obj.optBoolean("ack", false)) {
                                        reply(JSONObject().put("type", "video_ack").put("session", obj.optInt("session"))
                                            .put("ok", ok))
                                    }
                                }
                                "video_stop" -> onVideoStop(obj.optInt("session", -1))
                            }
                        }
                    }
                    0x9 -> synchronized(writeLock) { FrameProtocol.writeWsFrame(output, 0xA, msg.payload) } // pong
                    0x8 -> {
                        synchronized(writeLock) { FrameProtocol.writeWsFrame(output, 0x8, ByteArray(0)) }
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            open.set(false)
            // Only report "disconnected" when no other PC connection is still open (a reconnect can overlap
            // the old socket's 45 s read timeout).
            if (wsClients.decrementAndGet() <= 0) {
                wsClients.set(0)
                onLanClientChanged(false)
            }
        }
    }

    private fun applyConfigJson(obj: JSONObject) {
        val style = if (obj.has("led_style")) LedStyle.fromId(obj.optString("led_style")) else null
        val layout = if (obj.has("layout_mode")) LayoutPreset.fromId(obj.optString("layout_mode")) else null
        val bright = if (obj.has("brightness")) obj.optInt("brightness") else null
        val shift = if (obj.has("oled_shift")) obj.optBoolean("oled_shift") else null
        val power = if (obj.has("power")) obj.optBoolean("power") else null
        if (obj.has("dot") || obj.has("gap")) onRenderStyle(obj)
        if (obj.has("stats_overlay")) onStatsOverlay(obj.optBoolean("stats_overlay"))
        if (obj.has("launch_on_boot")) onLaunchOnBoot(obj.optBoolean("launch_on_boot"))
        onConfig(style, layout, bright, shift, power)
    }

    private fun readHttpHeader(input: InputStream): String? {
        val buf = ByteArrayOutputStream(1024)
        var state = 0
        while (buf.size() < 16384) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return String(buf.toByteArray(), Charsets.ISO_8859_1)
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    private fun parseQuery(q: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for (part in q.split('&')) {
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun sendRaw(output: OutputStream, code: Int, contentType: String, bytes: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val hdr = StringBuilder()
            .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            .append("Content-Type: ").append(contentType).append("\r\n")
            .append("Content-Length: ").append(bytes.size).append("\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("X-Content-Type-Options: nosniff\r\n")
            .append("X-Frame-Options: DENY\r\n")
            .append("Referrer-Policy: no-referrer\r\n")
            .append("Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'\r\n")
            .append("Connection: close\r\n\r\n")
        output.write(hdr.toString().toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun sendJson(output: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val hdr = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(hdr.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    companion object {
        fun localLanIp(): String {
            return try {
                NetworkInterface.getNetworkInterfaces().toList()
                    .asSequence()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList().asSequence() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { FrameProtocol.isPrivateLanAddress(it) }
                    ?.hostAddress ?: "127.0.0.1"
            } catch (_: Exception) {
                "127.0.0.1"
            }
        }
    }
}
