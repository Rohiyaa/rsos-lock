package com.rsos.lock.fingerprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.PriorityQueue

class FingerprintGestureDetectorTest {

    private class FakeScheduler : FingerprintGestureDetector.TimerScheduler {
        var nowMs: Long = 0L

        private data class ScheduledTask(
            val triggerAtMs: Long,
            val id: Long,
            val action: () -> Unit,
            var cancelled: Boolean = false
        )

        private var nextId = 0L
        private val queue = PriorityQueue(compareBy<ScheduledTask> { it.triggerAtMs }.thenBy { it.id })

        override fun schedule(delayMs: Long, task: () -> Unit): FingerprintGestureDetector.Cancellable {
            val entry = ScheduledTask(
                triggerAtMs = nowMs + delayMs,
                id = nextId++,
                action = task
            )
            queue.add(entry)
            return object : FingerprintGestureDetector.Cancellable {
                override fun cancel() {
                    entry.cancelled = true
                }
            }
        }

        fun advanceBy(deltaMs: Long) {
            val targetMs = nowMs + deltaMs
            while (true) {
                val next = queue.peek() ?: break
                if (next.cancelled) {
                    queue.poll()
                    continue
                }
                if (next.triggerAtMs > targetMs) break
                queue.poll()
                nowMs = next.triggerAtMs
                next.action()
            }
            nowMs = targetMs
        }
    }

    @Test
    fun `default config resolves exact state-aware mapping from spec`() {
        val cfg = FingerprintGestureConfig(
            enabled = true,
            inputNodePath = "/dev/input/event4"
        )

        // Screen Off
        assertEquals(
            FingerprintGestureAction.WAKE_SCREEN,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, FingerprintGestureType.SINGLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.WAKE_SCREEN,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, FingerprintGestureType.DOUBLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, FingerprintGestureType.LONG_TAP)
        )

        // Screen On (Home / Unlocked)
        assertEquals(
            FingerprintGestureAction.LOCK_SCREEN,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = false, FingerprintGestureType.SINGLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.OPEN_CONTROL_PANEL,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = false, FingerprintGestureType.DOUBLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.SHOW_POWER_OPTIONS,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = false, FingerprintGestureType.LONG_TAP)
        )

        // Screen On (Inside RSOS Lock) -> all ignored
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = true, FingerprintGestureType.SINGLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = true, FingerprintGestureType.DOUBLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = true, FingerprintGestureType.LONG_TAP)
        )
    }

    @Test
    fun `default config is disabled and detects screen-off gesture toggle`() {
        val defaultCfg = FingerprintGestureConfig()
        assertFalse(defaultCfg.enabled)
        assertFalse(defaultCfg.canRunListener)
        assertTrue(defaultCfg.hasAnyScreenOffGesture)

        val noScreenOff = defaultCfg.copy(
            enabled = true,
            inputNodePath = "/dev/input/event4",
            screenOffSingleTap = FingerprintGestureAction.DISABLED,
            screenOffDoubleTap = FingerprintGestureAction.DISABLED
        )
        assertFalse(noScreenOff.hasAnyScreenOffGesture)
        assertTrue(noScreenOff.canRunListener)
    }

    @Test
    fun `flashlight is offered in both modes while open app is screen-on only`() {
        assertTrue(FingerprintGestureAction.TOGGLE_FLASHLIGHT in FingerprintGestureAction.SCREEN_OFF_OPTIONS)
        assertTrue(FingerprintGestureAction.TOGGLE_FLASHLIGHT in FingerprintGestureAction.SCREEN_ON_OPTIONS)
        assertFalse(FingerprintGestureAction.OPEN_APP in FingerprintGestureAction.SCREEN_OFF_OPTIONS)
        assertTrue(FingerprintGestureAction.OPEN_APP in FingerprintGestureAction.SCREEN_ON_OPTIONS)

        val cfg = FingerprintGestureConfig(
            enabled = true,
            inputNodePath = "/dev/input/event4",
            screenOffSingleTap = FingerprintGestureAction.TOGGLE_FLASHLIGHT,
            screenOffDoubleTap = FingerprintGestureAction.OPEN_APP,
            screenOnSingleTap = FingerprintGestureAction.OPEN_APP,
            screenOnDoubleTap = FingerprintGestureAction.TOGGLE_FLASHLIGHT,
            screenOnLongTap = FingerprintGestureAction.OPEN_APP,
            screenOnSingleTapApp = "com.example.camera",
            screenOnLongTapApp = "com.example.notes"
        )

        // Flashlight resolves when screen is off or unlocked screen-on, ignored inside lock
        assertEquals(
            FingerprintGestureAction.TOGGLE_FLASHLIGHT,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, FingerprintGestureType.SINGLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.TOGGLE_FLASHLIGHT,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = false, FingerprintGestureType.DOUBLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = true, FingerprintGestureType.DOUBLE_TAP)
        )

        // Open App is strictly blocked when screen is off or inside lock
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, FingerprintGestureType.DOUBLE_TAP)
        )
        assertEquals(
            FingerprintGestureAction.DISABLED,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = true, FingerprintGestureType.SINGLE_TAP)
        )

        // Open App resolves with per-gesture package when screen is on and unlocked
        assertEquals(
            FingerprintGestureAction.OPEN_APP,
            cfg.resolveAction(isScreenOn = true, isInRsosLock = false, FingerprintGestureType.SINGLE_TAP)
        )
        assertEquals("com.example.camera", cfg.resolveAppPackage(FingerprintGestureType.SINGLE_TAP))
        assertEquals("com.example.notes", cfg.resolveAppPackage(FingerprintGestureType.LONG_TAP))
    }

    @Test
    fun `shouldWaitForDoubleTap respects screen-off double tap and lock state`() {
        val disabledMaster = FingerprintGestureConfig(enabled = false)
        assertFalse(disabledMaster.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = true))
        assertFalse(disabledMaster.shouldWaitForDoubleTap(isScreenOn = true, isInRsosLock = false))

        val enabledDefaults = FingerprintGestureConfig(enabled = true)
        assertTrue(enabledDefaults.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = true))
        assertTrue(enabledDefaults.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = false))
        assertTrue(enabledDefaults.shouldWaitForDoubleTap(isScreenOn = true, isInRsosLock = false))
        assertFalse(enabledDefaults.shouldWaitForDoubleTap(isScreenOn = true, isInRsosLock = true))

        val offDoubleDisabled = enabledDefaults.copy(
            screenOffDoubleTap = FingerprintGestureAction.DISABLED
        )
        assertFalse(offDoubleDisabled.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = true))
        assertTrue(offDoubleDisabled.shouldWaitForDoubleTap(isScreenOn = true, isInRsosLock = false))

        val onDoubleDisabled = enabledDefaults.copy(
            screenOnDoubleTap = FingerprintGestureAction.DISABLED
        )
        assertTrue(onDoubleDisabled.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = true))
        assertFalse(onDoubleDisabled.shouldWaitForDoubleTap(isScreenOn = true, isInRsosLock = false))
    }

    @Test
    fun `screen-off double tap resolves flashlight without triggering single tap`() {
        val cfg = FingerprintGestureConfig(
            enabled = true,
            inputNodePath = "/dev/input/event4",
            screenOffSingleTap = FingerprintGestureAction.WAKE_SCREEN,
            screenOffDoubleTap = FingerprintGestureAction.TOGGLE_FLASHLIGHT
        )
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { cfg },
            shouldWaitForDoubleTap = { cfg.shouldWaitForDoubleTap(isScreenOn = false, isInRsosLock = true) },
            onGesture = { emitted.add(it) }
        )

        // Two taps within window -> DOUBLE_TAP -> TOGGLE_FLASHLIGHT
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)
        scheduler.advanceBy(120L)
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)

        assertEquals(listOf(FingerprintGestureType.DOUBLE_TAP), emitted)
        assertEquals(
            FingerprintGestureAction.TOGGLE_FLASHLIGHT,
            cfg.resolveAction(isScreenOn = false, isInRsosLock = true, emitted.single())
        )
        scheduler.advanceBy(500L)
        assertEquals(listOf(FingerprintGestureType.DOUBLE_TAP), emitted)
    }

    @Test
    fun `single tap dispatches immediately when double tap window is not needed`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true) },
            shouldWaitForDoubleTap = { false },
            onGesture = { emitted.add(it) }
        )

        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(100L)
        detector.onEvent(RawTouchEvent.UP)

        assertEquals(listOf(FingerprintGestureType.SINGLE_TAP), emitted)
    }

    @Test
    fun `single tap waits for double tap window when enabled`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, doubleTapWindowMs = 280L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(90L)
        detector.onEvent(RawTouchEvent.UP)

        scheduler.advanceBy(279L)
        assertTrue(emitted.isEmpty())

        scheduler.advanceBy(1L)
        assertEquals(listOf(FingerprintGestureType.SINGLE_TAP), emitted)
    }

    @Test
    fun `double tap emits immediately on second release and cancels single tap`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, doubleTapWindowMs = 280L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        // First tap
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)

        // Second tap within 280 ms window
        scheduler.advanceBy(140L)
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)

        assertEquals(listOf(FingerprintGestureType.DOUBLE_TAP), emitted)

        // Advancing further must not emit a delayed single tap
        scheduler.advanceBy(500L)
        assertEquals(listOf(FingerprintGestureType.DOUBLE_TAP), emitted)
    }

    @Test
    fun `long tap fires on timeout while held and release does not emit single tap`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, longTapThresholdMs = 550L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(549L)
        assertTrue(emitted.isEmpty())

        scheduler.advanceBy(1L)
        assertEquals(listOf(FingerprintGestureType.LONG_TAP), emitted)

        scheduler.advanceBy(200L)
        detector.onEvent(RawTouchEvent.UP)
        scheduler.advanceBy(400L)
        assertEquals(listOf(FingerprintGestureType.LONG_TAP), emitted)
    }

    @Test
    fun `holding second tap past threshold fires long tap instead of double tap`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, longTapThresholdMs = 550L, doubleTapWindowMs = 280L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)

        scheduler.advanceBy(120L)
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(550L)
        assertEquals(listOf(FingerprintGestureType.LONG_TAP), emitted)

        detector.onEvent(RawTouchEvent.UP)
        scheduler.advanceBy(400L)
        assertEquals(listOf(FingerprintGestureType.LONG_TAP), emitted)
    }

    @Test
    fun `bounce noise under 50ms is ignored`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true) },
            shouldWaitForDoubleTap = { false },
            onGesture = { emitted.add(it) }
        )

        // Too-short press glitch
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(20L)
        detector.onEvent(RawTouchEvent.UP)
        scheduler.advanceBy(500L)
        assertTrue(emitted.isEmpty())

        // Valid tap followed immediately (<50ms) by bounce DOWN
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(100L)
        detector.onEvent(RawTouchEvent.UP)
        assertEquals(listOf(FingerprintGestureType.SINGLE_TAP), emitted)

        scheduler.advanceBy(20L)
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(100L)
        detector.onEvent(RawTouchEvent.UP)
        assertEquals(listOf(FingerprintGestureType.SINGLE_TAP), emitted)
    }

    @Test
    fun `bounce glitch during double tap wait does not swallow first single tap`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, doubleTapWindowMs = 280L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        // Valid first tap
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(80L)
        detector.onEvent(RawTouchEvent.UP)

        // Noise glitch 100ms later lasting 15ms
        scheduler.advanceBy(100L)
        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(15L)
        detector.onEvent(RawTouchEvent.UP)

        assertTrue(emitted.isEmpty())
        scheduler.advanceBy(200L)
        assertEquals(listOf(FingerprintGestureType.SINGLE_TAP), emitted)
    }

    @Test
    fun `reset cancels pending timers cleanly`() {
        val scheduler = FakeScheduler()
        val emitted = mutableListOf<FingerprintGestureType>()
        val detector = FingerprintGestureDetector(
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            getConfig = { FingerprintGestureConfig(enabled = true, longTapThresholdMs = 550L, doubleTapWindowMs = 280L) },
            shouldWaitForDoubleTap = { true },
            onGesture = { emitted.add(it) }
        )

        detector.onEvent(RawTouchEvent.DOWN)
        scheduler.advanceBy(300L)
        detector.reset()
        scheduler.advanceBy(1000L)
        assertTrue(emitted.isEmpty())
    }
}
