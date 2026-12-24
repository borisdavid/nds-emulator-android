/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.util.Log
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.update.UpdateInfo
import io.github.borisdavid.ndsemu.update.UpdateInstaller
import io.github.borisdavid.ndsemu.update.UpdateSource
import java.io.File
import java.io.IOException

/**
 * The steps of an app update on screen: proposal, Android's permission to
 * install, download, installation. Used by the home screen and the settings;
 * the activity must forward onActivityResult and onDestroy.
 */
class UpdateFlow(private val activity: Activity) {
    companion object {
        const val REQUEST_ALLOW_INSTALL = 40
        private const val TAG = "Update"
    }

    private val source = UpdateSource()
    private var dialog: AlertDialog? = null
    private var download: Download? = null
    private var installListener: ((UpdateInstaller.Result) -> Unit)? = null

    private class Download {
        @Volatile var cancelled = false
    }

    /**
     * Looks for a newer version, then calls [done] on the main thread with it,
     * or with null if the app is up to date; or calls [failed].
     */
    fun check(failed: () -> Unit = {}, done: (UpdateInfo?) -> Unit) {
        val installed = UpdateInstaller.installedVersionCode(activity)
        Thread({
            val latest = try {
                source.latest()
            } catch (e: IOException) {
                Log.i(TAG, "Cannot check for updates", e)
                onUi(failed)
                return@Thread
            }
            onUi { done(latest.takeIf { it.versionCode > installed }) }
        }, "UpdateCheck").start()
    }

    /** Shows the new version and offers to install it. */
    fun propose(info: UpdateInfo) {
        val text = listOf(
            info.notes,
            activity.getString(R.string.update_message, UpdateInstaller.installedVersionName(activity), megabytes(info.size)),
        ).filter { it.isNotEmpty() }.joinToString("\n\n")
        show(
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_title, info.versionName))
                .setMessage(text)
                .setPositiveButton(R.string.update_install) { _, _ -> start(info) }
                .setNegativeButton(R.string.update_later, null),
        )
    }

    private fun start(info: UpdateInfo) {
        if (activity.packageManager.canRequestPackageInstalls()) {
            downloadAndInstall(info)
            return
        }
        show(
            AlertDialog.Builder(activity)
                .setTitle(R.string.update_allow_title)
                .setMessage(R.string.update_allow_message)
                .setPositiveButton(R.string.update_allow_open) { _, _ ->
                    try {
                        @Suppress("DEPRECATION")
                        activity.startActivityForResult(
                            Intent(
                                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.packageName),
                            ),
                            REQUEST_ALLOW_INSTALL,
                        )
                    } catch (_: ActivityNotFoundException) {
                        openInBrowser(info)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null),
        )
    }

    /**
     * Returns true if the result was for the update. Some phones close the
     * app when the permission is given, so the version is looked up again
     * instead of being remembered.
     */
    fun onActivityResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_ALLOW_INSTALL) return false
        if (activity.packageManager.canRequestPackageInstalls()) {
            check(failed = { toast(R.string.update_check_failed) }) { it?.let(::downloadAndInstall) }
        }
        return true
    }

    private fun downloadAndInstall(info: UpdateInfo) {
        if (download != null) return
        val current = Download()
        download = current
        // Turning the phone would restart the screen, and the download with it.
        val orientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED

        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val status = TextView(activity).apply { text = activity.getString(R.string.update_progress, 0, megabytes(info.size)) }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        show(
            AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_downloading, info.versionName))
                .setView(LinearLayout(activity).apply {
                    this.orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad / 2, pad, 0)
                    addView(status)
                    addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                })
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel) { _, _ -> current.cancelled = true },
        )
        dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        fun finish() {
            download = null
            dialog?.dismiss()
            activity.requestedOrientation = orientation
        }

        installListener = { result ->
            finish()
            if (result is UpdateInstaller.Result.Failed) failed(info, result.reason)
        }
        UpdateInstaller.listener = installListener

        val context = activity.applicationContext
        Thread({
            try {
                var shown = -1
                val apk = source.download(info, File(context.cacheDir, "updates"), { current.cancelled }) { bytes ->
                    val percent = (bytes * 100 / info.size).toInt()
                    if (percent != shown) {
                        shown = percent
                        onUi {
                            bar.progress = percent
                            status.text = activity.getString(R.string.update_progress, percent, megabytes(info.size))
                        }
                    }
                }
                onUi {
                    status.text = activity.getString(R.string.update_installing)
                    bar.isIndeterminate = true
                    dialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false
                }
                if (current.cancelled) throw UpdateSource.CancelledException()
                UpdateInstaller.install(context, apk)
            } catch (_: UpdateSource.CancelledException) {
                onUi { finish() }
            } catch (e: IOException) {
                Log.w(TAG, "Update failed", e)
                onUi {
                    finish()
                    if (!current.cancelled) failed(info, e.message ?: e.toString())
                }
            }
        }, "UpdateDownload").start()
    }

    private fun failed(info: UpdateInfo, reason: String) = show(
        AlertDialog.Builder(activity)
            .setTitle(R.string.update_failed)
            .setMessage(activity.getString(R.string.update_failed_message, reason))
            .setPositiveButton(R.string.update_retry) { _, _ -> start(info) }
            .setNeutralButton(R.string.update_browser) { _, _ -> openInBrowser(info) }
            .setNegativeButton(android.R.string.cancel, null),
    )

    private fun openInBrowser(info: UpdateInfo) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.apkUrl(info))))
        } catch (_: ActivityNotFoundException) {
            toast(R.string.update_check_failed)
        }
    }

    fun onDestroy() {
        download?.cancelled = true
        if (UpdateInstaller.listener === installListener) UpdateInstaller.listener = null
        dialog?.dismiss()
        dialog = null
    }

    private fun show(builder: AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = builder.show()
    }

    private fun toast(res: Int) = Toast.makeText(activity, res, Toast.LENGTH_LONG).show()

    private fun megabytes(bytes: Long) = "%.1f".format(bytes / 1e6)

    private fun onUi(action: () -> Unit) = activity.runOnUiThread { if (!activity.isDestroyed && !activity.isFinishing) action() }
}
