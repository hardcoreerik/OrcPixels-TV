package com.oregonradiocompany.orcpixelstv.content

import android.content.Context

/** Reads assets/standalone/<path> from the APK. */
class AndroidAssetSource(context: Context) : AssetSource {
    private val assets = context.applicationContext.assets

    override fun read(path: String): ByteArray? = try {
        if (path.contains("..")) null else assets.open("standalone/$path").use { it.readBytes() }
    } catch (_: Exception) {
        null
    }
}
