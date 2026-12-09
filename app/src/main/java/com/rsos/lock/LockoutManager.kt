package com.rsos.lock

import java.util.Locale

class LockoutManager(
    private val store: LockoutStore,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {

    sealed class AttemptOutcome {
        data class Incorrect(val failedAttempts: Int) : AttemptOutcome()
        data class Warning(val failedAttempts: Int, val attemptsRemaining: Int) : AttemptOutcome()
        data class LockedOut(val failedAttempts: Int, val durationMs: Long) : AttemptOutcome()
    }

    fun getFailedAttempts(): Int = store.failedAttempts

    fun isLockedOut(): Boolean = getRemainingLockoutMs() > 0L

    fun getRemainingLockoutMs(): Long {
        val lockoutUntil = store.lockoutUntilEpochMs
        if (lockoutUntil <= 0L) return 0L

        val now = nowProvider()
        val remaining = lockoutUntil - now
        if (remaining <= 0L) {
            store.lockoutUntilEpochMs = 0L
            return 0L
        }

        // Guard against extreme clock skew across reboots without bypassing normal timers.
        if (remaining > MAX_LOCKOUT_MS) {
            store.lockoutUntilEpochMs = now + MAX_LOCKOUT_MS
            return MAX_LOCKOUT_MS
        }

        return remaining
    }

    fun recordFailedAttempt(): AttemptOutcome {
        val currentRemaining = getRemainingLockoutMs()
        if (currentRemaining > 0L) {
            return AttemptOutcome.LockedOut(store.failedAttempts, currentRemaining)
        }

        val attempts = store.failedAttempts + 1
        store.failedAttempts = attempts

        val lockoutDurationMs = computeLockoutDurationMs(attempts)
        if (lockoutDurationMs > 0L) {
            store.lockoutUntilEpochMs = nowProvider() + lockoutDurationMs
            return AttemptOutcome.LockedOut(attempts, lockoutDurationMs)
        }

        return when (attempts) {
            3 -> AttemptOutcome.Warning(attempts, attemptsRemaining = 2)
            4 -> AttemptOutcome.Warning(attempts, attemptsRemaining = 1)
            else -> AttemptOutcome.Incorrect(attempts)
        }
    }

    fun reset() {
        store.failedAttempts = 0
        store.lockoutUntilEpochMs = 0L
    }

    companion object {
        const val LOCKOUT_TIER_1_ATTEMPTS = 5
        const val LOCKOUT_TIER_2_ATTEMPTS = 10
        const val LOCKOUT_TIER_3_ATTEMPTS = 15

        const val LOCKOUT_TIER_1_MS = 30_000L   // 30 seconds
        const val LOCKOUT_TIER_2_MS = 120_000L  // 2 minutes
        const val LOCKOUT_TIER_3_MS = 300_000L  // 5 minutes (cap)
        const val MAX_LOCKOUT_MS = LOCKOUT_TIER_3_MS

        fun computeLockoutDurationMs(failedAttempts: Int): Long {
            return when {
                failedAttempts >= LOCKOUT_TIER_3_ATTEMPTS -> LOCKOUT_TIER_3_MS
                failedAttempts >= LOCKOUT_TIER_2_ATTEMPTS -> LOCKOUT_TIER_2_MS
                failedAttempts >= LOCKOUT_TIER_1_ATTEMPTS -> LOCKOUT_TIER_1_MS
                else -> 0L
            }
        }

        fun formatCountdown(remainingMs: Long): String {
            val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
