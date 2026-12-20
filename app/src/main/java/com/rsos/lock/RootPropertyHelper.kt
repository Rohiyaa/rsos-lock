package com.rsos.lock

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.rsos.lock.fingerprint.FingerprintEventParser
import com.rsos.lock.fingerprint.InputDeviceCandidate
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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

    fun sendKeyEventAsync(keyCode: Int) {
        if (rootAvailableCache == false) return
        executor.execute {
            runSuCommand("input keyevent $keyCode")
        }
    }

    fun showPowerOptionsAsync() {
        if (rootAvailableCache == false) return
        executor.execute {
            runSuCommand("input keyevent --longpress 26")
        }
    }

    fun detectInputDevicesAsync(onResult: (List<InputDeviceCandidate>, Boolean) -> Unit) {
        executor.execute {
            val output = runSuCommandWithOutput("getevent -lp", forceProbe = true)
            if (output == null) {
                mainHandler.post { onResult(emptyList(), false) }
            } else {
                val candidates = FingerprintEventParser.parseDeviceCandidates(output)
                mainHandler.post { onResult(candidates, true) }
            }
        }
    }

    /**
     * Validates that [nodePath] exists and listens for a single raw input event for up to
     * [timeoutMs] milliseconds to confirm the fingerprint sensor node.
     *
     * Runs on its own short-lived daemon thread so it never blocks [executor].
     */
    fun testInputNodeForTapAsync(
        nodePath: String,
        timeoutMs: Long = 5000L,
        onStatus: (String) -> Unit,
        onComplete: (confirmed: Boolean, message: String) -> Unit
    ): () -> Unit {
        val cleaned = nodePath.trim()
        if (!FingerprintEventParser.isValidInputNodePath(cleaned)) {
            mainHandler.post {
                onComplete(false, "Invalid path. Use format /dev/input/eventX.")
            }
            return {}
        }

        val cancelled = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val activeProcess = AtomicReference<Process?>(null)

        val worker = Thread({
            // Step 1: verify node exists and is readable under root
            val exists = try {
                val checkProc = ProcessBuilder("su", "-c", "test -e $cleaned")
                    .redirectErrorStream(true)
                    .start()
                val done = checkProc.waitFor(2, TimeUnit.SECONDS)
                if (!done) {
                    checkProc.destroyForcibly()
                    false
                } else {
                    val ok = checkProc.exitValue() == 0
                    if (ok) rootAvailableCache = true
                    ok
                }
            } catch (_: Exception) {
                rootAvailableCache = false
                false
            }

            if (cancelled.get()) return@Thread

            if (!exists) {
                finished.set(true)
                mainHandler.post {
                    onComplete(
                        false,
                        "Cannot access $cleaned. Verify path and grant root in Magisk."
                    )
                }
                return@Thread
            }

            mainHandler.post {
                onStatus("Node found. Tap the fingerprint sensor within ${timeoutMs / 1000}s...")
            }

            val timeoutRunnable = Runnable {
                if (!finished.getAndSet(true) && !cancelled.getAndSet(true)) {
                    try {
                        activeProcess.get()?.destroyForcibly()
                    } catch (_: Exception) {
                    }
                    onComplete(
                        false,
                        "Node exists, but no tap event was detected within ${timeoutMs / 1000}s."
                    )
                }
            }
            mainHandler.postDelayed(timeoutRunnable, timeoutMs)

            try {
                val proc = ProcessBuilder("su", "-c", "exec getevent -lt $cleaned")
                    .redirectErrorStream(true)
                    .start()
                activeProcess.set(proc)

                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    while (!cancelled.get()) {
                        val line = reader.readLine() ?: break
                        val event = FingerprintEventParser.parseEventLine(line)
                        if (event != null) {
                            if (!finished.getAndSet(true)) {
                                mainHandler.removeCallbacks(timeoutRunnable)
                                proc.destroyForcibly()
                                mainHandler.post {
                                    onComplete(true, "✓ Confirmed! Detected ${event.name} on $cleaned")
                                }
                            }
                            return@Thread
                        }
                    }
                }
            } catch (_: Exception) {
                // Handled below if not cancelled
            } finally {
                mainHandler.removeCallbacks(timeoutRunnable)
                try {
                    activeProcess.get()?.destroyForcibly()
                } catch (_: Exception) {
                }
            }

            if (!finished.getAndSet(true) && !cancelled.get()) {
                mainHandler.post {
                    onComplete(false, "Event stream closed unexpectedly for $cleaned.")
                }
            }
        }, "rsos-fp-node-test").apply {
            isDaemon = true
            start()
        }

        return {
            if (cancelled.compareAndSet(false, true)) {
                finished.set(true)
                try {
                    activeProcess.get()?.destroyForcibly()
                } catch (_: Exception) {
                }
                worker.interrupt()
            }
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

    private fun runSuCommandWithOutput(command: String, forceProbe: Boolean = false): String? {
        if (!forceProbe && rootAvailableCache == false) return null
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(3, TimeUnit.SECONDS)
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
