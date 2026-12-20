package com.rsos.lock.fingerprint

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.rsos.lock.LauncherUtils
import com.rsos.lock.LockMonitorService
import com.rsos.lock.MainActivity
import com.rsos.lock.RootPropertyHelper
import com.rsos.lock.SecurityPrefs

/**
 * Executes state-resolved fingerprint gesture actions using native Android APIs first
 * and minimal root shell fallbacks where required.
 */
object FingerprintActionExecutor {

    private const val WAKE_LOCK_TAG = "rsoslock:fingerprint_wake"
    private const val WAKE_LOCK_TIMEOUT_MS = 200L
    private const val SLEEP_KEYEVENT_DELAY_MS = 80L
    private const val KEYCODE_SLEEP = 223
    private const val KEYCODE_WAKEUP = 224

    private val mainHandler = Handler(Looper.getMainLooper())
    private val torchLock = Any()

    @Volatile
    private var torchCameraId: String? = null

    @Volatile
    private var isTorchOn: Boolean = false

    @Volatile
    private var torchCallbackRegistered: Boolean = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) {
                isTorchOn = enabled
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                isTorchOn = false
            }
        }
    }

    /**
     * Optional hook for an enabled AccessibilityService if one is added in the future.
     */
    @Volatile
    var accessibilityGlobalActionProvider: ((Int) -> Boolean)? = null

    fun registerTorchObserver(context: Context) {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        synchronized(torchLock) {
            if (torchCallbackRegistered) return
            val camId = torchCameraId ?: findTorchCameraId(cm).also { torchCameraId = it }
            if (camId == null) return
            try {
                cm.registerTorchCallback(torchCallback, mainHandler)
                torchCallbackRegistered = true
            } catch (_: Exception) {
            }
        }
    }

    fun unregisterTorchObserver(context: Context) {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        synchronized(torchLock) {
            if (!torchCallbackRegistered) return
            try {
                cm.unregisterTorchCallback(torchCallback)
            } catch (_: Exception) {
            }
            torchCallbackRegistered = false
        }
    }

    fun execute(
        context: Context,
        action: FingerprintGestureAction,
        targetAppPackage: String? = null
    ) {
        val appContext = context.applicationContext
        when (action) {
            FingerprintGestureAction.DISABLED -> Unit
            FingerprintGestureAction.WAKE_SCREEN -> wakeScreen(appContext)
            FingerprintGestureAction.LOCK_SCREEN -> lockScreen(appContext)
            FingerprintGestureAction.OPEN_CONTROL_PANEL -> openControlPanel(appContext)
            FingerprintGestureAction.SHOW_POWER_OPTIONS -> showPowerOptions()
            FingerprintGestureAction.TOGGLE_FLASHLIGHT -> toggleFlashlight(appContext)
            FingerprintGestureAction.OPEN_APP -> openConfiguredApp(appContext, targetAppPackage)
        }
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun wakeScreen(context: Context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        var wakeTriggered = false

        if (pm != null) {
            try {
                val wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    WAKE_LOCK_TAG
                )
                wakeLock.setReferenceCounted(false)
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
                wakeTriggered = true
            } catch (_: Exception) {
                wakeTriggered = false
            }
        }

        // Fallback to root KEYCODE_WAKEUP if WakeLock failed or display stayed non-interactive.
        if (!wakeTriggered) {
            RootPropertyHelper.sendKeyEventAsync(KEYCODE_WAKEUP)
        } else if (pm != null) {
            mainHandler.postDelayed({
                if (!pm.isInteractive) {
                    RootPropertyHelper.sendKeyEventAsync(KEYCODE_WAKEUP)
                }
            }, WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun lockScreen(context: Context) {
        SecurityPrefs.getInstance(context).isLocked = true
        RootPropertyHelper.setLockedPropertyAsync(true)
        LockMonitorService.syncOverlayGuards(context, suspendTemporarily = false)
        LockMonitorService.launchLockScreen(context, showPowerWarning = false)
        // Brief delay lets MainActivity begin staging before turning the panel off.
        mainHandler.postDelayed({
            RootPropertyHelper.sendKeyEventAsync(KEYCODE_SLEEP)
        }, SLEEP_KEYEVENT_DELAY_MS)
    }

    private fun openControlPanel(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(LockMonitorService.EXTRA_OPEN_CONTROL_PANEL, true)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun showPowerOptions() {
        val handledByAccessibility = accessibilityGlobalActionProvider?.invoke(
            AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
        ) == true
        if (!handledByAccessibility) {
            RootPropertyHelper.showPowerOptionsAsync()
        }
    }

    private fun toggleFlashlight(context: Context) {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val camId = synchronized(torchLock) {
            torchCameraId ?: findTorchCameraId(cm).also { torchCameraId = it }
        } ?: return

        if (!torchCallbackRegistered) {
            registerTorchObserver(context)
        }

        val nextState = !isTorchOn
        try {
            cm.setTorchMode(camId, nextState)
            isTorchOn = nextState
        } catch (_: Exception) {
            // Camera may be actively in use or torch unsupported.
        }
    }

    private fun openConfiguredApp(context: Context, packageName: String?) {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return
        LauncherUtils.launchAppByPackage(context, pkg)
    }

    private fun findTorchCameraId(cameraManager: CameraManager): String? {
        return try {
            var fallbackId: String? = null
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id
                }
                if (fallbackId == null) {
                    fallbackId = id
                }
            }
            fallbackId
        } catch (_: Exception) {
            null
        }
    }
}
