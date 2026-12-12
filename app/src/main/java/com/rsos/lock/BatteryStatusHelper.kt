package com.rsos.lock

import android.content.Intent
import android.os.BatteryManager
import kotlin.math.roundToInt

/**
 * Resolves lock-screen battery percentage, charging state label, and progress bar color.
 */
object BatteryStatusHelper {

    enum class ChargingState {
        CHARGING,
        NOT_PLUGGED,
        SUSPENDED
    }

    data class BatteryUiState(
        val percentage: Int,
        val chargingState: ChargingState,
        val statusLabel: String,
        val barColorArgb: Int
    )

    const val LOW_RED_ARGB: Int = 0xFFEF4444.toInt()
    const val MID_AMBER_ARGB: Int = 0xFFF59E0B.toInt()
    const val FULL_GREEN_ARGB: Int = 0xFF22C55E.toInt()
    const val CHARGING_COLOR_ARGB: Int = 0xFF38BDF8.toInt()

    fun fromIntent(intent: Intent?): BatteryUiState {
        if (intent == null) {
            return fromRaw(level = 0, scale = 100, status = BatteryManager.BATTERY_STATUS_UNKNOWN, plugged = 0)
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return fromRaw(level = level, scale = scale, status = status, plugged = plugged)
    }

    fun fromRaw(level: Int, scale: Int, status: Int, plugged: Int): BatteryUiState {
        val percentage = if (level < 0 || scale <= 0) {
            0
        } else {
            ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
        }

        val chargingState = when {
            status == BatteryManager.BATTERY_STATUS_CHARGING -> ChargingState.CHARGING
            plugged != 0 -> ChargingState.SUSPENDED
            else -> ChargingState.NOT_PLUGGED
        }

        val statusLabel = when (chargingState) {
            ChargingState.CHARGING -> "Charging"
            ChargingState.NOT_PLUGGED -> "Not Plugged"
            ChargingState.SUSPENDED -> "Charging Suspended"
        }

        val barColorArgb = resolveBatteryColor(percentage, chargingState)
        return BatteryUiState(
            percentage = percentage,
            chargingState = chargingState,
            statusLabel = statusLabel,
            barColorArgb = barColorArgb
        )
    }

    /**
     * Uses a distinct accent color while actively charging; otherwise interpolates smoothly
     * from red (low) through amber to green (full).
     */
    fun resolveBatteryColor(percentage: Int, chargingState: ChargingState): Int {
        if (chargingState == ChargingState.CHARGING) {
            return CHARGING_COLOR_ARGB
        }

        val clamped = percentage.coerceIn(0, 100)
        return when {
            clamped <= 15 -> LOW_RED_ARGB
            clamped <= 50 -> lerpArgb(LOW_RED_ARGB, MID_AMBER_ARGB, (clamped - 15) / 35f)
            else -> lerpArgb(MID_AMBER_ARGB, FULL_GREEN_ARGB, (clamped - 50) / 50f)
        }
    }

    private fun lerpArgb(startColor: Int, endColor: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val startR = (startColor ushr 16) and 0xFF
        val startG = (startColor ushr 8) and 0xFF
        val startB = startColor and 0xFF

        val endR = (endColor ushr 16) and 0xFF
        val endG = (endColor ushr 8) and 0xFF
        val endB = endColor and 0xFF

        val r = (startR + (endR - startR) * t).roundToInt().coerceIn(0, 255)
        val g = (startG + (endG - startG) * t).roundToInt().coerceIn(0, 255)
        val b = (startB + (endB - startB) * t).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
