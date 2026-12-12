/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runs the emulator at the DS's native speed on a dedicated thread.
 *
 * Input can be set from any thread; everything that touches [NativeCore]
 * happens on this thread. Each finished frame is handed to [onFrame] (still on
 * this thread) as 256x384 ARGB pixels: top screen then bottom screen.
 */
class EmulationThread(
    private val createCore: () -> NativeCore,
    private val onFrame: (IntArray) -> Unit,
    private val onError: (String) -> Unit,
    /** Emulated frames per second, about once a second (emulation thread). */
    private val onFps: (Int) -> Unit = {},
) {
    companion object {
        private const val TAG = "EmulationThread"
        const val SAMPLE_RATE = 48000
        // The DS refreshes its screens 59.8261 times per second.
        private const val FRAME_NANOS = (1_000_000_000.0 / 59.8261).toLong()
    }

    private val lock = ReentrantLock()
    private val pausedCondition = lock.newCondition()
    private var thread: Thread? = null
    @Volatile private var quit = false
    @Volatile private var paused = false
    private val pendingTasks = ArrayDeque<(NativeCore) -> Unit>()

    private val virtualKeys = AtomicInteger(0)
    private val hardwareKeys = AtomicInteger(0)
    private val axisKeys = AtomicInteger(0)
    // Packed touch state: -1 = released, otherwise (x shl 16) or y in DS pixels.
    private val touch = AtomicInteger(-1)

    fun setVirtualKeys(mask: Int) = virtualKeys.set(mask)
    fun setHardwareKey(bit: Int, down: Boolean) {
        hardwareKeys.updateAndGet { if (down) it or (1 shl bit) else it and (1 shl bit).inv() }
    }
    /** D-pad directions from analog sticks / hats. */
    fun setAxisKeys(mask: Int) = axisKeys.set(mask)
    fun setTouch(x: Int, y: Int) = touch.set((x shl 16) or (y and 0xFFFF))
    fun releaseTouch() = touch.set(-1)

    /** 1 = normal speed, N = N times faster, 0 = as fast as the phone can. */
    @Volatile var speed = 1

    /**
     * In a multiplayer party: how many frames this console may run ahead of
     * the clock. The consoles wait for each other at every wireless exchange;
     * a console sleeping until its next frame would answer late and slow the
     * other one down. With some lead it is already waiting for the other's
     * message instead (answering as soon as it arrives), and the long-run
     * speed stays normal.
     */
    @Volatile var multiplayerLead = 0

    /** Runs [task] on the emulation thread before the next frame. */
    fun post(task: (NativeCore) -> Unit) {
        lock.withLock {
            pendingTasks.addLast(task)
            pausedCondition.signalAll()
        }
    }

    fun start() {
        if (thread != null) return
        quit = false
        thread = Thread(::run, "Emulation").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun setPaused(value: Boolean) {
        lock.withLock {
            paused = value
            pausedCondition.signalAll()
        }
    }

    /** Stops the thread, writes the save file and frees the emulator. */
    fun stopAndJoin() {
        lock.withLock {
            quit = true
            pausedCondition.signalAll()
        }
        thread?.join()
        thread = null
    }

    private fun run() {
        val core = try {
            createCore()
        } catch (t: Throwable) {
            Log.e(TAG, "Cannot create emulator", t)
            onError(t.message ?: t.toString())
            return
        }

        val audio = createAudioTrack()
        val pixels = IntArray(NativeCore.FRAMEBUFFER_PIXELS)
        // Up to ~4 frames worth of stereo samples per read.
        val samples = ShortArray(4096 * 2)
        var lastTouch = -1
        var wasPaused = false
        var nextFrame = System.nanoTime()
        var lastPresent = 0L
        var fpsFrames = 0
        var fpsStart = System.nanoTime()

        try {
            audio?.play()
            while (true) {
                // Pending tasks and pause handling.
                val tasks = lock.withLock {
                    // Sleep while paused (once the pause has been handled below).
                    while (!quit && paused && wasPaused && pendingTasks.isEmpty()) {
                        pausedCondition.await()
                    }
                    val t = pendingTasks.toList()
                    pendingTasks.clear()
                    t
                }
                // Tasks posted just before stopping (e.g. the automatic save
                // state when leaving the game) still run.
                tasks.forEach { it(core) }
                if (quit) break

                if (paused) {
                    if (!wasPaused) {
                        // Entering pause: make sure the save is on disk.
                        core.flushSave()
                        audio?.pause()
                        wasPaused = true
                    }
                    continue
                }
                if (wasPaused) {
                    wasPaused = false
                    audio?.play()
                    nextFrame = System.nanoTime()
                }

                if (!core.isRunning) {
                    Thread.sleep(16)
                    continue
                }

                core.setKeys(virtualKeys.get() or hardwareKeys.get() or axisKeys.get())
                val t = touch.get()
                if (t != lastTouch) {
                    if (t < 0) core.releaseTouch() else core.touch(t ushr 16, t and 0xFFFF)
                    lastTouch = t
                }

                val currentSpeed = speed
                core.runFrame()
                // Drawing waits for the display, so when running faster than
                // the display only show about one frame per refresh.
                val beforePresent = System.nanoTime()
                if (currentSpeed == 1 || beforePresent - lastPresent >= FRAME_NANOS) {
                    if (core.copyFramebuffer(pixels)) onFrame(pixels)
                    lastPresent = beforePresent
                }

                // While fast-forwarding, the extra sound simply doesn't fit in
                // the buffer and is dropped (non-blocking write).
                val n = core.readAudio(samples)
                if (n > 0 && audio != null) {
                    audio.write(samples, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING)
                }

                fpsFrames++
                val sinceFps = System.nanoTime() - fpsStart
                if (sinceFps >= 1_000_000_000L) {
                    onFps((fpsFrames * 1_000_000_000L / sinceFps).toInt())
                    fpsFrames = 0
                    fpsStart = System.nanoTime()
                }

                // Frame pacing: sleep until the next DS frame is due. If we are
                // more than a few frames late (slow phone), don't try to catch up.
                if (currentSpeed == 0) {
                    nextFrame = System.nanoTime()
                    continue
                }
                val frameNanos = FRAME_NANOS / currentSpeed
                nextFrame += frameNanos
                val now = System.nanoTime()
                val wait = nextFrame - now - multiplayerLead * frameNanos
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                } else if (nextFrame - now < -4 * frameNanos) {
                    nextFrame = now
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Emulation crashed", t)
            onError(t.message ?: t.toString())
        } finally {
            try {
                core.flushSave()
            } finally {
                core.destroy()
                audio?.release()
            }
        }
    }

    private fun createAudioTrack(): AudioTrack? = try {
        val minSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
        )
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minSize * 2, 48000 * 4 / 10)) // >= 100 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    } catch (t: Throwable) {
        Log.w(TAG, "No audio output", t)
        null
    }
}
