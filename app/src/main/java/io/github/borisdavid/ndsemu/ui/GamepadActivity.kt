/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.input.Binding
import io.github.borisdavid.ndsemu.input.InputMap

/**
 * Gamepad button mapping. Tap a row, then press the gamepad button to use for
 * it. While waiting, every key goes to the mapping (so the gamepad's own
 * buttons can be chosen, even BACK-like ones).
 */
class GamepadActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var map: InputMap
    private lateinit var status: TextView
    private val rows = mutableMapOf<Binding, Button>()
    private var waitingFor: Binding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        map = settings.inputMap
        val pad = (16 * resources.displayMetrics.density).toInt()

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 2)
        }
        list.addView(TextView(this).apply {
            text = getString(R.string.gamepad_title)
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        status = TextView(this).apply {
            text = getString(R.string.gamepad_help)
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, pad / 2, 0, pad)
        }
        list.addView(status)

        for (binding in Binding.all) {
            val row = Button(this).apply {
                isAllCaps = false
                setOnClickListener { startWaiting(binding) }
                setOnLongClickListener {
                    map.clear(binding)
                    save()
                    true
                }
            }
            rows[binding] = row
            list.addView(row)
        }
        list.addView(Button(this).apply {
            text = getString(R.string.gamepad_reset)
            setOnClickListener {
                map = InputMap.default()
                save()
            }
        })
        setContentView(ScrollView(this).apply { addView(list) })
        refresh()
    }

    private fun startWaiting(binding: Binding) {
        waitingFor = binding
        status.text = getString(R.string.gamepad_waiting, binding.label)
        status.setTextColor(Color.YELLOW)
    }

    private fun stopWaiting() {
        waitingFor = null
        status.text = getString(R.string.gamepad_help)
        status.setTextColor(Color.LTGRAY)
    }

    private fun save() {
        settings.inputMap = map
        refresh()
    }

    private fun refresh() {
        for ((binding, row) in rows) {
            val keys = map.keysFor(binding)
            val keyText = if (keys.isEmpty()) getString(R.string.gamepad_none) else keys.joinToString(", ", transform = InputMap::keyName)
            row.text = "${binding.label} : $keyText"
        }
    }

    private fun assign(keyCode: Int) {
        val binding = waitingFor ?: return
        map.bind(keyCode, binding)
        stopWaiting()
        save()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (waitingFor == null) return super.dispatchKeyEvent(event)
        // The phone's own back button cancels; anything else is the answer.
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.device?.isVirtual != false) {
            if (event.action == KeyEvent.ACTION_UP) stopWaiting()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) assign(event.keyCode)
        return true
    }

    /** Analog triggers: offered as L2 / R2. */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (waitingFor != null && event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK) {
            val lt = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
            val rt = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
            when {
                lt > 0.5f -> assign(KeyEvent.KEYCODE_BUTTON_L2)
                rt > 0.5f -> assign(KeyEvent.KEYCODE_BUTTON_R2)
            }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }
}
