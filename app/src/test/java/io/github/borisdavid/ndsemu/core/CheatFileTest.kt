/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class CheatFileTest {
    private val button = intArrayOf(0x94000130.toInt(), 0xFFFB0000.toInt())

    @Test
    fun readsPastedCodes() {
        val cheats = CheatFile.parsePasted(
            """
            Codes trouvés sur un site

            [Argent infini]
            (appuyer sur Select)
            94000130 FFFB0000
            0211234c 0098967f

            D2000000 00000000
            :: Vie au max

            0211111100000063
            """.trimIndent(),
        )
        assertEquals(listOf("Argent infini", "Vie au max"), cheats.map { it.name })
        assertEquals("(appuyer sur Select)", cheats[0].description)
        assertEquals("94000130 FFFB0000\n0211234C 0098967F\nD2000000 00000000", cheats[0].codeText)
        assertEquals("02111111 00000063", cheats[1].codeText)
    }

    @Test
    fun readsCodeWithoutName() {
        val cheat = CheatFile.parsePasted("94000130 FFFB0000").single()
        assertEquals("", cheat.name)
        assertArrayEquals(button, cheat.code)
    }

    @Test
    fun refusesWrongCodes() {
        fun errorOf(text: String) = try {
            CheatFile.parsePasted(text)
            fail("accepted: $text")
            null
        } catch (e: CheatFile.PasteException) {
            e.error
        }
        assertEquals(CheatFile.PasteError.NO_CODE, errorOf(""))
        assertEquals(CheatFile.PasteError.NO_CODE, errorOf("Argent infini"))
        assertEquals(CheatFile.PasteError.BAD_LINE, errorOf("94000130 FFFB000"))
        assertEquals(CheatFile.PasteError.PLACEHOLDER, errorOf("94000130 FFFB0000\n0211234C 0000XXXX"))
        assertEquals(CheatFile.PasteError.HALF_LINE, errorOf("Argent\n94000130 FFFB0000 0211234C"))
    }

    @Test
    fun keepsMelonDsFiles() {
        val text = """
            CAT 1 Vitesse
            DESC Un seul à la fois

            CODE 1 Rapide
            DESC Très rapide
            02111111 00000063

            CODE 0 Lent
            02111111 00000001

            ROOT

            CODE 0 Argent
            94000130 FFFB0000


        """.trimIndent()
        val cheats = CheatFile.parse(text)
        assertEquals(listOf("Rapide", "Lent", "Argent"), cheats.map { it.name })
        assertTrue(cheats[0].enabled)
        assertFalse(cheats[1].enabled)
        assertTrue(cheats[0].group!!.onlyOne)
        assertEquals(text, CheatFile.format(cheats))
        // Its contents can also be pasted.
        assertEquals(3, CheatFile.parsePasted(text).size)
    }

    @Test
    fun savesAndLoads() {
        val file = File.createTempFile("cheats", ".mch")
        try {
            CheatFile.save(file, listOf(Cheat("Énergie", button, enabled = true)))
            val cheat = CheatFile.load(file).single()
            assertEquals("Énergie", cheat.name)
            assertTrue(cheat.enabled)
            assertArrayEquals(button, cheat.code)
            CheatFile.save(file, emptyList())
            assertTrue(CheatFile.load(file).isEmpty())
        } finally {
            file.delete()
        }
    }
}
