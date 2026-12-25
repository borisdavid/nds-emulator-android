/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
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
    /**
     * About once a second (emulation thread): emulated frames per second, and
     * the average time in ms a frame took to compute (sleep excluded).
     */
    private val onFps: (fps: Int, calcMs: Float, waitMs: Float) -> Unit = { _, _, _ -> },
    /** Asks Android to keep the CPU fast for these threads (see PerformanceBoost). */
    private val createBoost: (threadIds: IntArray, targetNanos: Long) -> PerformanceBoost? = { _, _ -> null },
) {
    companion object {
        private const val TAG = "EmulationThread"
        const val SAMPLE_RATE = 48000
        // The DS refreshes its screens 59.8261 times per second.
        private const val FRAME_NANOS = (1_000_000_000.0 / 59.8261).toLong()
        // The 3D renderer thread exists once the game has run a little.
        private const val BOOST_AFTER_FRAMES = 60
        // "As fast as possible": draw one frame in this many.
        private const val MAX_SPEED_PERIOD = 4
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

    /** Lets go of every button and the touch screen (the game went to the background). */
    fun releaseAllInput() {
        virtualKeys.set(0)
        hardwareKeys.set(0)
        axisKeys.set(0)
        touch.set(-1)
    }

    /** Silences the game without pausing it (it runs in the background). */
    @Volatile var muted = false

    /** 1 = normal speed, N = N times faster, 0 = as fast as the phone can. */
    @Volatile var speed = 1

    /**
     * Frames this console may run ahead of the clock. Used by a console that
     * is a wireless client in a running exchange: instead of sleeping until
     * its next frame (and answering the host's messages late), it goes on and
     * waits for the host's next message, answering as soon as it arrives. The
     * host keeps both consoles at normal speed.
     */
    @Volatile var lead = 0

    /** Fast-forward leaves undrawn the frames that won't be shown. */
    @Volatile var frameSkip = true

    /** Whether the JIT recompiler is really in use (known once the game started). */
    @Volatile var jitActive = false
        private set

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

        var renderPeriod = 1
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
        var busyNanos = 0L
        var waitNanos = 0L
        var runningFrames = 0
        var boost: PerformanceBoost? = null
        var boostSpeed = 1
        var wasMuted = false

        try {
            audio?.play()
            while (true) {
                // Pending tasks and pause handling.
                val tasks = lock.withLock {
                    // Sleep while paused (once the pause has been handled below).
                    while (!quit && paused && wasPaused && pendingTasks.isEmpty()) {
                        pausedCondition.await()
                    }
                    if (pendingTasks.isEmpty()) {
                        emptyList()
                    } else {
                        val t = pendingTasks.toList()
                        pendingTasks.clear()
                        t
                    }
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

                val frameStart = System.nanoTime()
                val waitedBefore = core.netWaitMicros
                core.setKeys(virtualKeys.get() or hardwareKeys.get() or axisKeys.get())
                val t = touch.get()
                if (t != lastTouch) {
                    if (t < 0) core.releaseTouch() else core.touch(t ushr 16, t and 0xFFFF)
                    lastTouch = t
                }

                val currentSpeed = speed
                // Fast-forward: frames that won't reach the screen are not
                // drawn (×3: one in three), most of the work of a frame.
                val period = when {
                    !frameSkip || currentSpeed == 1 -> 1
                    currentSpeed == 0 -> MAX_SPEED_PERIOD
                    else -> currentSpeed
                }
                if (period != renderPeriod) {
                    core.setRenderPeriod(period)
                    renderPeriod = period
                }
                core.runFrame()
                // Only show about one frame per display refresh.
                val beforePresent = System.nanoTime()
                val drawn = period == 1 || core.lastFrameDrawn
                if (drawn && (currentSpeed == 1 || period > 1 || beforePresent - lastPresent >= FRAME_NANOS)) {
                    if (core.copyFramebuffer(pixels)) onFrame(pixels)
                    lastPresent = beforePresent
                }

                // While fast-forwarding, the extra sound simply doesn't fit in
                // the buffer and is dropped (non-blocking write).
                val n = core.readAudio(samples)
                if (muted != wasMuted) {
                    wasMuted = muted
                    audio?.setVolume(if (wasMuted) 0f else 1f)
                }
                if (n > 0 && audio != null) {
                    audio.write(samples, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING)
                }

                val busy = System.nanoTime() - frameStart
                // Time spent waiting for the other console: not work.
                val waited = ((core.netWaitMicros - waitedBefore) * 1000).coerceIn(0, busy)
                busyNanos += busy
                waitNanos += waited
                fpsFrames++
                val sinceFps = System.nanoTime() - fpsStart
                if (sinceFps >= 1_000_000_000L) {
                    onFps(
                        (fpsFrames * 1_000_000_000L / sinceFps).toInt(),
                        (busyNanos - waitNanos) / 1_000_000f / fpsFrames,
                        waitNanos / 1_000_000f / fpsFrames,
                    )
                    fpsFrames = 0
                    busyNanos = 0
                    waitNanos = 0
                    fpsStart = System.nanoTime()
                }

                if (runningFrames == BOOST_AFTER_FRAMES - 1) jitActive = core.jitEnabled
                if (boost == null && ++runningFrames == BOOST_AFTER_FRAMES) {
                    val ids = intArrayOf(Process.myTid()) + NativeCore.workerThreadIds()
                    boost = createBoost(ids, FRAME_NANOS)
                    boostSpeed = 1
                }
                boost?.let {
                    if (currentSpeed != boostSpeed && currentSpeed > 0) {
                        it.setTarget(FRAME_NANOS / currentSpeed)
                        boostSpeed = currentSpeed
                    }
                    // Only the computing time: counting the waits for the
                    // other phone made Android run the CPU flat out, and the
                    // phone heat up (and slow down) over a long party.
                    it.reportFrame(busy - waited)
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
                val wait = nextFrame - now - lead * frameNanos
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
                boost?.close()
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
