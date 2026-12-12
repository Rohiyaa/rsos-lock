package com.rsos.lock

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom

interface LockoutStore {
    var failedAttempts: Int
    var lockoutUntilEpochMs: Long
}

class SecurityPrefs private constructor(context: Context) : LockoutStore {

    // Device-protected storage ensures availability during LOCKED_BOOT_COMPLETED (Direct Boot).
    private val prefs: SharedPreferences = context.applicationContext
        .createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cachedIsLocked: Boolean = prefs.getBoolean(KEY_IS_LOCKED, true)

    var isLocked: Boolean
        get() = cachedIsLocked
        set(value) {
            cachedIsLocked = value
            prefs.edit().putBoolean(KEY_IS_LOCKED, value).commit()
        }

    var blockNotificationPanelOnLock: Boolean
        get() = prefs.getBoolean(KEY_BLOCK_NOTIFICATION_PANEL, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BLOCK_NOTIFICATION_PANEL, value).commit()
        }

    var faceRecognitionEnabled: Boolean
        get() = prefs.getBoolean(KEY_FACE_RECOGNITION_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_FACE_RECOGNITION_ENABLED, value).apply()
        }

    var showLockScreenTime: Boolean
        get() = prefs.getBoolean(KEY_SHOW_LOCK_SCREEN_TIME, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_LOCK_SCREEN_TIME, value).apply()
        }

    var use24HourTimeFormat: Boolean
        get() = prefs.getBoolean(KEY_USE_24_HOUR_TIME_FORMAT, true)
        set(value) {
            prefs.edit().putBoolean(KEY_USE_24_HOUR_TIME_FORMAT, value).apply()
        }

    var showBatteryProgressBar: Boolean
        get() = prefs.getBoolean(KEY_SHOW_BATTERY_PROGRESS_BAR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_BATTERY_PROGRESS_BAR, value).apply()
        }

    var showBatteryPercentage: Boolean
        get() = prefs.getBoolean(KEY_SHOW_BATTERY_PERCENTAGE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_BATTERY_PERCENTAGE, value).apply()
        }

    var showBatteryChargingStatus: Boolean
        get() = prefs.getBoolean(KEY_SHOW_BATTERY_CHARGING_STATUS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_BATTERY_CHARGING_STATUS, value).apply()
        }

    override var failedAttempts: Int
        get() = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)
        set(value) {
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).commit()
        }

    override var lockoutUntilEpochMs: Long
        get() = prefs.getLong(KEY_LOCKOUT_UNTIL_EPOCH_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LOCKOUT_UNTIL_EPOCH_MS, value).commit()
        }

    fun hasPin(): Boolean {
        val hash = prefs.getString(KEY_PIN_HASH, null)
        val salt = prefs.getString(KEY_PIN_SALT, null)
        return !hash.isNullOrEmpty() && !salt.isNullOrEmpty()
    }

    fun getPinLength(): Int {
        return prefs.getInt(KEY_PIN_LENGTH, DEFAULT_PIN_LENGTH).coerceIn(MIN_PIN_LENGTH, MAX_PIN_LENGTH)
    }

    fun setPin(pin: String): Boolean {
        if (pin.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH || !pin.all { it.isDigit() }) {
            return false
        }
        val saltBytes = ByteArray(SALT_BYTES_LENGTH).also { SecureRandom().nextBytes(it) }
        val saltHex = saltBytes.toHexString()
        val hashHex = hashPinWithSalt(pin, saltHex)

        prefs.edit()
            .putString(KEY_PIN_SALT, saltHex)
            .putString(KEY_PIN_HASH, hashHex)
            .putInt(KEY_PIN_LENGTH, pin.length)
            .commit()
        return true
    }

    fun verifyPin(inputPin: String): Boolean {
        if (inputPin.isEmpty()) return false
        val saltHex = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val storedHashHex = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val computedHashHex = hashPinWithSalt(inputPin, saltHex)
        return MessageDigest.isEqual(
            storedHashHex.toByteArray(Charsets.UTF_8),
            computedHashHex.toByteArray(Charsets.UTF_8)
        )
    }

    fun clearPin() {
        prefs.edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_LENGTH)
            .commit()
    }

    fun getTargetLauncher(): String? {
        return prefs.getString(KEY_TARGET_LAUNCHER_PACKAGE, null)
    }

    fun setTargetLauncher(packageName: String) {
        prefs.edit().putString(KEY_TARGET_LAUNCHER_PACKAGE, packageName).apply()
    }

    fun clearTargetLauncher() {
        prefs.edit().remove(KEY_TARGET_LAUNCHER_PACKAGE).apply()
    }

    companion object {
        private const val PREFS_NAME = "rsos_lock_security_prefs"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_LENGTH = "pin_length"
        private const val KEY_TARGET_LAUNCHER_PACKAGE = "target_launcher_package"
        private const val KEY_IS_LOCKED = "is_locked"
        private const val KEY_BLOCK_NOTIFICATION_PANEL = "block_notification_panel_on_lock"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_EPOCH_MS = "lockout_until_epoch_ms"
        private const val KEY_FACE_RECOGNITION_ENABLED = "face_recognition_enabled"
        private const val KEY_SHOW_LOCK_SCREEN_TIME = "show_lock_screen_time"
        private const val KEY_USE_24_HOUR_TIME_FORMAT = "use_24_hour_time_format"
        private const val KEY_SHOW_BATTERY_PROGRESS_BAR = "show_battery_progress_bar"
        private const val KEY_SHOW_BATTERY_PERCENTAGE = "show_battery_percentage"
        private const val KEY_SHOW_BATTERY_CHARGING_STATUS = "show_battery_charging_status"

        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 6
        private const val DEFAULT_PIN_LENGTH = 4
        private const val SALT_BYTES_LENGTH = 16

        @Volatile
        private var instance: SecurityPrefs? = null

        fun getInstance(context: Context): SecurityPrefs {
            return instance ?: synchronized(this) {
                instance ?: SecurityPrefs(context).also { instance = it }
            }
        }

        internal fun hashPinWithSalt(pin: String, saltHex: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val payload = "$saltHex:$pin".toByteArray(Charsets.UTF_8)
            return digest.digest(payload).toHexString()
        }

        private fun ByteArray.toHexString(): String {
            return joinToString("") { "%02x".format(it) }
        }
    }
}
