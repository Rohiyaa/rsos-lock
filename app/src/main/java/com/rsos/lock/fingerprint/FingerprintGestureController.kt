package com.rsos.lock.fingerprint

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.rsos.lock.SecurityPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference

/**
 * Persistent fingerprint capacitive-button listener hosted inside [com.rsos.lock.LockMonitorService].
 *
 * Design guarantees:
 * - Single blocking reader child process (`su -c "exec getevent -lt /dev/input/eventX"`)
 *   to avoid Android 12+ phantom process kills and achieve zero polling.
 * - Zero permanent wake locks (relies on kernel wakeup interrupts for screen-off taps).
 * - Immediate tear-down when master toggle is off or node path is invalid.
 * - Automatically pauses on screen-off when all screen-off gestures are disabled.
 * - Live reload via [SharedPreferences.OnSharedPreferenceChangeListener].
 * - Exponential backoff restart if the reader shell dies unexpectedly.
 */
class FingerprintGestureController(
    private val context: Context
) {

    private val appContext = context.applicationContext
    private val securityPrefs = SecurityPrefs.getInstance(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val activeProcess = AtomicReference<Process?>(null)
    @Volatile
    private var readerJob: Job? = null
    @Volatile
    private var activeNodePath: String? = null

    @Volatile
    private var currentConfig: FingerprintGestureConfig = securityPrefs.getFingerprintGestureConfig()

    @Volatile
    private var isScreenInteractiveState: Boolean = queryScreenInteractive()

    @Volatile
    private var isStarted = false

    private val scheduler = object : FingerprintGestureDetector.TimerScheduler {
        override fun schedule(delayMs: Long, task: () -> Unit): FingerprintGestureDetector.Cancellable {
            val runnable = Runnable { task() }
            mainHandler.postDelayed(runnable, delayMs)
            return object : FingerprintGestureDetector.Cancellable {
                override fun cancel() {
                    mainHandler.removeCallbacks(runnable)
                }
            }
        }
    }

    private val detector = FingerprintGestureDetector(
        scheduler = scheduler,
        clockMs = { SystemClock.elapsedRealtime() },
        getConfig = { currentConfig },
        shouldWaitForDoubleTap = {
            currentConfig.shouldWaitForDoubleTap(
                isScreenOn = queryScreenInteractive(),
                isInRsosLock = isInRsosLock()
            )
        },
        onGesture = { gesture ->
            dispatchGesture(gesture)
        }
    )

    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in SecurityPrefs.FINGERPRINT_PREF_KEYS) {
            mainHandler.post {
                reloadConfigAndSync()
            }
        }
    }

    fun start() {
        if (isStarted) {
            reloadConfigAndSync()
            return
        }
        isStarted = true
        isScreenInteractiveState = queryScreenInteractive()
        FingerprintActionExecutor.registerTorchObserver(appContext)
        securityPrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
        reloadConfigAndSync()
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        securityPrefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
        FingerprintActionExecutor.unregisterTorchObserver(appContext)
        stopReader()
        detector.reset()
        scope.cancel()
    }

    fun onScreenOff() {
        isScreenInteractiveState = false
        detector.reset()
        syncReaderLifecycle()
    }

    fun onScreenOn() {
        isScreenInteractiveState = true
        detector.reset()
        syncReaderLifecycle()
    }

    private fun reloadConfigAndSync() {
        currentConfig = securityPrefs.getFingerprintGestureConfig()
        detector.reset()
        syncReaderLifecycle()
    }

    private fun shouldReaderRun(): Boolean {
        if (!isStarted) return false
        val cfg = currentConfig
        if (!cfg.canRunListener) return false
        // Pause reader completely during screen-off when no screen-off gestures are enabled.
        if (!isScreenInteractiveState && !cfg.hasAnyScreenOffGesture) {
            return false
        }
        return true
    }

    private fun syncReaderLifecycle() {
        if (!shouldReaderRun()) {
            stopReader()
            return
        }

        val targetNode = currentConfig.inputNodePath.trim()
        if (readerJob?.isActive == true && activeNodePath == targetNode) {
            return
        }

        stopReader()
        startReader(targetNode)
    }

    private fun startReader(nodePath: String) {
        if (!FingerprintEventParser.isValidInputNodePath(nodePath)) return
        activeNodePath = nodePath

        readerJob = scope.launch {
            var retryDelayMs = INITIAL_RETRY_DELAY_MS

            while (isActive && shouldReaderRun() && activeNodePath == nodePath) {
                val startedAtMs = SystemClock.elapsedRealtime()
                var process: Process? = null

                try {
                    // `exec` replaces the su subshell with getevent directly so only a single
                    // child process exists and destroying it terminates getevent cleanly.
                    process = ProcessBuilder("su", "-c", "exec getevent -lt $nodePath")
                        .redirectErrorStream(true)
                        .start()
                    activeProcess.set(process)

                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        while (isActive && shouldReaderRun() && activeNodePath == nodePath) {
                            val line = reader.readLine() ?: break
                            val rawEvent = FingerprintEventParser.parseEventLine(line) ?: continue
                            mainHandler.post {
                                if (shouldReaderRun()) {
                                    detector.onEvent(rawEvent)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Process killed, root revoked, or node temporarily unavailable.
                } finally {
                    activeProcess.compareAndSet(process, null)
                    try {
                        process?.destroyForcibly()
                    } catch (_: Exception) {
                    }
                }

                if (!isActive || !shouldReaderRun() || activeNodePath != nodePath) {
                    break
                }

                val uptimeMs = SystemClock.elapsedRealtime() - startedAtMs
                retryDelayMs = if (uptimeMs >= STABLE_RUN_RESET_MS) {
                    INITIAL_RETRY_DELAY_MS
                } else {
                    (retryDelayMs * 2L).coerceAtMost(MAX_RETRY_DELAY_MS)
                }

                delay(retryDelayMs)
            }
        }
    }

    private fun stopReader() {
        activeNodePath = null
        val job = readerJob
        readerJob = null
        job?.cancel()

        val proc = activeProcess.getAndSet(null)
        if (proc != null) {
            try {
                proc.destroyForcibly()
            } catch (_: Exception) {
            }
        }
    }

    private fun dispatchGesture(gesture: FingerprintGestureType) {
        val cfg = currentConfig
        if (!cfg.enabled) return

        val isScreenOn = queryScreenInteractive()
        val inRsosLock = isInRsosLock()
        val action = cfg.resolveAction(
            isScreenOn = isScreenOn,
            isInRsosLock = inRsosLock,
            gesture = gesture
        )
        if (action == FingerprintGestureAction.DISABLED) return

        val targetAppPackage = if (action == FingerprintGestureAction.OPEN_APP) {
            cfg.resolveAppPackage(gesture)
        } else {
            null
        }
        FingerprintActionExecutor.execute(appContext, action, targetAppPackage)
    }

    private fun queryScreenInteractive(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    private fun isInRsosLock(): Boolean {
        return securityPrefs.isLocked
    }

    companion object {
        private const val INITIAL_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 15_000L
        private const val STABLE_RUN_RESET_MS = 30_000L
    }
}
