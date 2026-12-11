/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.input

/** DS buttons. [bit] matches the native key mask (see EmulatorCore.h). */
enum class DsKey(val bit: Int, val label: String) {
    A(0, "A"), B(1, "B"), SELECT(2, "Select"), START(3, "Start"),
    RIGHT(4, "Droite"), LEFT(5, "Gauche"), UP(6, "Haut"), DOWN(7, "Bas"),
    R(8, "R"), L(9, "L"), X(10, "X"), Y(11, "Y");

    val mask: Int get() = 1 shl bit
}
