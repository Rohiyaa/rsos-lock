package com.rsos.lock

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BatteryStatusHelperTest {

    @Test
    fun `maps charging, not plugged, and suspended states correctly`() {
        val charging = BatteryStatusHelper.fromRaw(
            level = 45,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_USB
        )
        assertEquals(45, charging.percentage)
        assertEquals(BatteryStatusHelper.ChargingState.CHARGING, charging.chargingState)
        assertEquals("Charging", charging.statusLabel)
        assertEquals(BatteryStatusHelper.CHARGING_COLOR_ARGB, charging.barColorArgb)

        val notPlugged = BatteryStatusHelper.fromRaw(
            level = 15,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = 0
        )
        assertEquals(15, notPlugged.percentage)
        assertEquals(BatteryStatusHelper.ChargingState.NOT_PLUGGED, notPlugged.chargingState)
        assertEquals("Not Plugged", notPlugged.statusLabel)
        assertEquals(BatteryStatusHelper.LOW_RED_ARGB, notPlugged.barColorArgb)

        val suspended = BatteryStatusHelper.fromRaw(
            level = 80,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_NOT_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_AC
        )
        assertEquals(80, suspended.percentage)
        assertEquals(BatteryStatusHelper.ChargingState.SUSPENDED, suspended.chargingState)
        assertEquals("Charging Suspended", suspended.statusLabel)

        val fullPlugged = BatteryStatusHelper.fromRaw(
            level = 100,
            scale = 100,
            status = BatteryManager.BATTERY_STATUS_FULL,
            plugged = BatteryManager.BATTERY_PLUGGED_AC
        )
        assertEquals(100, fullPlugged.percentage)
        assertEquals(BatteryStatusHelper.ChargingState.SUSPENDED, fullPlugged.chargingState)
        assertEquals("Charging Suspended", fullPlugged.statusLabel)
        assertEquals(BatteryStatusHelper.FULL_GREEN_ARGB, fullPlugged.barColorArgb)
    }

    @Test
    fun `battery color transitions red to amber to green and charging differs`() {
        val low = BatteryStatusHelper.resolveBatteryColor(10, BatteryStatusHelper.ChargingState.NOT_PLUGGED)
        val mid = BatteryStatusHelper.resolveBatteryColor(50, BatteryStatusHelper.ChargingState.NOT_PLUGGED)
        val full = BatteryStatusHelper.resolveBatteryColor(100, BatteryStatusHelper.ChargingState.NOT_PLUGGED)
        val chargingAt50 = BatteryStatusHelper.resolveBatteryColor(50, BatteryStatusHelper.ChargingState.CHARGING)
        val chargingAt100 = BatteryStatusHelper.resolveBatteryColor(100, BatteryStatusHelper.ChargingState.CHARGING)

        assertEquals(BatteryStatusHelper.LOW_RED_ARGB, low)
        assertEquals(BatteryStatusHelper.MID_AMBER_ARGB, mid)
        assertEquals(BatteryStatusHelper.FULL_GREEN_ARGB, full)
        assertNotEquals(mid, chargingAt50)
        assertNotEquals(full, chargingAt100)
        assertEquals(chargingAt50, chargingAt100)
    }

    @Test
    fun `clamps invalid scale or out of range battery levels safely`() {
        val invalid = BatteryStatusHelper.fromRaw(level = -1, scale = 0, status = 0, plugged = 0)
        assertEquals(0, invalid.percentage)
        assertEquals("Not Plugged", invalid.statusLabel)

        val scaled = BatteryStatusHelper.fromRaw(level = 50, scale = 200, status = 0, plugged = 0)
        assertEquals(25, scaled.percentage)
    }
}
