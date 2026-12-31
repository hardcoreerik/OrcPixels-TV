package com.oregonradiocompany.orcpixelstv

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oregonradiocompany.orcpixelstv.gl.LedMatrixView
import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.TvUiState
import com.oregonradiocompany.orcpixelstv.runtime.DisplayRuntime
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private lateinit var runtime: DisplayRuntime
    private var showOverlay by mutableStateOf(false)
    private var lastInteractAt by mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runtime = DisplayRuntime.get(this)
        runtime.ensureStarted()

        setContent {
            val state by runtime.state.collectAsState()
            LaunchedEffect(showOverlay, lastInteractAt) {
                if (showOverlay) {
                    delay(10_000L)
                    if (System.currentTimeMillis() - lastInteractAt >= 9_500L) {
                        showOverlay = false
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                if (state.videoActive) {
                    // Full screen video from the PC: hardware video plane, no LED shader (the GL view is
                    // removed, so the GPU is idle).
                    com.oregonradiocompany.orcpixelstv.video.VideoView(
                        sink = runtime.video,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LedMatrixView(
                        renderer = runtime.renderer,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (state.statsOverlay) {
                    Text(
                        text = statsLine(state),
                        color = Color(0xFFB8F5C8),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                            .background(Color(0xB0000000), RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
                AnimatedVisibility(
                    visible = state.hudNotice.isNotBlank() && !showOverlay,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(24.dp),
                ) {
                    Text(
                        text = state.hudNotice,
                        color = Color(0xFFEAF7EE),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .background(Color(0xDC0C1210), RoundedCornerShape(10.dp))
                            .border(1.dp, Color(0xFF28D25A), RoundedCornerShape(10.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                AnimatedVisibility(
                    visible = showOverlay,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(32.dp),
                ) {
                    TvOverlayCard(
                        state = state,
                        onCycleStyle = {
                            touch()
                            val list = LedStyle.entries
                            val next = list[(list.indexOf(state.ledStyle) + 1) % list.size]
                            runtime.applyConfig(ledStyle = next)
                        },
                        onCycleLayout = {
                            touch()
                            val list = LayoutPreset.entries
                            val next = list[(list.indexOf(state.layoutPreset) + 1) % list.size]
                            runtime.applyConfig(layoutPreset = next)
                        },
                        onBrightnessDelta = { delta ->
                            touch()
                            runtime.applyConfig(brightness = (state.brightness + delta).coerceIn(10, 100))
                        },
                        onToggleShift = {
                            touch()
                            runtime.applyConfig(oledShiftEnabled = !state.oledShiftEnabled)
                        },
                        onNewPin = {
                            touch()
                            runtime.regeneratePin()
                        },
                        onNextFeed = {
                            touch()
                            runtime.stepStandaloneFeed(1)
                        },
                        onTogglePause = {
                            touch()
                            runtime.toggleRotationPause()
                        },
                        onUnpair = {
                            touch()
                            runtime.unpair()
                        },
                        onGapDelta = { delta ->
                            touch()
                            runtime.adjustDotGap(delta)
                        },
                        onToggleStats = {
                            touch()
                            runtime.toggleStatsOverlay()
                        },
                        onToggleBoot = {
                            touch()
                            runtime.setLaunchOnBoot(!state.launchOnBoot)
                        },
                        onToggleMode = {
                            touch()
                            runtime.toggleDisplayMode()
                        },
                        onClose = { showOverlay = false },
                    )
                }
            }
        }
    }

    private fun touch() {
        lastInteractAt = System.currentTimeMillis()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        touch()
        if (!showOverlay && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_MENU)
        ) {
            showOverlay = true
            return true
        }
        if (showOverlay && keyCode == KeyEvent.KEYCODE_BACK) {
            showOverlay = false
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            runtime.stepStandaloneFeed(1)
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            runtime.stepStandaloneFeed(-1)
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            runtime.adjustBrightness(5)
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            runtime.adjustBrightness(-5)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO || keyCode == KeyEvent.KEYCODE_PROG_BLUE) {
            runtime.toggleStatsOverlay()
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_PROG_RED) {
            runtime.adjustDotGap(-0.05f)
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_PROG_GREEN) {
            runtime.adjustDotGap(0.05f)
            return true
        }
        if (!showOverlay && keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            runtime.toggleRotationPause()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun TvOverlayCard(
    state: TvUiState,
    onCycleStyle: () -> Unit,
    onCycleLayout: () -> Unit,
    onBrightnessDelta: (Int) -> Unit,
    onToggleShift: () -> Unit,
    onNewPin: () -> Unit,
    onNextFeed: () -> Unit,
    onTogglePause: () -> Unit,
    onUnpair: () -> Unit,
    onGapDelta: (Float) -> Unit,
    onToggleStats: () -> Unit,
    onToggleBoot: () -> Unit,
    onToggleMode: () -> Unit,
    onClose: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        firstFocus.requestFocus()
    }

    Column(
        modifier = Modifier
            .widthIn(max = 860.dp)
            .background(Color(0xE80C1210), RoundedCornerShape(16.dp))
            .border(1.dp, Color(0xFF28D25A), RoundedCornerShape(16.dp))
            .padding(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "ORCPIXELS TV",
                color = Color(0xFF28D25A),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = "${state.localIp}:${state.port}  |  ${state.frameWidth}x${state.frameHeight}  |  " +
                    when {
                        state.mode == "lan" && state.lanConnected -> "LAN LIVE (${state.fps.toInt()} fps)"
                        state.mode == "pairing" -> "PAIRING MODE"
                        else -> "STANDALONE: ${state.standaloneFeedLabel}"
                    },
                color = Color(0xFF9AC8B0),
                fontSize = 14.sp,
                fontFamily = FontFamily.Monospace,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Setup page: http://${state.localIp}:${state.port}/setup   PIN ${state.pin}\n" + if (state.paired) {
                "Paired with OrcPixels PC (a new PC pairing also uses this PIN)"
            } else {
                "No PC paired. To pair one, add Android TV ${state.localIp}:${state.port} with this PIN in the OrcPixels web UI"
            },
            color = Color(0xFFFFD166),
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvBtn(
                text = "Style: ${state.ledStyle.label}",
                modifier = Modifier.focusRequester(firstFocus),
                onClick = onCycleStyle,
            )
            TvBtn(
                text = "Grid: ${state.layoutPreset.label}",
                onClick = onCycleLayout,
            )
            TvBtn(
                text = "Bright -",
                onClick = { onBrightnessDelta(-10) },
            )
            TvBtn(
                text = "${state.brightness}%",
                onClick = { onBrightnessDelta(10) },
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvBtn(
                text = "OLED Shift: ${if (state.oledShiftEnabled) "ON" else "OFF"}",
                onClick = onToggleShift,
            )
            TvBtn(
                text = "New PIN",
                onClick = onNewPin,
            )
            TvBtn(
                text = "Next Screen",
                onClick = onNextFeed,
            )
            TvBtn(
                text = if (state.rotationPaused) "Resume" else "Pause",
                onClick = onTogglePause,
            )
            if (state.paired) {
                TvBtn(
                    text = "Unpair",
                    onClick = onUnpair,
                )
            }
            TvBtn(
                text = "Hide",
                onClick = onClose,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.ledStyle.isDots) {
                TvBtn(text = "Gap -", onClick = { onGapDelta(-0.05f) })
                TvBtn(text = "Gap ${(state.dotGap * 100).toInt()}% +", onClick = { onGapDelta(0.05f) })
            }
            TvBtn(
                text = "Stats: ${if (state.statsOverlay) "ON" else "OFF"}",
                onClick = onToggleStats,
            )
            TvBtn(
                text = "Mode: ${if (state.displayMode == "lan") "PC (LAN)" else "Standalone"}",
                onClick = onToggleMode,
            )
            TvBtn(
                text = "Start on boot: ${if (state.launchOnBoot) "ON" else "OFF"}",
                onClick = onToggleBoot,
            )
        }
    }
}

private fun statsLine(st: TvUiState): String {
    val s = st.stats
    if (st.videoActive) {
        return "VIDEO %s %dx%d  %.1f fps  %.0f kbit/s\nlatency %.0f ms  dropped %d  %s".format(
            s.videoCodec, s.videoW, s.videoH, s.videoFps, s.videoKbps, s.videoLatencyMs, s.videoDropped, s.videoDecoder,
        )
    }
    val link = if (st.mode == "lan" && st.lanConnected) "LAN" else st.mode.uppercase()
    val style = if (st.ledStyle.isDots) "${st.ledStyle.id} gap ${(st.dotGap * 100).toInt()}%" else st.ledStyle.id
    return "%s %dx%d  in %.1f  shown %.1f  draw %.0f fps\ndecode %.1f ms  %.0f kbit/s  dropped %d/%d  %s".format(
        link, st.frameWidth, st.frameHeight, s.inFps, s.showFps, s.drawFps,
        s.decodeMs, s.kbps, s.netDroppedTotal, s.glDroppedTotal, style,
    )
}

@Composable
private fun TvBtn(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF1A2822),
            contentColor = Color(0xFFEAF7EE),
        ),
    ) {
        Text(text = text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}
