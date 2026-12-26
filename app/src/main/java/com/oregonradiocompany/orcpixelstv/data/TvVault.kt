package com.oregonradiocompany.orcpixelstv.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.oregonradiocompany.orcpixelstv.model.LayoutPreset
import com.oregonradiocompany.orcpixelstv.model.LedStyle
import com.oregonradiocompany.orcpixelstv.model.RenderStyle
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TvVault(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val rng = SecureRandom()

    @Volatile
    private var currentPin: String = generatePin()

    @Volatile
    private var failedAttempts = 0

    @Volatile
    private var lockedUntilMs = 0L

    fun deviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun getToken(): String? = decryptString(prefs.getString(KEY_TOKEN_ENC, null))

    fun isPaired(): Boolean = !getToken().isNullOrBlank()

    fun getPin(): String = currentPin

    fun getLockedUntilMs(): Long = lockedUntilMs

    fun regeneratePin(): String {
        currentPin = generatePin()
        failedAttempts = 0
        lockedUntilMs = 0L
        return currentPin
    }

    /** Checks the on-screen PIN with the shared lockout (5 wrong PINs lock for 30 s). 0 ok, 1 wrong, 2 locked. */
    @Synchronized
    fun checkPin(candidatePin: String, nowMs: Long = System.currentTimeMillis()): Int {
        if (nowMs < lockedUntilMs) return PIN_LOCKED
        val ok = MessageDigest.isEqual(
            candidatePin.trim().toByteArray(Charsets.UTF_8),
            currentPin.toByteArray(Charsets.UTF_8),
        )
        if (!ok) {
            failedAttempts++
            if (failedAttempts >= 5) {
                lockedUntilMs = nowMs + 30_000L
                failedAttempts = 0
            }
            return PIN_WRONG
        }
        failedAttempts = 0
        lockedUntilMs = 0L
        currentPin = generatePin()   // one PIN, one use (PC pairing or a setup-page login)
        return PIN_OK
    }

    fun verifyAndPair(candidatePin: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (checkPin(candidatePin, nowMs) != PIN_OK) return null
        val raw = ByteArray(24)
        rng.nextBytes(raw)
        val token = Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        prefs.edit().putString(KEY_TOKEN_ENC, encryptString(token)).apply()
        return token
    }

    /** standalone (default) or lan. */
    fun getDisplayMode(): String = prefs.getString(KEY_DISPLAY_MODE, MODE_STANDALONE).let {
        if (it == MODE_LAN) MODE_LAN else MODE_STANDALONE
    }
    fun setDisplayMode(mode: String) = prefs.edit().putString(KEY_DISPLAY_MODE, if (mode == MODE_LAN) MODE_LAN else MODE_STANDALONE).apply()

    fun getPlaylistJson(): String? = prefs.getString(KEY_PLAYLIST, null)
    fun setPlaylistJson(json: String) = prefs.edit().putString(KEY_PLAYLIST, json).apply()

    /**
     * Account / token slots for later phases (set from the setup page, never from the repo). Values are
     * AES-GCM encrypted with the Android Keystore key, never returned by any API, and the app has backups off.
     */
    fun hasSecret(slot: String): Boolean = SecretSlots.isAllowed(slot) && prefs.contains(KEY_SECRET_PREFIX + slot)

    fun putSecret(slot: String, value: String): Boolean {
        if (!SecretSlots.isAllowed(slot) || value.isBlank() || value.length > 4096) return false
        prefs.edit().putString(KEY_SECRET_PREFIX + slot, encryptString(value.trim())).apply()
        return true
    }

    fun clearSecret(slot: String) {
        prefs.edit().remove(KEY_SECRET_PREFIX + slot).apply()
    }

    /** For feeds on the TV only; never send this to the network except to the service it belongs to. */
    internal fun readSecret(slot: String): String? =
        if (SecretSlots.isAllowed(slot)) decryptString(prefs.getString(KEY_SECRET_PREFIX + slot, null)) else null

    fun unpair() {
        prefs.edit().remove(KEY_TOKEN_ENC).apply()
        regeneratePin()
    }

    fun verifyToken(candidate: String?): Boolean {
        val stored = getToken() ?: return false
        if (candidate.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            stored.toByteArray(Charsets.UTF_8),
        )
    }

    fun getLedStyle(): LedStyle = LedStyle.fromId(prefs.getString(KEY_STYLE, null))
    fun setLedStyle(style: LedStyle) = prefs.edit().putString(KEY_STYLE, style.id).apply()

    fun getLayoutPreset(): LayoutPreset = LayoutPreset.fromId(prefs.getString(KEY_LAYOUT, null))
    fun setLayoutPreset(preset: LayoutPreset) = prefs.edit().putString(KEY_LAYOUT, preset.id).apply()

    fun getBrightness(): Int = prefs.getInt(KEY_BRIGHTNESS, 75).coerceIn(5, 100)
    fun setBrightness(level: Int) = prefs.edit().putInt(KEY_BRIGHTNESS, level.coerceIn(5, 100)).apply()

    fun getOledShift(): Boolean = prefs.getBoolean(KEY_OLED_SHIFT, true)
    fun setOledShift(enabled: Boolean) = prefs.edit().putBoolean(KEY_OLED_SHIFT, enabled).apply()

    fun getDotGap(): Float = prefs.getFloat(KEY_DOT_GAP, RenderStyle.GAP_DEFAULT).coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX)
    fun setDotGap(gap: Float) = prefs.edit().putFloat(KEY_DOT_GAP, gap.coerceIn(RenderStyle.GAP_MIN, RenderStyle.GAP_MAX)).apply()

    fun getDotUnlit(): Float = prefs.getFloat(KEY_DOT_UNLIT, RenderStyle.UNLIT_DEFAULT).coerceIn(0f, RenderStyle.UNLIT_MAX)
    fun setDotUnlit(v: Float) = prefs.edit().putFloat(KEY_DOT_UNLIT, v.coerceIn(0f, RenderStyle.UNLIT_MAX)).apply()

    fun getStatsOverlay(): Boolean = prefs.getBoolean(KEY_STATS_OVERLAY, false)
    fun setStatsOverlay(on: Boolean) = prefs.edit().putBoolean(KEY_STATS_OVERLAY, on).apply()

    /** Off by default: start OrcPixels TV on boot / wake and keep its LAN receiver alive. */
    fun getLaunchOnBoot(): Boolean = prefs.getBoolean(KEY_LAUNCH_ON_BOOT, false)
    fun setLaunchOnBoot(on: Boolean) = prefs.edit().putBoolean(KEY_LAUNCH_ON_BOOT, on).apply()

    fun saveSyncedConfig(json: String) {
        prefs.edit().putString(KEY_SYNC_ENC, encryptString(json)).apply()
    }

    fun loadSyncedConfig(): String? = decryptString(prefs.getString(KEY_SYNC_ENC, null))

    private fun generatePin(): String = "%06d".format(rng.nextInt(1_000_000))

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(VAULT_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                VAULT_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encryptString(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + ct.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(ct, 0, packed, 1 + iv.size, ct.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decryptString(encoded: String?): String? {
        if (encoded.isNullOrBlank()) return null
        return try {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            val ivLen = packed[0].toInt() and 0xFF
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val ct = packed.copyOfRange(1 + ivLen, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "orcpixels_tv_vault"
        private const val VAULT_ALIAS = "orcpixelstv"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TOKEN_ENC = "token_enc"
        private const val KEY_SYNC_ENC = "sync_enc"
        private const val KEY_STYLE = "led_style"
        private const val KEY_LAYOUT = "layout_preset"
        private const val KEY_BRIGHTNESS = "brightness"
        private const val KEY_OLED_SHIFT = "oled_shift"
        private const val KEY_DOT_GAP = "dot_gap"
        private const val KEY_DOT_UNLIT = "dot_unlit"
        private const val KEY_STATS_OVERLAY = "stats_overlay"
        private const val KEY_LAUNCH_ON_BOOT = "launch_on_boot"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val KEY_PLAYLIST = "playlist_json"
        private const val KEY_SECRET_PREFIX = "secret_"
        const val MODE_STANDALONE = "standalone"
        const val MODE_LAN = "lan"
        const val PIN_OK = 0
        const val PIN_WRONG = 1
        const val PIN_LOCKED = 2
    }
}

/** Which secret slots exist. Empty in 0.5.0: the structure is here, the token fields come in a later phase. */
object SecretSlots {
    val ALLOWED: List<String> = emptyList()
    fun isAllowed(slot: String): Boolean = slot in ALLOWED
}
