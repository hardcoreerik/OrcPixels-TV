package com.oregonradiocompany.orcpixelstv.model

enum class LedStyle(val id: String, val label: String, val shaderMode: Int) {
    ROUND_LED("round_led", "Round LED + Bloom", 0),
    DIFFUSED_SQUARE("diffused_square", "Diffused Acrylic", 1),
    CRISP_PIXEL("crisp_pixel", "Crisp Pixel Art", 2),
    HUB75_SMD("hub75_smd", "HUB75 Fine Matrix", 3),
    DOT_SQUARE("dot_square", "LED Dots Square", 4),
    DOT_ROUND("dot_round", "LED Dots Round", 5),
    PLAIN_TV("plain_tv", "Plain TV", 6);

    val isDots: Boolean get() = shaderMode >= 4

    companion object {
        fun fromId(id: String?): LedStyle =
            if (id == null) PLAIN_TV else entries.firstOrNull { it.id == id } ?: ROUND_LED
    }
}

enum class LayoutPreset(val id: String, val label: String, val width: Int, val height: Int) {
    WALL_160x90("wall_160x90", "LED Wall 160x90", 160, 90),
    WIDE_128x72("wide_128x72", "Wide Matrix 128x72", 128, 72),
    FINE_192x108("fine_192x108", "Fine Pitch 192x108", 192, 108),
    CLASSIC_64x64("classic_64x64", "Classic 64x64", 64, 64);

    companion object {
        fun fromId(id: String?): LayoutPreset = entries.firstOrNull { it.id == id } ?: WALL_160x90
    }
}

class PixelFrame(
    val width: Int,
    val height: Int,
    val rgb: ByteArray,
    val seq: Long,
)

data class TvUiState(
    val ledStyle: LedStyle = LedStyle.PLAIN_TV,
    val layoutPreset: LayoutPreset = LayoutPreset.WALL_160x90,
    val brightness: Int = 75,
    val oledShiftEnabled: Boolean = true,
    val powerOn: Boolean = true,
    val paired: Boolean = false,
    val pin: String = "000000",
    val pinLockedUntilMs: Long = 0L,
    val localIp: String = "0.0.0.0",
    val port: Int = 18766,
    val lanConnected: Boolean = false,
    val lastLanFrameAtMs: Long = 0L,
    val fps: Float = 0f,
    val frameWidth: Int = 160,
    val frameHeight: Int = 90,
    val standaloneFeedLabel: String = "Clock Wall",
    val syncedFeedCount: Int = 5,
    val mode: String = "standalone",
    val rotationPaused: Boolean = false,
    val hudNotice: String = "",
    val dotGap: Float = RenderStyle.GAP_DEFAULT,
    val dotUnlit: Float = RenderStyle.UNLIT_DEFAULT,
    val logicalW: Int = 0,
    val logicalH: Int = 0,
    val statsOverlay: Boolean = false,
    val launchOnBoot: Boolean = false,
    val stats: StatsSnapshot = StatsSnapshot(),
    /** standalone (default, the TV's own rotation) or lan (PC-fed, rotation when the PC is quiet). */
    val displayMode: String = "standalone",
    val currentScreen: String = "",
    /** The PC is sending full screen video (Music Sync in "Full screen video" style): show it, not the LED matrix. */
    val videoActive: Boolean = false,
)
