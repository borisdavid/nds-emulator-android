/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import io.github.borisdavid.ndsemu.R

/** Android's answers during an update, and its message once the new version is in place. */
class UpdateReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_STATUS = "io.github.borisdavid.ndsemu.UPDATE_STATUS"
        const val NOTIFICATION_ID = 2
        private const val CHANNEL = "updates"
        private const val TAG = "Update"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STATUS -> onStatus(context, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> notifyUpdated(context)
        }
    }

    private fun onStatus(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "Install status $status: $message")
        val result = when (status) {
            PackageInstaller.STATUS_SUCCESS -> return
            PackageInstaller.STATUS_PENDING_USER_ACTION -> try {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                UpdateInstaller.Result.Asking
            } catch (e: Exception) {
                UpdateInstaller.Result.Failed(e.message ?: e.toString())
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateInstaller.Result.Cancelled
            else -> UpdateInstaller.Result.Failed(message ?: "code $status")
        }
        UpdateInstaller.listener?.invoke(result)
    }

    /** The update closed the app, and Android doesn't let it reopen by itself: offer a shortcut. */
    private fun notifyUpdated(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.update_section), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.update_done, UpdateInstaller.installedVersionName(context)))
                .setContentText(context.getString(R.string.update_done_text))
                .setContentIntent(PendingIntent.getActivity(context, 1, launch, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build(),
        )
    }
}
