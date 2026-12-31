package com.oregonradiocompany.orcpixelstv.runtime

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.oregonradiocompany.orcpixelstv.BuildConfig
import com.oregonradiocompany.orcpixelstv.KeepAliveService
import com.oregonradiocompany.orcpixelstv.content.AndroidAssetSource
import com.oregonradiocompany.orcpixelstv.content.ContentLibrary
import com.oregonradiocompany.orcpixelstv.data.SecretSlots
import com.oregonradiocompany.orcpixelstv.data.TvVault
import com.oregonradiocompany.orcpixelstv.feeds.StandaloneFeeds
import com.oregonradiocompany.orcpixelstv.gl.LedMatrixRenderer
import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.PixelFrame
import com.oregonradiocompany.orcpixelstv.model.RenderStats
import com.oregonradiocompany.orcpixelstv.model.RenderStyle
import com.oregonradiocompany.orcpixelstv.model.SyncedSettings
import com.oregonradiocompany.orcpixelstv.model.TvUiState
import com.oregonradiocompany.orcpixelstv.net.MdnsAdvertiser
import com.oregonradiocompany.orcpixelstv.net.TvLanServer
import com.oregonradiocompany.orcpixelstv.offline.OfflineClockRenderer
import com.oregonradiocompany.orcpixelstv.rotation.Playlist
import com.oregonradiocompany.orcpixelstv.rotation.Rotation
import com.oregonradiocompany.orcpixelstv.screens.LiveScreen
import com.oregonradiocompany.orcpixelstv.screens.RenderCtx
import com.oregonradiocompany.orcpixelstv.screens.ScreenInfo
import com.oregonradiocompany.orcpixelstv.screens.ScreenRegistry
import com.oregonradiocompany.orcpixelstv.setup.PinCheck
import com.oregonradiocompany.orcpixelstv.setup.SetupApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

class DisplayRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext
    val vault = TvVault(appContext)
    val stats = RenderStats()
    val renderer = LedMatrixRenderer(stats)
    /** Full screen video from the PC (MediaCodec -> SurfaceView); see video/VideoSink.kt. */
    val video = com.oregonradiocompany.orcpixelstv.video.VideoSink(onActive = ::onVideoActive)

    /**
     * The screensaver (DreamService) draws with its own GLSurfaceView and GL context, often while the
     * activity's GLSurfaceView still exists. A renderer owns GL object names (program, texture) and the
     * texture size, which are only valid in the context that created them, so each dream gets its own
     * renderer fed with the same frames instead of sharing [renderer] with the activity.
     */
    private val dreamRenderers = java.util.concurrent.CopyOnWriteArrayList<LedMatrixRenderer>()
    private val latestFrame = java.util.concurrent.atomic.AtomicReference<PixelFrame?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val frameSeq = AtomicLong(0L)
    private val mdns = MdnsAdvertiser(appContext)

    /** Standalone content (v0.5.0): bundled presets + loops, live screens, feeds and the one rotation. */
    val library = ContentLibrary(AndroidAssetSource(appContext))
    val registry = ScreenRegistry(library)
    private val feedScheduler = StandaloneFeeds.scheduler()
    private val fallbackScreen = LiveScreen("clock")
    val rotation = Rotation(Playlist.load(vault.getPlaylistJson()) { registry.has(it) }, System.currentTimeMillis())

    @Volatile
    private var syncedSettings: SyncedSettings = SyncedSettings.fromJson(vault.loadSyncedConfig())

    private val hudSeq = AtomicLong(0L)

    private val _state = MutableStateFlow(
        TvUiState(
            ledStyle = vault.getLedStyle(),
            layoutPreset = vault.getLayoutPreset(),
            brightness = vault.getBrightness(),
            oledShiftEnabled = vault.getOledShift(),
            paired = vault.isPaired(),
            pin = vault.getPin(),
            localIp = TvLanServer.localLanIp(),
            port = PORT,
            standaloneFeedLabel = titleOf(rotation.playlist.items.first().screen),
            syncedFeedCount = rotation.playlist.items.size,
            mode = "standalone",
            dotGap = vault.getDotGap(),
            dotUnlit = vault.getDotUnlit(),
            statsOverlay = vault.getStatsOverlay(),
            launchOnBoot = vault.getLaunchOnBoot(),
            displayMode = vault.getDisplayMode(),
        )
    )
    val state: StateFlow<TvUiState> = _state.asStateFlow()

    private val setupApi = SetupApi(object : SetupApi.Host {
        override fun checkPin(pin: String, nowMs: Long): PinCheck = when (vault.checkPin(pin, nowMs)) {
            TvVault.PIN_OK -> PinCheck.OK.also {
                _state.update { it.copy(pin = vault.getPin()) }
                showHudNotice("Setup page logged in")
            }
            TvVault.PIN_LOCKED -> PinCheck.LOCKED
            else -> PinCheck.BAD
        }
        override fun isPcToken(token: String?): Boolean = vault.verifyToken(token)
        override fun catalog(): List<ScreenInfo> = registry.catalog()
        override fun isKnownScreen(id: String): Boolean = registry.has(id)
        override fun playlist(): Playlist = rotation.playlist
        override fun savePlaylist(p: Playlist) = this@DisplayRuntime.savePlaylist(p)
        override fun mode(): String = _state.value.displayMode
        override fun setMode(mode: String): Boolean {
            if (mode != TvVault.MODE_STANDALONE && mode != TvVault.MODE_LAN) return false
            setDisplayMode(mode)
            return true
        }
        override fun rotationCommand(action: String, screen: String?): Boolean {
            val now = System.currentTimeMillis()
            when (action) {
                "next" -> stepStandaloneFeed(1)
                "prev" -> stepStandaloneFeed(-1)
                "pause" -> setRotationPaused(true)
                "resume" -> setRotationPaused(false)
                "show" -> return screen != null && rotation.jumpTo(screen, now).also { if (it) showHudNotice(titleOf(screen)) }
                else -> return false
            }
            return true
        }
        override fun status(): JSONObject {
            val st = _state.value
            val now = System.currentTimeMillis()
            return JSONObject().apply {
                put("version", BuildConfig.VERSION_NAME)
                put("name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                put("width", st.layoutPreset.width)
                put("height", st.layoutPreset.height)
                put("showing", st.standaloneFeedLabel)
                put("screen", st.currentScreen)
                put("paused", rotation.paused)
                put("paired", st.paired)
                put("lan_connected", st.lanConnected)
                put("feeds", JSONObject().apply { for ((k, v) in feedScheduler.health(now)) put(k, v.id) })
            }
        }
        override fun secretSlots(): List<Pair<String, Boolean>> = SecretSlots.ALLOWED.map { it to vault.hasSecret(it) }
    })

    private val lanServer = TvLanServer(
        vault = vault,
        port = PORT,
        getState = { _state.value },
        onFrame = ::submitLanFrame,
        onConfig = ::applyConfig,
        onPaired = {
            _state.update { it.copy(paired = true, pin = vault.getPin()) }
            mdns.start(vault.deviceId(), PORT, true)
        },
        onLanClientChanged = { connected ->
            _state.update { it.copy(lanConnected = connected) }
        },
        onSynced = {
            // PC sync still sets weather city, coins, 24 h clock, GitHub user; the rotation is the TV's own now.
            syncedSettings = SyncedSettings.fromJson(vault.loadSyncedConfig())
        },
        getSyncedFeeds = { rotation.playlist.items.map { it.screen } },
        appVersion = BuildConfig.VERSION_NAME,
        stats = stats,
        getMaxTexture = { LedMatrixRenderer.maxTextureSize },
        onRenderStyle = ::applyRenderStyle,
        onStatsOverlay = ::setStatsOverlay,
        onLaunchOnBoot = ::setLaunchOnBoot,
        setupApi = setupApi,
        onVideoStart = ::startVideo,
        onVideoStop = { id -> video.stop(id) },
        onVideoPacket = ::submitVideoPacket,
    )

    @Volatile
    private var lastLanFrameAtMs = 0L
    private var lastLanStateAtMs = 0L
    private var lastStandaloneStateAtMs = 0L

    private var started = false

    init {
        syncRenderer(_state.value)
    }

    private fun titleOf(screenId: String): String = registry.get(screenId)?.info?.title ?: screenId

    /** True while the PC is feeding frames and the TV is in LAN mode (then the rotation and feeds rest). */
    private fun lanFed(st: TvUiState, now: Long): Boolean =
        st.displayMode == TvVault.MODE_LAN && now - maxOf(st.lastLanFrameAtMs, lastLanFrameAtMs) <= 10_000L

    @Synchronized
    fun ensureStarted() {
        if (started) return
        started = true
        lanServer.start()
        mdns.start(vault.deviceId(), PORT, vault.isPaired())
        if (vault.getLaunchOnBoot()) startKeepAlive()
        // Stats ticker: rates once a second (also feeds "fps" in /api/info and the HUD).
        scope.launch {
            while (true) {
                delay(1_000L)
                val nowMs = System.currentTimeMillis()
                val v = video.snapshot(nowMs)
                val snap = stats.snapshot(nowMs).copy(
                    videoActive = v.active, videoCodec = v.codec, videoW = v.width, videoH = v.height,
                    videoFps = v.fps, videoKbps = v.kbps, videoLatencyMs = v.latencyMs, videoDropped = v.dropped,
                    videoDecoder = v.decoder, videoError = v.error,
                )
                _state.update {
                    it.copy(
                        stats = snap,
                        fps = if (it.mode == "lan") (if (v.active) v.fps else snap.inFps) else it.fps,
                        lastLanFrameAtMs = maxOf(it.lastLanFrameAtMs, lastLanFrameAtMs),
                    )
                }
            }
        }
        // Feeds: only the ones the playlist needs, each on its own poll / backoff / stale timing.
        scope.launch(Dispatchers.IO) {
            while (true) {
                val st = _state.value
                val now = System.currentTimeMillis()
                if (st.powerOn && !lanFed(st, now)) {
                    try {
                        val wanted = registry.feedsFor(rotation.playlist.items.map { it.screen })
                        feedScheduler.tick(now, wanted, syncedSettings)
                    } catch (_: Exception) {
                    }
                }
                delay(2_000L)
            }
        }
        scope.launch {
            while (true) {
                var loopDelayMs = 1000L
                val now = System.currentTimeMillis()
                val st = _state.value
                val ip = TvLanServer.localLanIp()
                if (ip != st.localIp) {
                    _state.update { it.copy(localIp = ip) }
                }
                if (st.powerOn && !lanFed(st, now)) {
                    val preset = st.layoutPreset
                    if (st.displayMode == TvVault.MODE_LAN && !st.paired) {
                        val rgb = OfflineClockRenderer.render(
                            width = preset.width,
                            height = preset.height,
                            nowMs = now,
                            paired = false,
                            localIp = ip,
                            port = st.port,
                            pin = st.pin,
                        )
                        publishFrame(PixelFrame(preset.width, preset.height, rgb, frameSeq.incrementAndGet()))
                        _state.update {
                            it.copy(
                                frameWidth = preset.width,
                                frameHeight = preset.height,
                                fps = 1f,
                                mode = "pairing",
                                standaloneFeedLabel = "Pairing Clock",
                            )
                        }
                    } else {
                        loopDelayMs = renderRotationFrame(st, now)
                    }
                }
                delay(loopDelayMs)
            }
        }
    }

    /** Draws the rotation's current screen; returns ms until the next frame is due. */
    private fun renderRotationFrame(st: TvUiState, now: Long): Long {
        val preset = st.layoutPreset
        val cur = rotation.current(now)
        var screen = registry.get(cur.item.screen) ?: fallbackScreen
        val ctx = RenderCtx(
            width = preset.width,
            height = preset.height,
            nowMs = now,
            elapsedMs = cur.elapsedMs,
            fraction = cur.fraction,
            settings = syncedSettings,
            snapshot = StandaloneFeeds.snapshot(feedScheduler, now),
            health = feedScheduler.health(now),
        )
        val frame = try {
            screen.render(ctx)
        } catch (_: Exception) {
            null
        } ?: run {
            screen = fallbackScreen
            fallbackScreen.render(ctx)
        }
        publishFrame(PixelFrame(preset.width, preset.height, frame.rgb, frameSeq.incrementAndGet()))
        val next = frame.nextMs.coerceIn(15L, 1000L)
        val title = screen.info.title
        if (st.mode != "standalone" || st.standaloneFeedLabel != title || st.frameWidth != preset.width ||
            st.frameHeight != preset.height || st.rotationPaused != rotation.paused || now - lastStandaloneStateAtMs >= 1000L
        ) {
            lastStandaloneStateAtMs = now
            _state.update {
                it.copy(
                    frameWidth = preset.width,
                    frameHeight = preset.height,
                    fps = (1000f / next).coerceAtMost(60f),
                    mode = "standalone",
                    standaloneFeedLabel = title,
                    currentScreen = screen.info.id,
                    syncedFeedCount = rotation.playlist.items.size,
                    rotationPaused = rotation.paused,
                )
            }
        }
        return next
    }

    /**
     * Called for every decoded LAN frame (up to 30+ fps). In standalone mode PC frames are ignored (the TV plays
     * its own rotation); in LAN mode they take over until the PC has been quiet for 10 s.
     */
    fun submitLanFrame(width: Int, height: Int, rgb: ByteArray) {
        if (_state.value.displayMode != TvVault.MODE_LAN) return
        if (video.session != null) video.stop()           // the PC went back to LED frames
        val now = System.currentTimeMillis()
        lastLanFrameAtMs = now
        stats.lastW = width
        stats.lastH = height
        publishFrame(PixelFrame(width, height, rgb, frameSeq.incrementAndGet()))
        val cur = _state.value
        val changed = cur.mode != "lan" || !cur.lanConnected || cur.frameWidth != width || cur.frameHeight != height
        if (changed || now - lastLanStateAtMs >= 500L) {
            lastLanStateAtMs = now
            _state.update {
                it.copy(
                    lastLanFrameAtMs = now,
                    lanConnected = true,
                    frameWidth = width,
                    frameHeight = height,
                    mode = "lan",
                )
            }
        }
    }

    /** video_start from the PC. Only in LAN mode (Standalone keeps the TV's own rotation). */
    private fun startVideo(obj: JSONObject): Boolean {
        if (_state.value.displayMode != TvVault.MODE_LAN) return false
        val s = com.oregonradiocompany.orcpixelstv.video.VideoProtocol.parseStart(obj) ?: return false
        if (s.isH264 && com.oregonradiocompany.orcpixelstv.video.VideoCaps.h264() == null) return false
        video.start(s)
        return true
    }

    private fun submitVideoPacket(payload: ByteArray) {
        if (_state.value.displayMode != TvVault.MODE_LAN) return
        val p = try {
            com.oregonradiocompany.orcpixelstv.video.VideoProtocol.parsePacket(payload, System.nanoTime())
        } catch (_: Exception) {
            return
        }
        video.offer(p)
        val now = System.currentTimeMillis()
        lastLanFrameAtMs = now                             // the PC is feeding: the standalone rotation rests
        if (now - lastLanStateAtMs >= 500L) {
            lastLanStateAtMs = now
            _state.update { it.copy(lastLanFrameAtMs = now, lanConnected = true, mode = "lan") }
        }
    }

    private fun onVideoActive(s: com.oregonradiocompany.orcpixelstv.video.VideoProtocol.Session?) {
        _state.update {
            if (s != null) it.copy(videoActive = true, mode = "lan", frameWidth = s.width, frameHeight = s.height)
            else it.copy(videoActive = false)
        }
        showHudNotice(if (s != null) "Full screen video " + s.width + "x" + s.height else "LED matrix")
    }

    private fun publishFrame(frame: PixelFrame) {
        latestFrame.set(frame)
        renderer.submitFrame(frame)
        for (r in dreamRenderers) r.submitFrame(frame)
    }

    /** New renderer for a dream window; starts from the latest frame and the current display settings. */
    fun createDreamRenderer(): LedMatrixRenderer {
        val r = LedMatrixRenderer(stats)
        applyRendererSettings(r, _state.value)
        dreamRenderers.add(r)
        latestFrame.get()?.let { r.submitFrame(it) }
        return r
    }

    fun releaseDreamRenderer(r: LedMatrixRenderer) {
        dreamRenderers.remove(r)
    }

    /** standalone (default) or lan. */
    fun setDisplayMode(mode: String) {
        val m = if (mode == TvVault.MODE_LAN) TvVault.MODE_LAN else TvVault.MODE_STANDALONE
        vault.setDisplayMode(m)
        lastLanFrameAtMs = 0L
        if (m != TvVault.MODE_LAN) video.stop()
        _state.update { it.copy(displayMode = m, lastLanFrameAtMs = 0L) }
        showHudNotice(if (m == TvVault.MODE_LAN) "Mode: PC over LAN" else "Mode: Standalone")
    }

    fun toggleDisplayMode() =
        setDisplayMode(if (_state.value.displayMode == TvVault.MODE_LAN) TvVault.MODE_STANDALONE else TvVault.MODE_LAN)

    fun savePlaylist(p: Playlist) {
        vault.setPlaylistJson(p.toJson().toString())
        rotation.setPlaylist(p, System.currentTimeMillis())
        _state.update { it.copy(syncedFeedCount = p.items.size, standaloneFeedLabel = titleOf(p.items.first().screen)) }
        showHudNotice("Rotation saved: ${p.items.size} screens")
    }

    /** render_style from the PC (WS) or the same keys in /api/config. Unknown dot shapes are ignored. */
    fun applyRenderStyle(obj: JSONObject) {
        val st = _state.value
        val cur = RenderStyle(
            dot = if (st.ledStyle == LedStyle.DOT_ROUND) com.oregonradiocompany.orcpixelstv.model.DotShape.ROUND
            else com.oregonradiocompany.orcpixelstv.model.DotShape.SQUARE,
            gap = st.dotGap,
            logicalW = st.logicalW,
            logicalH = st.logicalH,
            unlit = st.dotUnlit,
        )
        val rs = RenderStyle.fromJson(obj, cur) ?: return
        // A gap-only change keeps a legacy style; a dot shape switches to the LED dots renderer.
        // Plain TV stays plain when the PC resends render_style on connect or a density change.
        // An explicit led_style in /api/config still switches styles.
        val style = if (st.ledStyle == LedStyle.PLAIN_TV) st.ledStyle else if (obj.has("dot")) rs.ledStyle else st.ledStyle
        vault.setLedStyle(style)
        vault.setDotGap(rs.gap)
        vault.setDotUnlit(rs.unlit)
        _state.update { c ->
            val next = c.copy(
                ledStyle = style,
                dotGap = rs.gap,
                dotUnlit = rs.unlit,
                logicalW = rs.logicalW,
                logicalH = rs.logicalH,
            )
            syncRenderer(next)
            next
        }
    }

    fun setStatsOverlay(on: Boolean) {
        vault.setStatsOverlay(on)
        _state.update { it.copy(statsOverlay = on) }
    }

    fun toggleStatsOverlay() = setStatsOverlay(!_state.value.statsOverlay)

    /** Opt-in persistence: start on boot / wake and keep the LAN receiver alive in a foreground service. */
    fun setLaunchOnBoot(on: Boolean) {
        vault.setLaunchOnBoot(on)
        _state.update { it.copy(launchOnBoot = on) }
        if (on) startKeepAlive() else appContext.stopService(Intent(appContext, KeepAliveService::class.java))
    }

    fun adjustDotGap(delta: Float) {
        val g = (_state.value.dotGap + delta).coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX)
        applyRenderStyle(JSONObject().put("gap", g.toDouble()))
        showHudNotice("LED gap ${(g * 100).toInt()}%")
    }

    private fun startKeepAlive() {
        try {
            ContextCompat.startForegroundService(appContext, Intent(appContext, KeepAliveService::class.java))
        } catch (_: Exception) {
            // Background start not allowed right now; the service starts next time the app is opened.
        }
    }

    fun applyConfig(
        ledStyle: LedStyle? = null,
        layoutPreset: LayoutPreset? = null,
        brightness: Int? = null,
        oledShiftEnabled: Boolean? = null,
        powerOn: Boolean? = null,
    ) {
        ledStyle?.let { vault.setLedStyle(it) }
        layoutPreset?.let { vault.setLayoutPreset(it) }
        brightness?.let { vault.setBrightness(it) }
        oledShiftEnabled?.let { vault.setOledShift(it) }
        _state.update { cur ->
            val next = cur.copy(
                ledStyle = ledStyle ?: cur.ledStyle,
                layoutPreset = layoutPreset ?: cur.layoutPreset,
                brightness = brightness?.coerceIn(5, 100) ?: cur.brightness,
                oledShiftEnabled = oledShiftEnabled ?: cur.oledShiftEnabled,
                powerOn = powerOn ?: cur.powerOn,
            )
            syncRenderer(next)
            next
        }
    }

    fun regeneratePin() {
        val nextPin = vault.regeneratePin()
        _state.update { it.copy(pin = nextPin, pinLockedUntilMs = 0L) }
    }

    fun stepStandaloneFeed(delta: Int) {
        val now = System.currentTimeMillis()
        rotation.step(delta, now)
        val title = titleOf(rotation.current(now).item.screen)
        _state.update { it.copy(standaloneFeedLabel = title) }
        showHudNotice(title)
    }

    private fun setRotationPaused(p: Boolean) {
        rotation.setPaused(p, System.currentTimeMillis())
        _state.update { it.copy(rotationPaused = rotation.paused) }
        showHudNotice(if (rotation.paused) "Rotation paused" else "Rotation resumed")
    }

    fun toggleRotationPause() = setRotationPaused(!rotation.paused)

    fun adjustBrightness(delta: Int) {
        val next = (_state.value.brightness + delta).coerceIn(10, 100)
        applyConfig(brightness = next)
        showHudNotice("Brightness $next%")
    }

    fun showHudNotice(msg: String) {
        val seq = hudSeq.incrementAndGet()
        _state.update { it.copy(hudNotice = msg) }
        scope.launch {
            delay(2500L)
            if (hudSeq.get() == seq) {
                _state.update { it.copy(hudNotice = "") }
            }
        }
    }

    fun unpair() {
        vault.unpair()
        _state.update { it.copy(paired = false, pin = vault.getPin(), lanConnected = false) }
        mdns.start(vault.deviceId(), PORT, false)
    }

    private fun syncRenderer(st: TvUiState) {
        applyRendererSettings(renderer, st)
        for (r in dreamRenderers) applyRendererSettings(r, st)
    }

    private fun applyRendererSettings(renderer: LedMatrixRenderer, st: TvUiState) {
        renderer.ledStyle = st.ledStyle
        renderer.brightness = st.brightness / 100f
        renderer.oledShiftEnabled = st.oledShiftEnabled
        renderer.powerOn = st.powerOn
        renderer.dotGap = st.dotGap
        renderer.dotUnlit = st.dotUnlit
    }

    companion object {
        const val PORT = 18766

        @Volatile
        private var instance: DisplayRuntime? = null

        fun get(context: Context): DisplayRuntime {
            return instance ?: synchronized(this) {
                instance ?: DisplayRuntime(context).also { instance = it }
            }
        }
    }
}
