package com.oregonradiocompany.orcpixelstv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.oregonradiocompany.orcpixelstv.data.TvVault

/** Starts OrcPixels TV after a reboot, only when "Start on boot" is on (off by default). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in BOOT_ACTIONS) return
        if (!TvVault(context).getLaunchOnBoot()) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, KeepAliveService::class.java))
        } catch (_: Exception) {
        }
        bringToFront(context)
    }

    companion object {
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )

        fun bringToFront(context: Context) {
            if (!TvVault(context).getLaunchOnBoot()) return
            try {
                context.startActivity(
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            } catch (_: Exception) {
                // Blocked as a background activity start (needs "Display over other apps"); the service
                // keeps the LAN receiver running regardless.
            }
        }
    }
}
