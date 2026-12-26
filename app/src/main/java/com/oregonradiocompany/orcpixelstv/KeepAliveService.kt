package com.oregonradiocompany.orcpixelstv

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.oregonradiocompany.orcpixelstv.runtime.DisplayRuntime

/**
 * Opt-in persistence ("Start on boot" in the TV menu or "launch_on_boot" from the PC; off by default).
 * Keeps the LAN receiver (WS server + mDNS) alive while the screen is elsewhere, and when the TV wakes up
 * it brings the OrcPixels screen back to the front. Android 10+ only lets a background app open its screen
 * when "Display over other apps" is allowed for it (one adb command, see the install notes); without it the
 * service still keeps the receiver up and the OrcPixels screensaver (DreamService) still works.
 */
class KeepAliveService : Service() {

    private var screenOnReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "OrcPixels LED wall", NotificationManager.IMPORTANCE_MIN)
            )
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("OrcPixels TV")
            .setContentText("Waiting for OrcPixels frames on the LAN")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (_: Exception) {
            stopSelf()
            return
        }
        DisplayRuntime.get(this).ensureStarted()
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_ON) BootReceiver.bringToFront(context)
            }
        }
        ContextCompat.registerReceiver(this, r, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOnReceiver = r
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!DisplayRuntime.get(this).vault.getLaunchOnBoot()) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        screenOnReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        screenOnReceiver = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "orcpixels_keepalive"
        private const val NOTIFICATION_ID = 18766
    }
}
