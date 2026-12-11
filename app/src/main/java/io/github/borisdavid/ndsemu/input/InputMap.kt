/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.input

import android.view.KeyEvent

/** Emulator functions that can be put on a gamepad button. */
enum class Hotkey(val label: String) {
    FAST_FORWARD("Avance rapide (maintenir)"),
    QUICK_SAVE("Sauvegarde rapide"),
    QUICK_LOAD("Chargement rapide"),
    SWAP_SCREENS("Inverser les écrans"),
    MENU("Menu"),
}

/** What a gamepad button does: a DS button or an emulator function. */
sealed class Binding {
    data class Ds(val key: DsKey) : Binding()
    data class Action(val hotkey: Hotkey) : Binding()

    val id: String get() = when (this) {
        is Ds -> key.name
        is Action -> "HK_" + hotkey.name
    }

    val label: String get() = when (this) {
        is Ds -> key.label
        is Action -> hotkey.label
    }

    companion object {
        fun fromId(id: String): Binding? =
            if (id.startsWith("HK_")) Hotkey.entries.firstOrNull { "HK_" + it.name == id }?.let(::Action)
            else DsKey.entries.firstOrNull { it.name == id }?.let(::Ds)

        /** Everything that can be configured, in the order shown to the user. */
        val all: List<Binding> = DsKey.entries.map(::Ds) + Hotkey.entries.map(::Action)
    }
}

/**
 * Android key code -> [Binding]. Analog sticks and the D-pad hat are handled
 * separately (always the D-pad); analog triggers are turned into
 * KEYCODE_BUTTON_L2 / R2 so they can be bound like buttons.
 */
class InputMap(private val map: MutableMap<Int, Binding>) {

    operator fun get(keyCode: Int): Binding? = map[keyCode]

    fun keysFor(binding: Binding): List<Int> = map.filterValues { it == binding }.keys.sorted()

    /** Binds [keyCode] to [binding], replacing what that key did before. */
    fun bind(keyCode: Int, binding: Binding) {
        map[keyCode] = binding
    }

    fun clear(binding: Binding) {
        map.entries.removeAll { it.value == binding }
    }

    fun encode(): String = map.entries.joinToString(",") { "${it.key}:${it.value.id}" }

    companion object {
        fun decode(text: String): InputMap {
            val map = mutableMapOf<Int, Binding>()
            for (part in text.split(',')) {
                val (code, id) = part.split(':').takeIf { it.size == 2 } ?: continue
                val binding = Binding.fromId(id) ?: continue
                map[code.toIntOrNull() ?: continue] = binding
            }
            return InputMap(map)
        }

        /**
         * Android gamepad A/B/X/Y follow the Xbox layout (A at the bottom), so
         * they are swapped to match the DS layout (A on the right). Keyboard
         * keys follow melonDS's defaults.
         */
        fun default(): InputMap {
            val m = mutableMapOf<Int, Binding>()
            fun ds(key: DsKey, vararg codes: Int) = codes.forEach { m[it] = Binding.Ds(key) }
            fun hk(hotkey: Hotkey, vararg codes: Int) = codes.forEach { m[it] = Binding.Action(hotkey) }
            ds(DsKey.A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X)
            ds(DsKey.B, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z)
            ds(DsKey.X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S)
            ds(DsKey.Y, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A)
            ds(DsKey.L, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_Q)
            ds(DsKey.R, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_W)
            ds(DsKey.START, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER)
            ds(DsKey.SELECT, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_RIGHT)
            ds(DsKey.UP, KeyEvent.KEYCODE_DPAD_UP)
            ds(DsKey.DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
            ds(DsKey.LEFT, KeyEvent.KEYCODE_DPAD_LEFT)
            ds(DsKey.RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
            hk(Hotkey.FAST_FORWARD, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_TAB)
            hk(Hotkey.SWAP_SCREENS, KeyEvent.KEYCODE_BUTTON_L2)
            hk(Hotkey.QUICK_SAVE, KeyEvent.KEYCODE_F5)
            hk(Hotkey.QUICK_LOAD, KeyEvent.KEYCODE_F7)
            hk(Hotkey.MENU, KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_ESCAPE)
            return InputMap(m)
        }

        /** Readable name of a key code, e.g. "BUTTON_A" -> "Bouton A". */
        fun keyName(keyCode: Int): String {
            val raw = KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
            return when {
                raw.startsWith("BUTTON_") -> "Bouton " + raw.removePrefix("BUTTON_")
                raw.startsWith("DPAD_") -> "Croix " + raw.removePrefix("DPAD_")
                else -> raw
            }
        }
    }
}
