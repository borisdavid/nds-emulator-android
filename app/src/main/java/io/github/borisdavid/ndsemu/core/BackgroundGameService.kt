/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.github.borisdavid.ndsemu.R

/**
 * Keeps the app alive while a game goes on in the background (the player
 * switched to another app, or turned the screen off), so that a wireless game
 * keeps its connection. Without it Android may freeze or close the app, and
 * the CPU may go to sleep with the screen off.
 *
 * It only shows the "game in progress" notification and holds a CPU wake
 * lock: the emulation itself stays in EmulatorActivity's thread.
 */
class BackgroundGameService : Service() {
    companion object {
        private const val TAG = "BackgroundGame"
        private const val CHANNEL = "background_game"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_MULTIPLAYER = "multiplayer"

        fun start(context: Context, title: String, multiplayer: Boolean) {
            val intent = Intent(context, BackgroundGameService::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MULTIPLAYER, multiplayer)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // Not allowed right now (e.g. the app is already in the background).
                Log.w(TAG, "Cannot keep the game running in the background", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BackgroundGameService::class.java))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
        val multiplayer = intent?.getBooleanExtra(EXTRA_MULTIPLAYER, false) ?: false
        val notification = buildNotification(title, multiplayer)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    if (multiplayer) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ndsemu:background_game")
                .apply {
                    setReferenceCounted(false)
                    // Safety net in case the game is never brought back.
                    acquire(4 * 60 * 60 * 1000L)
                }
        }
        // If Android closes the app anyway, the game is gone: don't restart alone.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun buildNotification(title: String, multiplayer: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.background_channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
            )
        }
        // Brings back the app's task as it was, the game on top.
        val launch = packageManager.getLaunchIntentForPackage(packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val open = PendingIntent.getActivity(
            this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(getString(if (multiplayer) R.string.background_text_multi else R.string.background_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }
}
