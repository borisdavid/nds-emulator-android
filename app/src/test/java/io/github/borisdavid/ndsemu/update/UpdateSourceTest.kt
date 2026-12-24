/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.update

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class UpdateSourceTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val files = HashMap<String, ByteArray>()
    private val server = MockWebServer()
    private lateinit var source: UpdateSource

    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    private fun json(sha256: String = sha, size: Int = apk.size, name: String = "ds-emulateur-0.11.0.apk") =
        """{"versionCode":20,"versionName":"0.11.0","apk":"$name","size":$size,"sha256":"$sha256","notes":"Mise à jour depuis l'appli"}"""

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = files[request.path!!.removePrefix("/")] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(Buffer().write(body))
            }
        }
        server.start()
        source = UpdateSource(server.url("/").toString())
    }

    @After
    fun stop() = server.shutdown()

    private fun assertFails(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            return
        }
        fail("accepted")
    }

    @Test
    fun readsLatestVersion() {
        files["version.json"] = json().toByteArray()
        assertEquals(
            UpdateInfo(20, "0.11.0", "ds-emulateur-0.11.0.apk", apk.size.toLong(), sha, "Mise à jour depuis l'appli"),
            source.latest(),
        )
    }

    @Test
    fun refusesBadDescriptions() {
        assertFails { source.latest() } // 404
        assertNull(UpdateInfo.parse(""))
        assertNull(UpdateInfo.parse("{}"))
        assertNull(UpdateInfo.parse(json(sha256 = "abc")))
        assertNull(UpdateInfo.parse(json(size = 0)))
        // The APK can only come from the release itself.
        assertNull(UpdateInfo.parse(json(name = "../../other/app.apk")))
        assertNull(UpdateInfo.parse(json(name = "https://example.com/app.apk")))
    }

    @Test
    fun downloadsOnceAndCleansUp() {
        val info = UpdateInfo.parse(json())!!
        files[info.apk] = apk
        val dir = File(temp.root, "updates").apply { mkdirs() }
        val old = File(dir, "ds-emulateur-0.10.0.apk").apply { writeText("old") }
        var last = 0L
        val file = source.download(info, dir) { last = it }
        assertArrayEquals(apk, file.readBytes())
        assertEquals(info.size, last)
        assertFalse(old.exists())

        assertEquals(file, source.download(info, dir))
        assertEquals(1, server.requestCount)

        // A damaged copy is downloaded again.
        file.writeBytes(ByteArray(apk.size))
        assertArrayEquals(apk, source.download(info, dir).readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun refusesDamagedOrCancelledDownloads() {
        val info = UpdateInfo.parse(json())!!
        for (bad in listOf(apk.copyOf(1000), apk + 1, apk.copyOf().also { it[5]++ })) {
            files[info.apk] = bad
            assertFails { source.download(info, temp.root) }
            assertEquals(0, temp.root.list()!!.size)
        }
        files[info.apk] = apk
        assertFails { source.download(info, temp.root, { true }) }
        assertEquals(0, temp.root.list()!!.size)
    }
}
