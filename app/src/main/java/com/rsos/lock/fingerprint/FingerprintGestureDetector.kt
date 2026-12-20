package com.rsos.lock.fingerprint

/**
 * Pure event-driven gesture state machine for capacitive fingerprint sensor taps.
 *
 * Uses one-shot delayed callbacks via [TimerScheduler] (cancelled immediately on the
 * opposite event) — no polling loops or periodic timers.
 */
class FingerprintGestureDetector(
    private val scheduler: TimerScheduler,
    private val clockMs: () -> Long,
    private val getConfig: () -> FingerprintGestureConfig,
    private val shouldWaitForDoubleTap: () -> Boolean,
    private val onGesture: (FingerprintGestureType) -> Unit
) {

    interface Cancellable {
        fun cancel()
    }

    interface TimerScheduler {
        fun schedule(delayMs: Long, task: () -> Unit): Cancellable
    }

    private var isPressed = false
    private var longTapFired = false
    private var awaitingSecondTap = false
    private var pressDownTimeMs = 0L
    private var firstTapUpTimeMs = 0L
    private var lastUpTimeMs = -FingerprintGestureConfig.DEBOUNCE_MS

    private var longTapTimer: Cancellable? = null
    private var singleTapTimer: Cancellable? = null

    fun onEvent(event: RawTouchEvent) {
        when (event) {
            RawTouchEvent.DOWN -> handleDown()
            RawTouchEvent.UP -> handleUp()
        }
    }

    fun reset() {
        cancelLongTapTimer()
        cancelSingleTapTimer()
        isPressed = false
        longTapFired = false
        awaitingSecondTap = false
    }

    private fun handleDown() {
        val now = clockMs()
        if (isPressed) return
        if (now - lastUpTimeMs < FingerprintGestureConfig.DEBOUNCE_MS) {
            // Bounce noise immediately following release.
            return
        }

        // If a pending single-tap window is open, cancel it right away so it cannot
        // falsely fire while the user performs or holds the second tap.
        cancelSingleTapTimer()

        val config = getConfig()
        isPressed = true
        longTapFired = false
        pressDownTimeMs = now

        val thresholdMs = config.longTapThresholdMs.coerceIn(
            FingerprintGestureConfig.MIN_LONG_TAP_MS,
            FingerprintGestureConfig.MAX_LONG_TAP_MS
        )
        longTapTimer = scheduler.schedule(thresholdMs) {
            longTapTimer = null
            if (isPressed && !longTapFired) {
                longTapFired = true
                awaitingSecondTap = false
                onGesture(FingerprintGestureType.LONG_TAP)
            }
        }
    }

    private fun handleUp() {
        val now = clockMs()
        if (!isPressed) return

        cancelLongTapTimer()
        isPressed = false
        val heldDurationMs = now - pressDownTimeMs
        lastUpTimeMs = now

        if (longTapFired) {
            longTapFired = false
            awaitingSecondTap = false
            return
        }

        if (heldDurationMs < FingerprintGestureConfig.DEBOUNCE_MS) {
            // Short contact glitch / bounce noise — ignore the glitch itself.
            if (awaitingSecondTap) {
                val windowMs = getConfig().doubleTapWindowMs.coerceIn(
                    FingerprintGestureConfig.MIN_DOUBLE_TAP_MS,
                    FingerprintGestureConfig.MAX_DOUBLE_TAP_MS
                )
                val remainingMs = windowMs - (now - firstTapUpTimeMs)
                if (remainingMs > 0L) {
                    singleTapTimer = scheduler.schedule(remainingMs) {
                        singleTapTimer = null
                        if (awaitingSecondTap && !isPressed) {
                            awaitingSecondTap = false
                            onGesture(FingerprintGestureType.SINGLE_TAP)
                        }
                    }
                } else {
                    awaitingSecondTap = false
                    onGesture(FingerprintGestureType.SINGLE_TAP)
                }
            }
            return
        }

        if (awaitingSecondTap) {
            awaitingSecondTap = false
            cancelSingleTapTimer()
            onGesture(FingerprintGestureType.DOUBLE_TAP)
            return
        }

        if (shouldWaitForDoubleTap()) {
            val windowMs = getConfig().doubleTapWindowMs.coerceIn(
                FingerprintGestureConfig.MIN_DOUBLE_TAP_MS,
                FingerprintGestureConfig.MAX_DOUBLE_TAP_MS
            )
            awaitingSecondTap = true
            firstTapUpTimeMs = now
            singleTapTimer = scheduler.schedule(windowMs) {
                singleTapTimer = null
                if (awaitingSecondTap && !isPressed) {
                    awaitingSecondTap = false
                    onGesture(FingerprintGestureType.SINGLE_TAP)
                }
            }
        } else {
            onGesture(FingerprintGestureType.SINGLE_TAP)
        }
    }

    private fun cancelLongTapTimer() {
        longTapTimer?.cancel()
        longTapTimer = null
    }

    private fun cancelSingleTapTimer() {
        singleTapTimer?.cancel()
        singleTapTimer = null
    }
}
