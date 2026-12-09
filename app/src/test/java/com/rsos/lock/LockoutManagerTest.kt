package com.rsos.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LockoutManagerTest {

    private class FakeLockoutStore : LockoutStore {
        override var failedAttempts: Int = 0
        override var lockoutUntilEpochMs: Long = 0L
    }

    @Test
    fun `attempts 1 and 2 are incorrect without lockout and 3 and 4 warn`() {
        var now = 1_000_000L
        val store = FakeLockoutStore()
        val manager = LockoutManager(store) { now }

        assertEquals(LockoutManager.AttemptOutcome.Incorrect(1), manager.recordFailedAttempt())
        assertEquals(LockoutManager.AttemptOutcome.Incorrect(2), manager.recordFailedAttempt())
        assertEquals(LockoutManager.AttemptOutcome.Warning(3, 2), manager.recordFailedAttempt())
        assertEquals(LockoutManager.AttemptOutcome.Warning(4, 1), manager.recordFailedAttempt())
        assertFalse(manager.isLockedOut())
    }

    @Test
    fun `escalating lockouts trigger at 5, 10, and 15 plus attempts capped at 5 minutes`() {
        var now = 10_000_000L
        val store = FakeLockoutStore()
        val manager = LockoutManager(store) { now }

        repeat(4) { manager.recordFailedAttempt() }

        // 5th attempt -> 30s
        val fifth = manager.recordFailedAttempt()
        assertEquals(LockoutManager.AttemptOutcome.LockedOut(5, 30_000L), fifth)
        assertEquals(30_000L, manager.getRemainingLockoutMs())

        // While locked out, new manager instance (simulating reboot) preserves remaining time
        now += 10_000L
        val rebootedManager = LockoutManager(store) { now }
        assertTrue(rebootedManager.isLockedOut())
        assertEquals(20_000L, rebootedManager.getRemainingLockoutMs())

        // Expire 30s lockout, fail up to 10th attempt -> 2m
        now += 25_000L
        assertFalse(rebootedManager.isLockedOut())
        for (attempt in 6..9) {
            val outcome = rebootedManager.recordFailedAttempt()
            assertEquals(LockoutManager.AttemptOutcome.LockedOut(attempt, 30_000L), outcome)
            now += 31_000L
        }

        val tenth = rebootedManager.recordFailedAttempt()
        assertEquals(LockoutManager.AttemptOutcome.LockedOut(10, 120_000L), tenth)

        // Expire 2m lockout, fail up to 15th and 16th attempts -> 5m cap
        now += 121_000L
        for (attempt in 11..14) {
            val outcome = rebootedManager.recordFailedAttempt()
            assertEquals(LockoutManager.AttemptOutcome.LockedOut(attempt, 120_000L), outcome)
            now += 121_000L
        }

        val fifteenth = rebootedManager.recordFailedAttempt()
        assertEquals(LockoutManager.AttemptOutcome.LockedOut(15, 300_000L), fifteenth)
        now += 301_000L
        val sixteenth = rebootedManager.recordFailedAttempt()
        assertEquals(LockoutManager.AttemptOutcome.LockedOut(16, 300_000L), sixteenth)
    }

    @Test
    fun `reset clears failed attempts and lockout timestamp`() {
        val now = 5_000_000L
        val store = FakeLockoutStore()
        val manager = LockoutManager(store) { now }

        repeat(5) { manager.recordFailedAttempt() }
        assertTrue(manager.isLockedOut())

        manager.reset()
        assertFalse(manager.isLockedOut())
        assertEquals(0, manager.getFailedAttempts())
        assertEquals(0L, store.lockoutUntilEpochMs)
    }

    @Test
    fun `formatCountdown rounds up partial seconds cleanly`() {
        assertEquals("00:30", LockoutManager.formatCountdown(30_000L))
        assertEquals("00:30", LockoutManager.formatCountdown(29_100L))
        assertEquals("02:00", LockoutManager.formatCountdown(120_000L))
        assertEquals("05:00", LockoutManager.formatCountdown(300_000L))
        assertEquals("00:00", LockoutManager.formatCountdown(0L))
    }

    @Test
    fun `salted SHA-256 hash produces deterministic digest per salt and differs across salts`() {
        val hashA = SecurityPrefs.hashPinWithSalt("1234", "00112233")
        val hashB = SecurityPrefs.hashPinWithSalt("1234", "00112233")
        val hashOtherSalt = SecurityPrefs.hashPinWithSalt("1234", "ffeeddcc")
        val hashOtherPin = SecurityPrefs.hashPinWithSalt("4321", "00112233")

        assertEquals(64, hashA.length)
        assertEquals(hashA, hashB)
        assertNotEquals(hashA, hashOtherSalt)
        assertNotEquals(hashA, hashOtherPin)
    }
}
