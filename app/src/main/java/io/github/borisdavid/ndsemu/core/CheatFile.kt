/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.util.Log
import java.io.File
import java.io.IOException

/** A folder of codes, as made in melonDS on a computer. */
data class CheatGroup(val name: String, val onlyOne: Boolean = false, val description: String = "")

/** One Action Replay code: [code] holds pairs of 32-bit words. */
class Cheat(
    val name: String,
    val code: IntArray,
    val enabled: Boolean = false,
    val description: String = "",
    val group: CheatGroup? = null,
) {
    fun with(name: String = this.name, code: IntArray = this.code, enabled: Boolean = this.enabled) =
        Cheat(name, code, enabled, description, group)

    val codeText: String
        get() = code.toList().chunked(2).joinToString("\n") { pair -> pair.joinToString(" ") { "%08X".format(it) } }
}

/**
 * Reads and writes a game's codes in melonDS's .mch format, so the file can be
 * exchanged with melonDS on a computer, and reads codes pasted from the web.
 */
object CheatFile {
    private const val TAG = "CheatFile"

    // melonDS cuts names at 127 bytes and descriptions at 255.
    private const val MAX_NAME = 60
    private const val MAX_DESCRIPTION = 120

    private val SPACES = Regex("\\s+")
    private val WORDS = Regex("(?:[0-9A-Fa-f]{8}){1,2}")
    private val HEX = Regex("[0-9A-Fa-f]+")
    private val HEX_OR_PLACEHOLDER = Regex("[0-9A-Fa-fXxYyZz?]+")
    private val CODE_LINE = Regex("CODE\\s+([01])\\s+(.+)", RegexOption.IGNORE_CASE)
    private val CAT_LINE = Regex("CAT\\s+(?:([01])\\s+)?(.+)", RegexOption.IGNORE_CASE)

    fun load(file: File): List<Cheat> = try {
        if (file.exists()) parse(file.readText()) else emptyList()
    } catch (e: IOException) {
        Log.w(TAG, "Cannot read $file", e)
        emptyList()
    }

    /** Throws an IOException if the file can't be written; the previous one is then kept. */
    fun save(file: File, cheats: List<Cheat>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(format(cheats))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("cannot write ${file.name}")
        }
    }

    fun format(cheats: List<Cheat>): String = buildString {
        var group: CheatGroup? = null
        cheats.forEachIndexed { i, cheat ->
            val g = cheat.group
            if (i == 0 || g != group) {
                if (g == null) {
                    append("ROOT\n\n")
                } else {
                    append("CAT ${if (g.onlyOne) 1 else 0} ${g.name}\n")
                    if (g.description.isNotEmpty()) append("DESC ${g.description}\n")
                    append('\n')
                }
                group = g
            }
            append("CODE ${if (cheat.enabled) 1 else 0} ${cheat.name}\n")
            if (cheat.description.isNotEmpty()) append("DESC ${cheat.description}\n")
            append(cheat.codeText).append("\n\n")
        }
    }

    /** Reads the .mch format. Lines that make no sense are skipped. */
    fun parse(text: String): List<Cheat> {
        val out = mutableListOf<Cheat>()
        var group: CheatGroup? = null
        var name: String? = null
        var enabled = false
        var description = ""
        val words = mutableListOf<Int>()

        fun finish() {
            name?.let { out += Cheat(it, words.toIntArray(), enabled, description, group) }
            name = null
            description = ""
            words.clear()
        }

        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val code = CODE_LINE.matchEntire(line)
            val cat = CAT_LINE.matchEntire(line)
            when {
                line.equals("ROOT", ignoreCase = true) -> {
                    finish()
                    group = null
                }
                code != null -> {
                    finish()
                    enabled = code.groupValues[1] == "1"
                    name = code.groupValues[2]
                }
                cat != null -> {
                    finish()
                    group = CheatGroup(cat.groupValues[2], cat.groupValues[1] == "1")
                }
                line.startsWith("DESC ", ignoreCase = true) -> {
                    val d = line.substring(5).trim()
                    if (name != null) description = d else group = group?.copy(description = d)
                }
                name != null -> wordsOf(line)?.let { words += it }
            }
        }
        finish()
        return out
    }

    // ---- Pasted codes ----

    enum class PasteError { NO_CODE, BAD_LINE, PLACEHOLDER, HALF_LINE }

    /** [detail]: the line, or the name of the code, that is wrong. */
    class PasteException(val error: PasteError, val detail: String = "") : Exception("$error: $detail")

    /**
     * Reads one or several codes as found on websites: lines of two 8-digit
     * hexadecimal numbers, each code with its name above (an empty name if
     * there is none). Other text between the name and the code becomes the
     * description. Also accepts the contents of a .mch file.
     */
    fun parsePasted(text: String): List<Cheat> {
        if (text.lines().any { CODE_LINE.matches(it.trim()) }) {
            return parse(text).ifEmpty { throw PasteException(PasteError.NO_CODE) }
        }
        val out = mutableListOf<Cheat>()
        var title = mutableListOf<String>() // text lines since the last code
        var newParagraph = false
        val words = mutableListOf<Int>()

        fun finish() {
            if (words.isEmpty()) return
            val name = cleanName(title.firstOrNull().orEmpty())
            if (words.size % 2 != 0) throw PasteException(PasteError.HALF_LINE, name)
            val description = title.drop(1).joinToString(" ").take(MAX_DESCRIPTION)
            out += Cheat(name, words.toIntArray(), description = description)
            words.clear()
            title = mutableListOf()
        }

        for (raw in text.lines()) {
            val line = raw.replace('\u00A0', ' ').trim()
            if (line.isEmpty()) {
                newParagraph = true
                continue
            }
            val found = wordsOf(line)
            if (found != null) {
                words += found
            } else {
                val tokens = line.split(SPACES)
                if (tokens.size == 2 && tokens.any { it.length == 8 && it.any(Char::isDigit) } &&
                    tokens.all(HEX_OR_PLACEHOLDER::matches)
                ) {
                    throw PasteException(
                        if (tokens.all(HEX::matches)) PasteError.BAD_LINE else PasteError.PLACEHOLDER, line,
                    )
                }
                finish()
                // Only the last paragraph above a code is about that code.
                if (newParagraph) title.clear()
                title += line
            }
            newParagraph = false
        }
        finish()
        if (out.isEmpty()) throw PasteException(PasteError.NO_CODE)
        return out
    }

    /** A name that fits on its line in the file. */
    fun cleanName(text: String): String =
        text.replace(SPACES, " ").trim().trim(':', '[', ']', '"', '*', '#', ' ').take(MAX_NAME).trim()

    /** The numbers of a line made only of them ("XXXXXXXX XXXXXXXX", with or without the space), or null. */
    private fun wordsOf(line: String): List<Int>? {
        val tokens = line.split(SPACES)
        if (!tokens.all(WORDS::matches)) return null
        return tokens.flatMap { it.chunked(8) }.map { it.toLong(16).toInt() }
    }
}
