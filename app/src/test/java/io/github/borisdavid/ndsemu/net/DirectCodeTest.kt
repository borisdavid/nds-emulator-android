/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectCodeTest {
    @Test
    fun codesGiveNamesAndPasswordsAndroidAccepts() {
        repeat(200) {
            val code = DirectCode.random()
            assertEquals(code, DirectCode.normalize(code))
            // The rules of WifiP2pConfig.Builder.
            assertTrue(DirectCode.networkName(code).matches(Regex("^DIRECT-[a-zA-Z0-9]{2}.*")))
            assertTrue(DirectCode.networkName(code).length <= 32)
            assertTrue(DirectCode.passphrase(code).length in 8..63)
        }
    }

    @Test
    fun typedCodes() {
        assertEquals("0042", DirectCode.normalize(" 00 42 "))
        assertNull(DirectCode.normalize("42"))
        assertNull(DirectCode.normalize("12345"))
        assertNull(DirectCode.normalize("12a4"))
    }
}
