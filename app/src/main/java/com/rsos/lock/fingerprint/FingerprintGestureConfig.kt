package com.rsos.lock.fingerprint

enum class FingerprintGestureType {
    SINGLE_TAP,
    DOUBLE_TAP,
    LONG_TAP
}

enum class FingerprintGestureAction(
    val prefValue: String,
    val label: String
) {
    DISABLED("disabled", "Disabled"),
    WAKE_SCREEN("wake_screen", "Wake Screen"),
    LOCK_SCREEN("lock_screen", "Lock Screen"),
    OPEN_CONTROL_PANEL("open_control_panel", "RSOS Control Panel"),
    SHOW_POWER_OPTIONS("show_power_options", "Power Options"),
    TOGGLE_FLASHLIGHT("toggle_flashlight", "Flashlight"),
    OPEN_APP("open_app", "Open App");

    companion object {
        val SCREEN_OFF_OPTIONS: List<FingerprintGestureAction> = listOf(
            WAKE_SCREEN,
            TOGGLE_FLASHLIGHT,
            DISABLED
        )

        val SCREEN_ON_OPTIONS: List<FingerprintGestureAction> = listOf(
            LOCK_SCREEN,
            OPEN_CONTROL_PANEL,
            SHOW_POWER_OPTIONS,
            TOGGLE_FLASHLIGHT,
            OPEN_APP,
            DISABLED
        )

        fun fromPrefValue(
            value: String?,
            allowed: List<FingerprintGestureAction>,
            default: FingerprintGestureAction
        ): FingerprintGestureAction {
            val match = entries.firstOrNull { it.prefValue == value }
            return if (match != null && match in allowed) match else default
        }
    }
}

data class FingerprintGestureConfig(
    val enabled: Boolean = false,
    val inputNodePath: String = "",
    val longTapThresholdMs: Long = DEFAULT_LONG_TAP_MS,
    val doubleTapWindowMs: Long = DEFAULT_DOUBLE_TAP_MS,
    val screenOffSingleTap: FingerprintGestureAction = FingerprintGestureAction.WAKE_SCREEN,
    val screenOffDoubleTap: FingerprintGestureAction = FingerprintGestureAction.WAKE_SCREEN,
    val screenOnSingleTap: FingerprintGestureAction = FingerprintGestureAction.LOCK_SCREEN,
    val screenOnDoubleTap: FingerprintGestureAction = FingerprintGestureAction.OPEN_CONTROL_PANEL,
    val screenOnLongTap: FingerprintGestureAction = FingerprintGestureAction.SHOW_POWER_OPTIONS,
    val screenOnSingleTapApp: String = "",
    val screenOnDoubleTapApp: String = "",
    val screenOnLongTapApp: String = ""
) {
    val hasValidNodePath: Boolean
        get() = FingerprintEventParser.isValidInputNodePath(inputNodePath)

    val hasAnyScreenOffGesture: Boolean
        get() = screenOffSingleTap != FingerprintGestureAction.DISABLED ||
            screenOffDoubleTap != FingerprintGestureAction.DISABLED

    val hasAnyScreenOnGesture: Boolean
        get() = screenOnSingleTap != FingerprintGestureAction.DISABLED ||
            screenOnDoubleTap != FingerprintGestureAction.DISABLED ||
            screenOnLongTap != FingerprintGestureAction.DISABLED

    val hasAnyGestureEnabled: Boolean
        get() = hasAnyScreenOffGesture || hasAnyScreenOnGesture

    val canRunListener: Boolean
        get() = enabled && hasValidNodePath && hasAnyGestureEnabled

    fun resolveAction(
        isScreenOn: Boolean,
        isInRsosLock: Boolean,
        gesture: FingerprintGestureType
    ): FingerprintGestureAction {
        if (!enabled) return FingerprintGestureAction.DISABLED

        // Inside RSOS Lock while screen is on: ignore all taps to prevent accidental loops.
        if (isScreenOn && isInRsosLock) {
            return FingerprintGestureAction.DISABLED
        }

        return if (!isScreenOn) {
            val action = when (gesture) {
                FingerprintGestureType.SINGLE_TAP -> screenOffSingleTap
                FingerprintGestureType.DOUBLE_TAP -> screenOffDoubleTap
                FingerprintGestureType.LONG_TAP -> FingerprintGestureAction.DISABLED
            }
            // Open App is strictly restricted to Screen-On (Home / Unlocked) mode.
            if (action == FingerprintGestureAction.OPEN_APP) {
                FingerprintGestureAction.DISABLED
            } else {
                action
            }
        } else {
            when (gesture) {
                FingerprintGestureType.SINGLE_TAP -> screenOnSingleTap
                FingerprintGestureType.DOUBLE_TAP -> screenOnDoubleTap
                FingerprintGestureType.LONG_TAP -> screenOnLongTap
            }
        }
    }

    fun resolveAppPackage(gesture: FingerprintGestureType): String {
        return when (gesture) {
            FingerprintGestureType.SINGLE_TAP -> screenOnSingleTapApp
            FingerprintGestureType.DOUBLE_TAP -> screenOnDoubleTapApp
            FingerprintGestureType.LONG_TAP -> screenOnLongTapApp
        }
    }

    fun shouldWaitForDoubleTap(isScreenOn: Boolean, isInRsosLock: Boolean): Boolean {
        if (!enabled) return false
        if (!isScreenOn) {
            return screenOffDoubleTap != FingerprintGestureAction.DISABLED
        }
        if (isInRsosLock) return false
        return screenOnDoubleTap != FingerprintGestureAction.DISABLED
    }

    companion object {
        const val DEBOUNCE_MS = 50L
        const val MIN_LONG_TAP_MS = 400L
        const val MAX_LONG_TAP_MS = 800L
        const val DEFAULT_LONG_TAP_MS = 550L
        const val MIN_DOUBLE_TAP_MS = 200L
        const val MAX_DOUBLE_TAP_MS = 400L
        const val DEFAULT_DOUBLE_TAP_MS = 280L
        const val THRESHOLD_STEP_MS = 10L
    }
}
