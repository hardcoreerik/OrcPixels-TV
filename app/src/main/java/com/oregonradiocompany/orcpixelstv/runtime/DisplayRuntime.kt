package com.oregonradiocompany.orcpixelstv.runtime

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.oregonradiocompany.orcpixelstv.BuildConfig
import com.oregonradiocompany.orcpixelstv.KeepAliveService
import com.oregonradiocompany.orcpixelstv.data.TvVault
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
import com.oregonradiocompany.orcpixelstv.offline.StandaloneFeedFetcher
import com.oregonradiocompany.orcpixelstv.offline.StandaloneWallRenderer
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
    private val fetcher = StandaloneFeedFetcher()

    @Volatile
    private var syncedSettings: SyncedSettings = SyncedSettings.fromJson(vault.loadSyncedConfig())

    @Volatile
    private var feedIndex = 0

    @Volatile
    private var feedSwitchedAtMs = System.currentTimeMillis()

    @Volatile
    private var rotationPaused = false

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
            standaloneFeedLabel = SyncedSettings.feedTitle(syncedSettings.feeds.first()),
            syncedFeedCount = syncedSettings.feeds.size,
            mode = if (vault.isPaired()) "standalone" else "pairing",
            dotGap = vault.getDotGap(),
            dotUnlit = vault.getDotUnlit(),
            statsOverlay = vault.getStatsOverlay(),
            launchOnBoot = vault.getLaunchOnBoot(),
        )
    )
    val state: StateFlow<TvUiState> = _state.asStateFlow()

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
            val nextCfg = SyncedSettings.fromJson(vault.loadSyncedConfig())
            syncedSettings = nextCfg
            feedIndex = 0
            feedSwitchedAtMs = System.currentTimeMillis()
            _state.update {
                it.copy(
                    standaloneFeedLabel = SyncedSettings.feedTitle(nextCfg.feeds.first()),
                    syncedFeedCount = nextCfg.feeds.size,
                )
            }
        },
        getSyncedFeeds = { syncedSettings.feeds },
        appVersion = BuildConfig.VERSION_NAME,
        stats = stats,
        getMaxTexture = { LedMatrixRenderer.maxTextureSize },
        onRenderStyle = ::applyRenderStyle,
        onStatsOverlay = ::setStatsOverlay,
        onLaunchOnBoot = ::setLaunchOnBoot,
    )

    @Volatile
    private var lastLanFrameAtMs = 0L
    private var lastLanStateAtMs = 0L

    private var started = false

    init {
        syncRenderer(_state.value)
    }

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
                val snap = stats.snapshot(System.currentTimeMillis())
                _state.update {
                    it.copy(
                        stats = snap,
                        fps = if (it.mode == "lan") snap.inFps else it.fps,
                        lastLanFrameAtMs = maxOf(it.lastLanFrameAtMs, lastLanFrameAtMs),
                    )
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val st = _state.value
                val now = System.currentTimeMillis()
                val lanActive = st.lanConnected && (now - st.lastLanFrameAtMs <= 10_000L)
                if (st.paired && st.powerOn && !lanActive) {
                    fetcher.refreshDue(syncedSettings, now)
                }
                delay(5_000L)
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
                if (st.powerOn && (now - maxOf(st.lastLanFrameAtMs, lastLanFrameAtMs) > 10_000L)) {
                    val preset = st.layoutPreset
                    if (!st.paired) {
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
                        val cfg = syncedSettings
                        val feeds = cfg.feeds
                        val rotateMs = cfg.rotateSeconds * 1000L
                        val elapsed = (now - feedSwitchedAtMs).coerceAtLeast(0L)
                        if (!rotationPaused && elapsed >= rotateMs && feeds.size > 1) {
                            feedIndex = (feedIndex + 1) % feeds.size
                            feedSwitchedAtMs = now
                        }
                        val idx = ((feedIndex % feeds.size) + feeds.size) % feeds.size
                        val feedId = feeds[idx]
                        val frac = if (rotationPaused) {
                            1f
                        } else {
                            ((now - feedSwitchedAtMs).coerceAtLeast(0L).toFloat() / rotateMs.toFloat()).coerceIn(0f, 1f)
                        }
                        val animated = StandaloneWallRenderer.isAnimatedFeed(feedId)
                        val rgb = StandaloneWallRenderer.render(
                            width = preset.width,
                            height = preset.height,
                            nowMs = now,
                            feedId = feedId,
                            settings = cfg,
                            snap = fetcher.snapshot(),
                            rotateFraction = frac,
                        )
                        publishFrame(PixelFrame(preset.width, preset.height, rgb, frameSeq.incrementAndGet()))
                        _state.update {
                            it.copy(
                                frameWidth = preset.width,
                                frameHeight = preset.height,
                                fps = if (animated) 15f else 1f,
                                mode = "standalone",
                                standaloneFeedLabel = SyncedSettings.feedTitle(feedId),
                                syncedFeedCount = feeds.size,
                                rotationPaused = rotationPaused,
                            )
                        }
                        if (animated) loopDelayMs = 66L
                    }
                }
                delay(loopDelayMs)
            }
        }
    }

    /**
     * Called for every decoded LAN frame (up to 30+ fps). The UI state is only touched when something visible
     * changes or twice a second, so Compose does not recompose the HUD on every frame.
     */
    fun submitLanFrame(width: Int, height: Int, rgb: ByteArray) {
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
        val style = if (obj.has("dot")) rs.ledStyle else st.ledStyle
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
        val feeds = syncedSettings.feeds
        if (feeds.isEmpty()) return
        feedIndex = ((feedIndex + delta) % feeds.size + feeds.size) % feeds.size
        feedSwitchedAtMs = System.currentTimeMillis()
        val feedId = feeds[feedIndex]
        val title = SyncedSettings.feedTitle(feedId)
        _state.update { it.copy(standaloneFeedLabel = title) }
        showHudNotice("Feed: $title")
    }

    fun toggleRotationPause() {
        rotationPaused = !rotationPaused
        feedSwitchedAtMs = System.currentTimeMillis()
        _state.update { it.copy(rotationPaused = rotationPaused) }
        showHudNotice(if (rotationPaused) "Feeds Paused" else "Feeds Resumed")
    }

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
