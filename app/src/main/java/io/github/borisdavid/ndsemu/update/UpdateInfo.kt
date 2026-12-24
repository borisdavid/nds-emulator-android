/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.update

import org.json.JSONException
import org.json.JSONObject

/** A published version of the app, described by the release's version.json (written by build.yml). */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    /** File name of the APK, next to version.json. */
    val apk: String,
    val size: Long,
    /** SHA-256 of the APK, lower case hex. */
    val sha256: String,
    /** What changed, one line; may be empty. */
    val notes: String,
) {
    companion object {
        private val APK_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]*\\.apk")
        private val SHA256 = Regex("[0-9a-f]{64}")

        /** Returns null if [text] is not a valid description. */
        fun parse(text: String): UpdateInfo? = try {
            val o = JSONObject(text)
            UpdateInfo(
                versionCode = o.getLong("versionCode"),
                versionName = o.getString("versionName"),
                apk = o.getString("apk"),
                size = o.getLong("size"),
                sha256 = o.getString("sha256").lowercase(),
                notes = o.optString("notes").trim(),
            ).takeIf {
                it.versionCode > 0 && it.versionName.isNotBlank() && it.size > 0 &&
                    APK_NAME.matches(it.apk) && SHA256.matches(it.sha256)
            }
        } catch (_: JSONException) {
            null
        }
    }
}
