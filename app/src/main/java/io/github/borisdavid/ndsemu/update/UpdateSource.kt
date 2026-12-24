/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.update

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Finds and downloads new versions from the project's GitHub release page.
 * Everything here blocks: call it away from the main thread.
 */
class UpdateSource(private val baseUrl: String = RELEASE_URL) {
    companion object {
        /**
         * The "dev" release, replaced by every build of main. Its files are
         * read directly rather than through GitHub's API, which only allows
         * a few requests per hour for each internet address.
         */
        const val RELEASE_URL = "https://github.com/borisdavid/nds-emulator-android/releases/download/dev/"
        private const val INFO_FILE = "version.json"
        private const val MAX_INFO_SIZE = 64 * 1024
    }

    class CancelledException : IOException()

    fun apkUrl(info: UpdateInfo) = baseUrl + info.apk

    /** The latest published version. */
    @Throws(IOException::class)
    fun latest(): UpdateInfo {
        val connection = open(baseUrl + INFO_FILE)
        try {
            val text = connection.inputStream.use { input ->
                val bytes = ByteArray(MAX_INFO_SIZE)
                var n = 0
                while (n < bytes.size) {
                    val read = input.read(bytes, n, bytes.size - n)
                    if (read < 0) break
                    n += read
                }
                String(bytes, 0, n, Charsets.UTF_8)
            }
            return UpdateInfo.parse(text) ?: throw IOException("Bad $INFO_FILE")
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Downloads the APK of [info] into [dir] and checks it. A file already
     * there from an earlier try is used again; other files are removed.
     * [progress] gets the number of bytes received.
     */
    @Throws(IOException::class)
    fun download(info: UpdateInfo, dir: File, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): File {
        val target = File(dir, info.apk)
        dir.listFiles()?.forEach { if (it != target) it.delete() }
        if (target.length() == info.size && sha256(target) == info.sha256) return target
        target.delete()
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")

        val part = File(dir, info.apk + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(apkUrl(info))
        try {
            var total = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw CancelledException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > info.size) throw IOException("The file is larger than announced")
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        progress(total)
                    }
                }
            }
            if (total != info.size || hex(digest) != info.sha256) throw IOException("The downloaded file is damaged")
            if (!part.renameTo(target)) throw IOException("Cannot write $target")
            return target
        } finally {
            part.delete()
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.useCaches = false
        val code = try {
            connection.responseCode
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
        if (code != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            throw IOException("HTTP $code")
        }
        return connection
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest)
    }

    private fun hex(digest: MessageDigest) = digest.digest().joinToString("") { "%02x".format(it) }
}
