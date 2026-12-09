package com.rsos.lock

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object RootPropertyHelper {

    const val PROP_RSOS_LOCKED = "persist.rsos.locked"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "rsos-root-prop").apply { isDaemon = true }
    }

    @Volatile
    private var rootAvailableCache: Boolean? = null

    @Volatile
    private var lastRootLaunchElapsedMs = 0L

    fun isRootConfirmedAvailable(): Boolean = rootAvailableCache == true

    fun isRootKnownUnavailable(): Boolean = rootAvailableCache == false

    fun setLockedPropertyAsync(locked: Boolean, onComplete: ((Boolean) -> Unit)? = null) {
        if (rootAvailableCache == false) {
            if (onComplete != null) mainHandler.post { onComplete(false) }
            return
        }
        val value = if (locked) "1" else "0"
        executor.execute {
            val success = runSuCommand("setprop $PROP_RSOS_LOCKED $value")
            if (onComplete != null) {
                mainHandler.post { onComplete(success) }
            }
        }
    }

    fun checkRootAvailableAsync(onResult: (Boolean) -> Unit) {
        executor.execute {
            val available = runSuCommand("id", forceProbe = true)
            mainHandler.post { onResult(available) }
        }
    }

    fun collapseStatusBarAsync() {
        if (rootAvailableCache == false) return
        executor.execute {
            if (!runSuCommand("cmd statusbar collapse")) {
                if (rootAvailableCache != false) {
                    runSuCommand("service call statusbar 2")
                }
            }
        }
    }

    fun clearStatusBarDisableFlagsAsync() {
        if (rootAvailableCache == false) return
        executor.execute {
            runSuCommand("cmd statusbar disable-for-setup false")
        }
    }

    fun launchMainActivityAsRootAsync(showPowerWarning: Boolean = false) {
        if (rootAvailableCache != true) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRootLaunchElapsedMs < 500L) return
        lastRootLaunchElapsedMs = now

        val warnExtra = if (showPowerWarning) " --ez ${LockMonitorService.EXTRA_SHOW_POWER_WARNING} true" else ""
        val cmd = "am start -f 0x30020000 -n com.rsos.lock/.MainActivity --ez ${LockMonitorService.EXTRA_LOCK_ENGAGE} true$warnExtra"
        executor.execute {
            runSuCommand(cmd)
        }
    }

    /**
     * Inspects current window focus as root when MainActivity loses focus while locked,
     * dismissing Power Options (GlobalActions), collapsing NotificationShade, or snapping
     * back from Recents (Launcher) immediately.
     */
    fun handleLostFocusAsRootAsync(
        blockNotificationShade: Boolean,
        onPowerMenuDismissed: () -> Unit,
        onRecentsDetected: () -> Unit
    ) {
        if (rootAvailableCache != true) return
        executor.execute {
            val focusOutput = runSuCommandWithOutput("dumpsys window displays | grep mCurrentFocus") ?: return@execute
            when {
                focusOutput.contains("ActionsDialog", ignoreCase = true) ||
                    focusOutput.contains("GlobalActions", ignoreCase = true) ||
                    focusOutput.contains("Shutdown", ignoreCase = true) -> {
                    runSuCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
                    mainHandler.post { onPowerMenuDismissed() }
                }

                focusOutput.contains("NotificationShade", ignoreCase = true) && blockNotificationShade -> {
                    runSuCommand("cmd statusbar collapse")
                }

                focusOutput.contains("Launcher", ignoreCase = true) ||
                    focusOutput.contains("Recents", ignoreCase = true) -> {
                    mainHandler.post { onRecentsDetected() }
                }
            }
        }
    }

    private fun runSuCommand(command: String, forceProbe: Boolean = false): Boolean {
        if (!forceProbe && rootAvailableCache == false) return false
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                rootAvailableCache = false
                false
            } else {
                val ok = process.exitValue() == 0
                rootAvailableCache = ok
                ok
            }
        } catch (_: Exception) {
            rootAvailableCache = false
            false
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun runSuCommandWithOutput(command: String): String? {
        if (rootAvailableCache == false) return null
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                rootAvailableCache = false
                null
            } else if (process.exitValue() == 0) {
                rootAvailableCache = true
                output
            } else {
                rootAvailableCache = false
                null
            }
        } catch (_: Exception) {
            rootAvailableCache = false
            null
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
    }
}
