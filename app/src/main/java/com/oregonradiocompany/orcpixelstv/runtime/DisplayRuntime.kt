package com.oregonradiocompany.orcpixelstv.runtime

import android.content.Context
import com.oregonradiocompany.orcpixelstv.data.TvVault
import com.oregonradiocompany.orcpixelstv.gl.LedMatrixRenderer
import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.PixelFrame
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
import java.util.concurrent.atomic.AtomicLong

class DisplayRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext
    val vault = TvVault(appContext)
    val renderer = LedMatrixRenderer()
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
    )

    private var started = false
    private var fpsWindowStart = System.currentTimeMillis()
    private var fpsCount = 0

    init {
        syncRenderer(_state.value)
    }

    @Synchronized
    fun ensureStarted() {
        if (started) return
        started = true
        lanServer.start()
        mdns.start(vault.deviceId(), PORT, vault.isPaired())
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
                if (st.powerOn && (now - st.lastLanFrameAtMs > 10_000L)) {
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
                        renderer.submitFrame(PixelFrame(preset.width, preset.height, rgb, frameSeq.incrementAndGet()))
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
                        renderer.submitFrame(PixelFrame(preset.width, preset.height, rgb, frameSeq.incrementAndGet()))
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

    fun submitLanFrame(width: Int, height: Int, rgb: ByteArray) {
        val now = System.currentTimeMillis()
        fpsCount++
        val elapsed = now - fpsWindowStart
        val measuredFps = if (elapsed >= 1000L) {
            val f = fpsCount * 1000f / elapsed.toFloat()
            fpsCount = 0
            fpsWindowStart = now
            f
        } else {
            _state.value.fps
        }
        renderer.submitFrame(PixelFrame(width, height, rgb, frameSeq.incrementAndGet()))
        _state.update {
            it.copy(
                lastLanFrameAtMs = now,
                lanConnected = true,
                frameWidth = width,
                frameHeight = height,
                fps = measuredFps,
                mode = "lan",
            )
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
        renderer.ledStyle = st.ledStyle
        renderer.brightness = st.brightness / 100f
        renderer.oledShiftEnabled = st.oledShiftEnabled
        renderer.powerOn = st.powerOn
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
