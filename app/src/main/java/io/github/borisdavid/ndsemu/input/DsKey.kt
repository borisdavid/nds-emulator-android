/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.input

import android.view.KeyEvent

/** DS buttons. [bit] matches the native key mask (see EmulatorCore.h). */
enum class DsKey(val bit: Int) {
    A(0), B(1), SELECT(2), START(3), RIGHT(4), LEFT(5), UP(6), DOWN(7), R(8), L(9), X(10), Y(11);

    val mask: Int get() = 1 shl bit

    companion object {
        /**
         * Default mapping for Bluetooth/USB gamepads and keyboards. Android
         * gamepad A/B/X/Y follow the Xbox layout (A at the bottom), so they are
         * swapped to match the DS layout (A on the right).
         */
        fun fromKeyCode(keyCode: Int): DsKey? = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X -> A
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z -> B
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S -> X
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A -> Y
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_Q -> L
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_W -> R
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> START
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_RIGHT -> SELECT
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            else -> null
        }
    }
}
