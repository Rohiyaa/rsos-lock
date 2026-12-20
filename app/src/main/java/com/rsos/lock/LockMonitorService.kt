package com.rsos.lock

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.rsos.lock.fingerprint.FingerprintGestureController

class LockMonitorService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var fingerprintGestureController: FingerprintGestureController
    private var systemEventReceiver: BroadcastReceiver? = null
    private var topNotificationBlockerView: View? = null
    private var bottomGestureBlockerView: View? = null
    private var fullScreenEscapeShieldView: View? = null

    @Volatile
    private var isTemporarilySuspended = false
    private var isWatchdogScheduled = false
    private var lastLockLaunchElapsedMs = 0L

    private val escapeWatchdogRunnable = object : Runnable {
        override fun run() {
            isWatchdogScheduled = false
            val prefs = SecurityPrefs.getInstance(this@LockMonitorService)
            if (!prefs.isLocked || isTemporarilySuspended || !isScreenInteractive()) {
                removeFullScreenEscapeShield()
                return
            }

            if (!MainActivity.isForegroundActive) {
                attachFullScreenEscapeShield()
                val now = SystemClock.elapsedRealtime()
                if (now - lastLockLaunchElapsedMs >= LAUNCH_COOLDOWN_MS) {
                    lastLockLaunchElapsedMs = now
                    launchLockScreen(this@LockMonitorService, showPowerWarning = false)
                    RootPropertyHelper.launchMainActivityAsRootAsync(showPowerWarning = false)
                }
                scheduleEscapeWatchdog(WATCHDOG_INTERVAL_MS)
            } else {
                removeFullScreenEscapeShield()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        startForeground(FOREGROUND_NOTIFICATION_ID, buildForegroundNotification())
        registerSystemEventReceiver()
        fingerprintGestureController = FingerprintGestureController(this)
        fingerprintGestureController.start()
        RootPropertyHelper.clearStatusBarDisableFlagsAsync()
        syncOverlayGuardsInternal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(FOREGROUND_NOTIFICATION_ID, buildForegroundNotification())
        val prefs = SecurityPrefs.getInstance(this)
        if (prefs.isLocked) {
            RootPropertyHelper.setLockedPropertyAsync(true)
        }

        when (intent?.action) {
            ACTION_SCHEDULE_ESCAPE_CHECK -> {
                isTemporarilySuspended = false
                if (prefs.isLocked && isScreenInteractive() && !MainActivity.isForegroundActive) {
                    // Immediately cover Recents/other apps at 0ms while MainActivity returns to front
                    attachFullScreenEscapeShield()
                    scheduleEscapeWatchdog(INITIAL_ESCAPE_CHECK_DELAY_MS)
                }
                syncOverlayGuardsInternal()
            }

            ACTION_SYNC_OVERLAY_GUARDS -> {
                isTemporarilySuspended = intent.getBooleanExtra(EXTRA_SUSPEND_GUARDS, false)
                syncOverlayGuardsInternal()
            }

            else -> {
                isTemporarilySuspended = false
                syncOverlayGuardsInternal()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        scheduleImmediateRestart()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelEscapeWatchdog()
        unregisterSystemEventReceiver()
        if (::fingerprintGestureController.isInitialized) {
            fingerprintGestureController.stop()
        }
        removeAllOverlayGuards()
        RootPropertyHelper.clearStatusBarDisableFlagsAsync()
    }

    private fun registerSystemEventReceiver() {
        if (systemEventReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val ctx = context ?: return
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isTemporarilySuspended = false
                        SecurityPrefs.getInstance(ctx).isLocked = true
                        RootPropertyHelper.setLockedPropertyAsync(true)
                        if (::fingerprintGestureController.isInitialized) {
                            fingerprintGestureController.onScreenOff()
                        }
                        syncOverlayGuardsInternal()
                        // Stage MainActivity immediately on SCREEN_OFF to prevent 1-frame launcher flash on wake
                        lastLockLaunchElapsedMs = SystemClock.elapsedRealtime()
                        launchLockScreen(ctx, showPowerWarning = false)
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        if (::fingerprintGestureController.isInitialized) {
                            fingerprintGestureController.onScreenOn()
                        }
                        if (SecurityPrefs.getInstance(ctx).isLocked) {
                            isTemporarilySuspended = false
                            RootPropertyHelper.setLockedPropertyAsync(true)
                            syncOverlayGuardsInternal()
                            lastLockLaunchElapsedMs = SystemClock.elapsedRealtime()
                            launchLockScreen(ctx, showPowerWarning = false)
                            if (!MainActivity.isForegroundActive) {
                                scheduleEscapeWatchdog(WATCHDOG_INTERVAL_MS)
                            }
                        } else {
                            cancelEscapeWatchdog()
                            removeAllOverlayGuards()
                        }
                    }

                    ACTION_POWER_LONG_PRESS -> {
                        if (SecurityPrefs.getInstance(ctx).isLocked) {
                            RootPropertyHelper.setLockedPropertyAsync(true)
                            if (!MainActivity.isForegroundActive) {
                                launchLockScreen(ctx, showPowerWarning = true)
                                RootPropertyHelper.launchMainActivityAsRootAsync(showPowerWarning = true)
                            }
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(ACTION_POWER_LONG_PRESS)
        }

        ContextCompat.registerReceiver(
            this,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        systemEventReceiver = receiver
    }

    private fun unregisterSystemEventReceiver() {
        systemEventReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
            systemEventReceiver = null
        }
    }

    private fun syncOverlayGuardsInternal() {
        val prefs = SecurityPrefs.getInstance(this)
        if (!prefs.isLocked || isTemporarilySuspended) {
            cancelEscapeWatchdog()
            removeAllOverlayGuards()
            return
        }

        if (MainActivity.isForegroundActive || !isScreenInteractive()) {
            cancelEscapeWatchdog()
            removeFullScreenEscapeShield()
        } else {
            attachFullScreenEscapeShield()
            scheduleEscapeWatchdog(INITIAL_ESCAPE_CHECK_DELAY_MS)
        }

        if (!Settings.canDrawOverlays(this)) {
            removeTopNotificationBlocker()
            removeBottomGestureBlocker()
            return
        }

        if (prefs.blockNotificationPanelOnLock) {
            attachTopNotificationBlocker()
        } else {
            removeTopNotificationBlocker()
        }

        attachBottomGestureBlocker()
    }

    private fun scheduleEscapeWatchdog(delayMs: Long) {
        if (isWatchdogScheduled) return
        isWatchdogScheduled = true
        mainHandler.postDelayed(escapeWatchdogRunnable, delayMs)
    }

    private fun cancelEscapeWatchdog() {
        isWatchdogScheduled = false
        mainHandler.removeCallbacks(escapeWatchdogRunnable)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFullScreenEscapeShield() {
        if (fullScreenEscapeShieldView != null || !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val shield = View(this).apply {
            setBackgroundColor(Color.parseColor("#0A0B0E"))
            setOnTouchListener { _, _ ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastLockLaunchElapsedMs >= LAUNCH_COOLDOWN_MS) {
                    lastLockLaunchElapsedMs = now
                    launchLockScreen(this@LockMonitorService, showPowerWarning = false)
                    RootPropertyHelper.launchMainActivityAsRootAsync(showPowerWarning = false)
                }
                true
            }
        }
        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.OPAQUE
        )
        try {
            wm.addView(shield, params)
            fullScreenEscapeShieldView = shield
        } catch (_: Exception) {
        }
    }

    private fun removeFullScreenEscapeShield() {
        fullScreenEscapeShieldView?.let { view ->
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            try {
                wm?.removeViewImmediate(view)
            } catch (_: Exception) {
            }
            fullScreenEscapeShieldView = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTopNotificationBlocker() {
        if (topNotificationBlockerView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val heightPx = getStatusBarHeightPx() + dpToPx(12)

        val view = View(this).apply {
            setOnTouchListener { _, _ ->
                RootPropertyHelper.collapseStatusBarAsync()
                true
            }
        }
        val params = createEdgeOverlayParams(Gravity.TOP or Gravity.START, heightPx)
        try {
            wm.addView(view, params)
            topNotificationBlockerView = view
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBottomGestureBlocker() {
        if (bottomGestureBlockerView != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val heightPx = dpToPx(22)

        val view = View(this).apply {
            setOnTouchListener { _, _ -> true }
        }
        val params = createEdgeOverlayParams(Gravity.BOTTOM or Gravity.START, heightPx)
        try {
            wm.addView(view, params)
            bottomGestureBlockerView = view
        } catch (_: Exception) {
        }
    }

    private fun createEdgeOverlayParams(gravity: Int, heightPx: Int): WindowManager.LayoutParams {
        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
        }
    }

    private fun removeTopNotificationBlocker() {
        topNotificationBlockerView?.let { view ->
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            try {
                wm?.removeViewImmediate(view)
            } catch (_: Exception) {
            }
            topNotificationBlockerView = null
        }
    }

    private fun removeBottomGestureBlocker() {
        bottomGestureBlockerView?.let { view ->
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            try {
                wm?.removeViewImmediate(view)
            } catch (_: Exception) {
            }
            bottomGestureBlockerView = null
        }
    }

    private fun removeAllOverlayGuards() {
        removeFullScreenEscapeShield()
        removeTopNotificationBlocker()
        removeBottomGestureBlocker()
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    private fun getStatusBarHeightPx(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else dpToPx(28)
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }

    private fun scheduleImmediateRestart() {
        val restartIntent = Intent(applicationContext, LockMonitorService::class.java)
        val pendingIntent = PendingIntent.getForegroundService(
            applicationContext,
            RESTART_REQUEST_CODE,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmManager = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAtElapsed = SystemClock.elapsedRealtime() + 500L
        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsed,
                pendingIntent
            )
        } catch (_: Exception) {
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAtElapsed,
                pendingIntent
            )
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val persistentChannel = NotificationChannel(
            CHANNEL_ID_SECURITY_LAYER,
            CHANNEL_NAME_SECURITY_LAYER,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent monitor keeping RSOS Lock active across screen off/on"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(persistentChannel)

        val fallbackAlertChannel = NotificationChannel(
            CHANNEL_ID_WAKE_FALLBACK,
            "RSOS Lock Wake Fallback",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Fallback lock screen trigger when overlay permission is not yet granted"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(fallbackAlertChannel)
    }

    private fun buildForegroundNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID_SECURITY_LAYER)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(CHANNEL_NAME_SECURITY_LAYER)
            .setContentText("Screen lock monitor active • Background services unrestricted")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        const val ACTION_POWER_LONG_PRESS = "com.rsos.lock.ACTION_POWER_LONG_PRESS"
        const val ACTION_SYNC_OVERLAY_GUARDS = "com.rsos.lock.ACTION_SYNC_OVERLAY_GUARDS"
        const val ACTION_SCHEDULE_ESCAPE_CHECK = "com.rsos.lock.ACTION_SCHEDULE_ESCAPE_CHECK"
        const val EXTRA_LOCK_ENGAGE = "extra_lock_engage"
        const val EXTRA_SHOW_POWER_WARNING = "extra_show_power_warning"
        const val EXTRA_OPEN_CONTROL_PANEL = "extra_open_control_panel"
        const val EXTRA_SUSPEND_GUARDS = "extra_suspend_guards"

        private const val CHANNEL_ID_SECURITY_LAYER = "rsos_security_layer"
        private const val CHANNEL_NAME_SECURITY_LAYER = "RSOS Security Layer"
        private const val CHANNEL_ID_WAKE_FALLBACK = "rsos_lock_wake_fallback"

        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val WAKE_FALLBACK_NOTIFICATION_ID = 1002
        private const val RESTART_REQUEST_CODE = 2001
        private const val INITIAL_ESCAPE_CHECK_DELAY_MS = 60L
        private const val WATCHDOG_INTERVAL_MS = 250L
        private const val LAUNCH_COOLDOWN_MS = 450L

        fun startService(context: Context) {
            val intent = Intent(context, LockMonitorService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (_: Exception) {
                try {
                    context.startService(intent)
                } catch (_: Exception) {
                }
            }
        }

        fun syncOverlayGuards(context: Context, suspendTemporarily: Boolean = false) {
            val intent = Intent(context, LockMonitorService::class.java).apply {
                action = ACTION_SYNC_OVERLAY_GUARDS
                putExtra(EXTRA_SUSPEND_GUARDS, suspendTemporarily)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                startService(context)
            }
        }

        fun scheduleEscapeCheck(context: Context) {
            val intent = Intent(context, LockMonitorService::class.java).apply {
                action = ACTION_SCHEDULE_ESCAPE_CHECK
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                startService(context)
            }
        }

        fun launchLockScreen(context: Context, showPowerWarning: Boolean = false) {
            val lockIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(EXTRA_LOCK_ENGAGE, true)
                if (showPowerWarning) {
                    putExtra(EXTRA_SHOW_POWER_WARNING, true)
                }
            }

            try {
                context.startActivity(lockIntent)
            } catch (_: Exception) {
            }

            if (!Settings.canDrawOverlays(context)) {
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    1,
                    lockIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ID_WAKE_FALLBACK)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("RSOS Lock")
                    .setContentText("Tap to open lock screen (Grant Overlay permission for instant wake)")
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setFullScreenIntent(pendingIntent, true)
                    .setAutoCancel(true)
                    .build()

                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.notify(WAKE_FALLBACK_NOTIFICATION_ID, notification)
            }
        }

        fun clearWakeFallbackNotification(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.cancel(WAKE_FALLBACK_NOTIFICATION_ID)
        }
    }
}
