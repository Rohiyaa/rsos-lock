package com.rsos.lock

import android.Manifest
import android.animation.ObjectAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.CycleInterpolator
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.rsos.lock.data.FaceRepository
import com.rsos.lock.databinding.ActivityMainBinding
import com.rsos.lock.databinding.DialogLauncherPickerBinding
import com.rsos.lock.databinding.DialogPinSetupBinding
import com.rsos.lock.face.FaceRecognitionManager
import com.rsos.lock.ui.FaceControlPanel
import com.rsos.lock.ui.FaceEnrollmentActivity
import com.rsos.lock.ui.FaceRecognitionView
import com.rsos.lock.ui.FingerprintControlPanel
import java.util.Date

class MainActivity : AppCompatActivity() {

    private enum class PinModalMode {
        SET_PIN,
        UPDATE_PIN,
        REMOVE_PIN,
        VERIFY_FOR_CONTROL_PANEL
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var securityPrefs: SecurityPrefs
    private lateinit var lockoutManager: LockoutManager
    private lateinit var faceRepository: FaceRepository
    private lateinit var faceRecognitionManager: FaceRecognitionManager
    private lateinit var faceRecognitionView: FaceRecognitionView
    private lateinit var faceControlPanel: FaceControlPanel
    private lateinit var fingerprintControlPanel: FingerprintControlPanel

    private val mainHandler = Handler(Looper.getMainLooper())
    private val currentPinInput = StringBuilder()

    private val faceEnrollmentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isOpeningExternalSettings = false
        if (isControlPanelOpen) {
            faceControlPanel.refresh()
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        isOpeningExternalSettings = false
        if (isControlPanelOpen) {
            faceControlPanel.refresh()
        }
    }

    private var isControlPanelOpen = false
    private var isEvaluatingPinError = false
    private var isOpeningExternalSettings = false
    private var isUpdatingNotifSwitchUi = false
    private var isUpdatingDisplayUi = false
    private var lastBatteryState: BatteryStatusHelper.BatteryUiState? = null

    private var lockoutTimer: CountDownTimer? = null
    private var activeModalDialog: AlertDialog? = null
    private var powerWarningDismissRunnable: Runnable? = null
    private var isShadeCollapseLoopRunning = false
    private var shadeCollapseAttempts = 0

    private lateinit var pinDotViews: List<View>
    private lateinit var keypadButtons: List<View>

    private val shadeCollapseLoopRunnable = object : Runnable {
        override fun run() {
            val maxAttempts = if (RootPropertyHelper.isRootKnownUnavailable()) 3 else 12
            if (!isDestroyed &&
                securityPrefs.isLocked &&
                !hasWindowFocus() &&
                !isOpeningExternalSettings &&
                activeModalDialog?.isShowing != true &&
                isDeviceInteractive() &&
                shadeCollapseAttempts < maxAttempts
            ) {
                shadeCollapseAttempts++
                RootPropertyHelper.handleLostFocusAsRootAsync(
                    blockNotificationShade = securityPrefs.blockNotificationPanelOnLock,
                    onPowerMenuDismissed = {
                        if (!isDestroyed && securityPrefs.isLocked) {
                            showPowerWarningBanner()
                        }
                    },
                    onRecentsDetected = {
                        if (!isDestroyed && securityPrefs.isLocked && !isOpeningExternalSettings) {
                            LockMonitorService.launchLockScreen(this@MainActivity, showPowerWarning = false)
                        }
                    }
                )
                if (securityPrefs.blockNotificationPanelOnLock) {
                    try {
                        @Suppress("DEPRECATION")
                        sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
                    } catch (_: Exception) {
                    }
                }
                mainHandler.postDelayed(this, 140L)
            } else {
                isShadeCollapseLoopRunning = false
                shadeCollapseAttempts = 0
            }
        }
    }

    private val timeTickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateClockAndDate()
            faceRecognitionView.refreshTimeGreetingIfVisible()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                lastBatteryState = BatteryStatusHelper.fromIntent(intent)
                renderBatteryUi()
            }
        }
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    faceRecognitionManager.resetForNewWakeSession()
                    faceRecognitionView.clear()
                }

                Intent.ACTION_SCREEN_ON -> {
                    updateClockAndDate()
                    refreshBatteryStatus()
                    maybeStartFaceRecognition()
                }
            }
        }
    }

    private val powerLongPressReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LockMonitorService.ACTION_POWER_LONG_PRESS && securityPrefs.isLocked) {
                RootPropertyHelper.setLockedPropertyAsync(true)
                showPowerWarningBanner()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        securityPrefs = SecurityPrefs.getInstance(this)
        lockoutManager = LockoutManager(securityPrefs)
        faceRepository = FaceRepository.getInstance(this)
        faceRecognitionManager = FaceRecognitionManager(this, faceRepository)
        faceRecognitionView = FaceRecognitionView(binding)
        faceControlPanel = FaceControlPanel(
            activity = this,
            binding = binding,
            securityPrefs = securityPrefs,
            repository = faceRepository,
            onLaunchEnrollment = { userId, userName ->
                launchFaceEnrollment(userId, userName)
            },
            onRequestCameraPermission = {
                requestCameraPermissionFromControlPanel()
            },
            onShowDialog = { dialog ->
                activeModalDialog?.dismiss()
                activeModalDialog = dialog
                dialog.setOnDismissListener {
                    if (activeModalDialog === dialog) activeModalDialog = null
                }
            },
            onProfilesChanged = {
                faceRecognitionManager.resetForNewWakeSession()
                faceRecognitionView.clear()
            }
        )
        fingerprintControlPanel = FingerprintControlPanel(
            activity = this,
            binding = binding,
            securityPrefs = securityPrefs,
            onShowDialog = { dialog ->
                activeModalDialog?.dismiss()
                activeModalDialog = dialog
                dialog.setOnDismissListener {
                    if (activeModalDialog === dialog) activeModalDialog = null
                }
            }
        )

        setShowWhenLocked(true)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Ensure persistent background lock monitor service is running
        LockMonitorService.startService(this)

        pinDotViews = listOf(
            binding.pinDot0,
            binding.pinDot1,
            binding.pinDot2,
            binding.pinDot3,
            binding.pinDot4,
            binding.pinDot5
        )
        keypadButtons = listOf(
            binding.btnKey0, binding.btnKey1, binding.btnKey2, binding.btnKey3,
            binding.btnKey4, binding.btnKey5, binding.btnKey6, binding.btnKey7,
            binding.btnKey8, binding.btnKey9, binding.btnKeyClear, binding.btnKeyDel
        )

        setupGestureExclusionListener()
        setupBackPressHandler()
        setupLockScreenInputs()
        setupControlPanelActions()
        faceControlPanel.setup()
        fingerprintControlPanel.setup()
        setupPowerBanner()
        registerReceivers()

        handleIntentState(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentState(intent)
    }

    override fun onResume() {
        super.onResume()
        isForegroundActive = true
        isOpeningExternalSettings = false
        stopShadeCollapseLoop()
        LockMonitorService.clearWakeFallbackNotification(this)
        updateClockAndDate()
        refreshBatteryStatus()

        if (securityPrefs.isLocked) {
            applySystemUiGuards()
            updateGestureExclusionRects()
            RootPropertyHelper.setLockedPropertyAsync(true)
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
            if (isControlPanelOpen) {
                refreshControlPanelData()
            } else {
                resetPinBuffer()
                renderLockScreenMode()
                faceRecognitionView.refreshTimeGreetingIfVisible()
                maybeStartFaceRecognition()
            }
        } else {
            applySystemUiGuards()
            updateGestureExclusionRects()
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
            if (isControlPanelOpen) {
                refreshControlPanelData()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        isForegroundActive = false
        faceRecognitionManager.stopRecognition(resetMatchState = false)
        if (securityPrefs.isLocked && !isOpeningExternalSettings && isDeviceInteractive()) {
            LockMonitorService.scheduleEscapeCheck(this)
        }
    }

    override fun onStop() {
        super.onStop()
        faceRecognitionManager.stopRecognition(resetMatchState = false)
        if (securityPrefs.isLocked && !isOpeningExternalSettings && isDeviceInteractive()) {
            LockMonitorService.scheduleEscapeCheck(this)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (securityPrefs.isLocked && !isOpeningExternalSettings && isDeviceInteractive()) {
            LockMonitorService.scheduleEscapeCheck(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!securityPrefs.isLocked) {
            stopShadeCollapseLoop()
            return
        }

        if (hasFocus) {
            stopShadeCollapseLoop()
            applySystemUiGuards()
            maybeStartFaceRecognition()
        } else if (
            !isOpeningExternalSettings &&
            activeModalDialog?.isShowing != true &&
            isDeviceInteractive()
        ) {
            // Monitor/dismiss Power Menu, Notification Shade (if blocked), or Recents gesture immediately
            startShadeCollapseLoop()
            applySystemUiGuards()
        } else if (!isDeviceInteractive()) {
            faceRecognitionManager.resetForNewWakeSession()
            faceRecognitionView.clear()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (securityPrefs.isLocked) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_VOLUME_MUTE -> {
                    // Consume both short and long presses of hardware volume keys while locked
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleIntentState(intent: Intent?) {
        val lockEngage = intent?.getBooleanExtra(LockMonitorService.EXTRA_LOCK_ENGAGE, false) == true
        val showPowerWarn = intent?.getBooleanExtra(LockMonitorService.EXTRA_SHOW_POWER_WARNING, false) == true
        val openControlPanelExtra =
            intent?.getBooleanExtra(LockMonitorService.EXTRA_OPEN_CONTROL_PANEL, false) == true

        if (lockEngage) {
            securityPrefs.isLocked = true
        } else if (openControlPanelExtra && !securityPrefs.isLocked) {
            isControlPanelOpen = true
        }

        if (securityPrefs.isLocked) {
            // Re-locking while already open: dismiss modals, exit Control Panel, reset PIN buffer
            activeModalDialog?.dismiss()
            activeModalDialog = null
            isControlPanelOpen = false
            resetPinBuffer()
            binding.swipeToUnlockView.resetImmediate()
            faceRecognitionManager.resetForNewWakeSession()
            faceRecognitionView.clear()
            applySystemUiGuards()
            updateGestureExclusionRects()
            RootPropertyHelper.setLockedPropertyAsync(true)
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
            renderScreenState()
            maybeStartFaceRecognition()

            if (showPowerWarn) {
                showPowerWarningBanner()
            }
        } else {
            // Opened directly from launcher while unlocked -> show Control Panel without re-locking
            isControlPanelOpen = true
            faceRecognitionManager.resetForNewWakeSession()
            faceRecognitionView.clear()
            applySystemUiGuards()
            updateGestureExclusionRects()
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
            renderScreenState()
        }
    }

    private fun setupGestureExclusionListener() {
        binding.rootContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateGestureExclusionRects()
        }
    }

    private fun updateGestureExclusionRects() {
        val root = binding.rootContainer
        if (root.width <= 0 || root.height <= 0) return

        if (securityPrefs.isLocked) {
            val edgeWidth = (48 * resources.displayMetrics.density).toInt()
            val bandHeight = (200 * resources.displayMetrics.density).toInt().coerceAtMost(root.height)
            val rects = mutableListOf<Rect>()
            var y = 0
            while (y < root.height) {
                val bottom = (y + bandHeight).coerceAtMost(root.height)
                rects.add(Rect(0, y, edgeWidth, bottom))
                rects.add(Rect(root.width - edgeWidth, y, root.width, bottom))
                y = bottom
            }
            ViewCompat.setSystemGestureExclusionRects(root, rects)
        } else {
            ViewCompat.setSystemGestureExclusionRects(root, emptyList())
        }
    }

    private fun setupBackPressHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (securityPrefs.isLocked) {
                    if (isControlPanelOpen) {
                        isControlPanelOpen = false
                        resetPinBuffer()
                        renderScreenState()
                        maybeStartFaceRecognition()
                    }
                    // Otherwise consume Back press completely while locked
                } else {
                    finish()
                }
            }
        })
    }

    private fun setupLockScreenInputs() {
        binding.swipeToUnlockView.onUnlockListener = {
            if (securityPrefs.isLocked && !securityPrefs.hasPin()) {
                vibrateSuccess()
                performUnlock()
            }
        }

        binding.btnControlPanel.setOnClickListener {
            if (lockoutManager.isLockedOut()) return@setOnClickListener

            if (securityPrefs.isLocked && securityPrefs.hasPin()) {
                showPinSetupDialog(PinModalMode.VERIFY_FOR_CONTROL_PANEL)
            } else {
                openControlPanel()
            }
        }

        val digitButtons = listOf(
            binding.btnKey0 to '0',
            binding.btnKey1 to '1',
            binding.btnKey2 to '2',
            binding.btnKey3 to '3',
            binding.btnKey4 to '4',
            binding.btnKey5 to '5',
            binding.btnKey6 to '6',
            binding.btnKey7 to '7',
            binding.btnKey8 to '8',
            binding.btnKey9 to '9'
        )

        for ((button, digit) in digitButtons) {
            button.setOnClickListener {
                onDigitPressed(digit)
            }
        }

        binding.btnKeyClear.setOnClickListener {
            if (!isEvaluatingPinError && !lockoutManager.isLockedOut()) {
                resetPinBuffer()
                binding.tvPinErrorMsg.visibility = View.INVISIBLE
            }
        }

        binding.btnKeyDel.setOnClickListener {
            if (!isEvaluatingPinError && !lockoutManager.isLockedOut() && currentPinInput.isNotEmpty()) {
                currentPinInput.deleteCharAt(currentPinInput.length - 1)
                binding.tvPinErrorMsg.visibility = View.INVISIBLE
                updatePinDots(isError = false, animateIndex = -1)
            }
        }
    }

    private fun setupControlPanelActions() {
        binding.btnBackFromControlPanel.setOnClickListener {
            if (securityPrefs.isLocked) {
                isControlPanelOpen = false
                resetPinBuffer()
                renderScreenState()
                maybeStartFaceRecognition()
            } else {
                finish()
            }
        }

        binding.btnEngageLockNow.setOnClickListener {
            securityPrefs.isLocked = true
            isControlPanelOpen = false
            resetPinBuffer()
            faceRecognitionManager.resetForNewWakeSession()
            faceRecognitionView.clear()
            applySystemUiGuards()
            updateGestureExclusionRects()
            RootPropertyHelper.setLockedPropertyAsync(true)
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
            renderScreenState()
            maybeStartFaceRecognition()
        }

        binding.btnSetOrUpdatePin.setOnClickListener {
            val mode = if (securityPrefs.hasPin()) PinModalMode.UPDATE_PIN else PinModalMode.SET_PIN
            showPinSetupDialog(mode)
        }

        binding.btnRemovePin.setOnClickListener {
            showPinSetupDialog(PinModalMode.REMOVE_PIN)
        }

        binding.btnSelectMainLauncher.setOnClickListener {
            showLauncherPickerDialog(forwardImmediatelyOnPick = false)
        }

        binding.switchBlockNotifPanel.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingNotifSwitchUi) return@setOnCheckedChangeListener
            securityPrefs.blockNotificationPanelOnLock = isChecked
            updateNotifGuardBadge(isChecked)
            applySystemUiGuards()
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
        }

        binding.switchShowTime.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDisplayUi) return@setOnCheckedChangeListener
            securityPrefs.showLockScreenTime = isChecked
            updateDisplayBadge()
            updateClockAndDate()
        }

        binding.toggleTimeFormat.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isUpdatingDisplayUi || !isChecked) return@addOnButtonCheckedListener
            val use24Hour = checkedId == R.id.btnTimeFormat24h
            securityPrefs.use24HourTimeFormat = use24Hour
            updateTimeFormatButtonsUi(use24Hour)
            updateDisplayBadge()
            updateClockAndDate()
        }

        binding.switchShowBatteryBar.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDisplayUi) return@setOnCheckedChangeListener
            securityPrefs.showBatteryProgressBar = isChecked
            renderBatteryUi()
        }

        binding.switchShowBatteryPercent.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDisplayUi) return@setOnCheckedChangeListener
            securityPrefs.showBatteryPercentage = isChecked
            renderBatteryUi()
        }

        binding.switchShowBatteryStatus.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingDisplayUi) return@setOnCheckedChangeListener
            securityPrefs.showBatteryChargingStatus = isChecked
            renderBatteryUi()
        }

        binding.btnFixOverlay.setOnClickListener {
            isOpeningExternalSettings = true
            stopShadeCollapseLoop()
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = true)
            LauncherUtils.openOverlayPermissionSettings(this)
        }

        binding.btnFixBattery.setOnClickListener {
            isOpeningExternalSettings = true
            stopShadeCollapseLoop()
            LockMonitorService.syncOverlayGuards(this, suspendTemporarily = true)
            LauncherUtils.requestIgnoreBatteryOptimizations(this)
        }

        binding.btnCheckRoot.setOnClickListener {
            refreshRootStatus()
        }
    }

    private fun setupPowerBanner() {
        binding.bannerPowerWarning.setOnClickListener {
            dismissPowerWarningBanner()
        }
    }

    private fun registerReceivers() {
        val timeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            timeTickReceiver,
            timeFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val powerFilter = IntentFilter(LockMonitorService.ACTION_POWER_LONG_PRESS)
        ContextCompat.registerReceiver(
            this,
            powerLongPressReceiver,
            powerFilter,
            ContextCompat.RECEIVER_EXPORTED
        )

        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            screenFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            batteryFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun renderScreenState() {
        updateClockAndDate()
        refreshBatteryStatus()
        if (isControlPanelOpen) {
            binding.lockScreenContainer.visibility = View.GONE
            binding.controlPanelContainer.visibility = View.VISIBLE
            refreshControlPanelData()
        } else {
            binding.controlPanelContainer.visibility = View.GONE
            binding.lockScreenContainer.visibility = View.VISIBLE
            renderLockScreenMode()
        }
    }

    private fun renderLockScreenMode() {
        if (securityPrefs.hasPin()) {
            binding.containerSwipe.visibility = View.GONE
            binding.containerPin.visibility = View.VISIBLE
            binding.tvClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42f)
            binding.tvStatusPill.text = "PIN Protection Active"
            binding.tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.cyan_accent))
            updatePinDots(isError = false, animateIndex = -1)
            syncLockoutUiState()
        } else {
            lockoutTimer?.cancel()
            lockoutTimer = null
            binding.containerPin.visibility = View.GONE
            binding.containerSwipe.visibility = View.VISIBLE
            binding.tvClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f)
            binding.tvStatusPill.text = "Swipe Mode • No PIN Set"
            binding.tvStatusPill.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
            binding.btnControlPanel.isEnabled = true
            binding.btnControlPanel.alpha = 1.0f
            binding.swipeToUnlockView.resetImmediate()
        }
    }

    private fun onDigitPressed(digit: Char) {
        if (!securityPrefs.isLocked || isEvaluatingPinError || lockoutManager.isLockedOut()) return

        val expectedLength = securityPrefs.getPinLength()
        if (currentPinInput.length >= expectedLength) return

        currentPinInput.append(digit)
        binding.tvPinErrorMsg.visibility = View.INVISIBLE
        val filledIndex = currentPinInput.length - 1
        updatePinDots(isError = false, animateIndex = filledIndex)

        if (currentPinInput.length == expectedLength) {
            verifyEnteredPin()
        }
    }

    private fun verifyEnteredPin() {
        val entered = currentPinInput.toString()
        if (securityPrefs.verifyPin(entered)) {
            lockoutManager.reset()
            vibrateSuccess()
            performUnlock()
            return
        }

        // Incorrect PIN feedback: shake + red flash + cooldown escalation
        isEvaluatingPinError = true
        vibrateError()
        updatePinDots(isError = true, animateIndex = -1)
        shakePinDots()

        when (val outcome = lockoutManager.recordFailedAttempt()) {
            is LockoutManager.AttemptOutcome.LockedOut -> {
                binding.tvPinErrorMsg.visibility = View.INVISIBLE
                startLockoutCountdown(outcome.durationMs)
            }

            is LockoutManager.AttemptOutcome.Warning -> {
                binding.tvPinErrorMsg.visibility = View.VISIBLE
                binding.tvPinErrorMsg.text = "${outcome.attemptsRemaining} ${
                    if (outcome.attemptsRemaining == 1) "attempt" else "attempts"
                } remaining"
                val colorRes = if (outcome.attemptsRemaining == 1) R.color.red_error else R.color.amber_warning
                binding.tvPinErrorMsg.setTextColor(ContextCompat.getColor(this, colorRes))
            }

            is LockoutManager.AttemptOutcome.Incorrect -> {
                binding.tvPinErrorMsg.visibility = View.VISIBLE
                binding.tvPinErrorMsg.text = "Incorrect PIN"
                binding.tvPinErrorMsg.setTextColor(ContextCompat.getColor(this, R.color.red_error))
            }
        }

        mainHandler.postDelayed({
            if (!isDestroyed) {
                resetPinBuffer()
                isEvaluatingPinError = false
            }
        }, 420L)
    }

    private fun resetPinBuffer() {
        currentPinInput.clear()
        updatePinDots(isError = false, animateIndex = -1)
    }

    private fun updatePinDots(isError: Boolean, animateIndex: Int) {
        val expectedLength = securityPrefs.getPinLength()
        val enteredLength = currentPinInput.length

        for (i in pinDotViews.indices) {
            val dot = pinDotViews[i]
            if (i >= expectedLength) {
                dot.visibility = View.GONE
                continue
            }
            dot.visibility = View.VISIBLE

            val drawableRes = when {
                isError -> R.drawable.bg_pin_dot_error
                i < enteredLength -> R.drawable.bg_pin_dot_filled
                else -> R.drawable.bg_pin_dot_empty
            }
            dot.setBackgroundResource(drawableRes)

            if (i == animateIndex) {
                dot.scaleX = 0.85f
                dot.scaleY = 0.85f
                dot.animate()
                    .scaleX(1.22f)
                    .scaleY(1.22f)
                    .setDuration(80L)
                    .withEndAction {
                        dot.animate().scaleX(1f).scaleY(1f).setDuration(80L).start()
                    }
                    .start()
            }
        }
    }

    private fun syncLockoutUiState() {
        val remainingMs = lockoutManager.getRemainingLockoutMs()
        if (remainingMs > 0L) {
            startLockoutCountdown(remainingMs)
        } else {
            endLockoutUiState()
        }
    }

    private fun startLockoutCountdown(durationMs: Long) {
        lockoutTimer?.cancel()
        setKeypadAndGearEnabled(false)
        binding.tvPinErrorMsg.visibility = View.GONE
        binding.cardLockoutBanner.visibility = View.VISIBLE

        updateLockoutCountdownText(durationMs)
        lockoutTimer = object : CountDownTimer(durationMs, 500L) {
            override fun onTick(millisUntilFinished: Long) {
                updateLockoutCountdownText(millisUntilFinished)
            }

            override fun onFinish() {
                endLockoutUiState()
            }
        }.start()
    }

    private fun updateLockoutCountdownText(remainingMs: Long) {
        val formatted = LockoutManager.formatCountdown(remainingMs)
        binding.tvLockoutCountdown.text = "Too Many Incorrect Attempts • Try again in $formatted"
    }

    private fun endLockoutUiState() {
        lockoutTimer?.cancel()
        lockoutTimer = null
        binding.cardLockoutBanner.visibility = View.GONE
        binding.tvPinErrorMsg.visibility = View.INVISIBLE
        setKeypadAndGearEnabled(true)
    }

    private fun setKeypadAndGearEnabled(enabled: Boolean) {
        val alphaVal = if (enabled) 1.0f else 0.35f
        for (btn in keypadButtons) {
            btn.isEnabled = enabled
            btn.alpha = alphaVal
        }
        binding.btnControlPanel.isEnabled = enabled
        binding.btnControlPanel.alpha = alphaVal
    }

    private fun performUnlock() {
        securityPrefs.isLocked = false
        lockoutManager.reset()
        currentPinInput.clear()
        isControlPanelOpen = false
        stopShadeCollapseLoop()
        dismissPowerWarningBanner()
        faceRecognitionManager.resetForNewWakeSession()
        faceRecognitionView.clear()

        RootPropertyHelper.setLockedPropertyAsync(false)
        RootPropertyHelper.clearStatusBarDisableFlagsAsync()
        LockMonitorService.syncOverlayGuards(this, suspendTemporarily = false)
        applySystemUiGuards()
        updateGestureExclusionRects()

        val targetPackage = securityPrefs.getTargetLauncher()
        if (!targetPackage.isNullOrEmpty()) {
            val launched = LauncherUtils.launchTargetLauncher(this, targetPackage)
            if (launched) {
                finish()
                return
            }
            securityPrefs.clearTargetLauncher()
        }

        // No target launcher saved or saved package was uninstalled -> prompt user and forward immediately
        showLauncherPickerDialog(forwardImmediatelyOnPick = true)
    }

    private fun openControlPanel() {
        isControlPanelOpen = true
        faceRecognitionManager.resetForNewWakeSession()
        faceRecognitionView.clear()
        renderScreenState()
    }

    private fun refreshControlPanelData() {
        // Security & PIN card
        if (securityPrefs.hasPin()) {
            binding.tvPinStatusBadge.text = "PIN Enabled"
            binding.tvPinStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.green_active))
            binding.tvPinStatusSub.text = "${securityPrefs.getPinLength()}-digit SHA-256 salted PIN required on wake."
            binding.btnSetOrUpdatePin.text = "Update PIN"
            binding.btnRemovePin.visibility = View.VISIBLE
        } else {
            binding.tvPinStatusBadge.text = "No PIN Configured"
            binding.tvPinStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
            binding.tvPinStatusSub.text = "Swipe gesture unlocks device. Set a 4–6 digit PIN to enforce numeric authentication."
            binding.btnSetOrUpdatePin.text = "Set PIN"
            binding.btnRemovePin.visibility = View.GONE
        }

        binding.btnEngageLockNow.visibility = if (securityPrefs.isLocked) View.GONE else View.VISIBLE

        // Notification Panel Guard card
        val blockNotif = securityPrefs.blockNotificationPanelOnLock
        isUpdatingNotifSwitchUi = true
        binding.switchBlockNotifPanel.isChecked = blockNotif
        isUpdatingNotifSwitchUi = false
        updateNotifGuardBadge(blockNotif)

        // Lock Screen Display (Clock & Battery) card
        val showTime = securityPrefs.showLockScreenTime
        val use24Hour = securityPrefs.use24HourTimeFormat
        isUpdatingDisplayUi = true
        binding.switchShowTime.isChecked = showTime
        binding.toggleTimeFormat.check(
            if (use24Hour) R.id.btnTimeFormat24h else R.id.btnTimeFormat12h
        )
        binding.switchShowBatteryBar.isChecked = securityPrefs.showBatteryProgressBar
        binding.switchShowBatteryPercent.isChecked = securityPrefs.showBatteryPercentage
        binding.switchShowBatteryStatus.isChecked = securityPrefs.showBatteryChargingStatus
        isUpdatingDisplayUi = false
        updateTimeFormatButtonsUi(use24Hour)
        updateDisplayBadge()

        // Face Recognition card
        faceControlPanel.refresh()

        // Fingerprint Gestures card
        fingerprintControlPanel.refresh()

        // Target Main Launcher card
        val targetPkg = securityPrefs.getTargetLauncher()
        if (!targetPkg.isNullOrEmpty() && LauncherUtils.isPackageInstalled(this, targetPkg)) {
            try {
                val appInfo = packageManager.getApplicationInfo(targetPkg, 0)
                binding.tvTargetLauncherName.text = packageManager.getApplicationLabel(appInfo).toString()
                binding.tvTargetLauncherPkg.text = targetPkg
                binding.imgTargetLauncherIcon.setImageDrawable(packageManager.getApplicationIcon(appInfo))
            } catch (_: Exception) {
                binding.tvTargetLauncherName.text = targetPkg
                binding.tvTargetLauncherPkg.text = targetPkg
                binding.imgTargetLauncherIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            }
        } else {
            binding.tvTargetLauncherName.text = "Not Selected"
            binding.tvTargetLauncherPkg.text = "Select launcher to open on unlock"
            binding.imgTargetLauncherIcon.setImageResource(android.R.drawable.sym_def_app_icon)
        }

        // System Permissions Health card
        val hasOverlay = Settings.canDrawOverlays(this)
        if (hasOverlay) {
            binding.tvOverlayStatus.text = "✓ Granted (Instant wake & gesture shield)"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, R.color.green_active))
            binding.btnFixOverlay.visibility = View.GONE
        } else {
            binding.tvOverlayStatus.text = "✕ Missing (Needed for wake & gesture shield)"
            binding.tvOverlayStatus.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
            binding.btnFixOverlay.visibility = View.VISIBLE
        }

        val batteryExempt = LauncherUtils.isIgnoringBatteryOptimizations(this)
        if (batteryExempt) {
            binding.tvBatteryStatus.text = "✓ Exempt (Service protected from Doze)"
            binding.tvBatteryStatus.setTextColor(ContextCompat.getColor(this, R.color.green_active))
            binding.btnFixBattery.visibility = View.GONE
        } else {
            binding.tvBatteryStatus.text = "✕ Restricted (May pause on idle)"
            binding.tvBatteryStatus.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
            binding.btnFixBattery.visibility = View.VISIBLE
        }

        refreshRootStatus()
    }

    private fun updateNotifGuardBadge(blocked: Boolean) {
        if (blocked) {
            binding.tvNotifGuardBadge.text = "Hidden & Disabled"
            binding.tvNotifGuardBadge.setTextColor(ContextCompat.getColor(this, R.color.green_active))
        } else {
            binding.tvNotifGuardBadge.text = "Allowed"
            binding.tvNotifGuardBadge.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
        }
    }

    private fun refreshRootStatus() {
        binding.tvRootStatus.text = "Checking su availability..."
        binding.tvRootStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        RootPropertyHelper.checkRootAvailableAsync { available ->
            if (isDestroyed) return@checkRootAvailableAsync
            if (available) {
                binding.tvRootStatus.text = "✓ Available (${RootPropertyHelper.PROP_RSOS_LOCKED} active)"
                binding.tvRootStatus.setTextColor(ContextCompat.getColor(this, R.color.green_active))
            } else {
                binding.tvRootStatus.text = "✕ Denied — Allow in Magisk → Superuser, then tap Test su"
                binding.tvRootStatus.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
            }
        }
    }

    private fun showPinSetupDialog(mode: PinModalMode) {
        val dialogBinding = DialogPinSetupBinding.inflate(LayoutInflater.from(this))
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        when (mode) {
            PinModalMode.SET_PIN -> {
                dialogBinding.tvPinDialogTitle.text = "Set Security PIN"
                dialogBinding.tvPinDialogSubtitle.text = "Choose a 4 to 6 digit numeric PIN."
                dialogBinding.tilOldPin.visibility = View.GONE
                dialogBinding.tilNewPin.visibility = View.VISIBLE
                dialogBinding.tilConfirmPin.visibility = View.VISIBLE
                dialogBinding.btnSavePin.text = "Save PIN"
            }

            PinModalMode.UPDATE_PIN -> {
                dialogBinding.tvPinDialogTitle.text = "Update Security PIN"
                dialogBinding.tvPinDialogSubtitle.text = "Verify your current PIN and enter a new 4–6 digit PIN."
                dialogBinding.tilOldPin.visibility = View.VISIBLE
                dialogBinding.tilNewPin.visibility = View.VISIBLE
                dialogBinding.tilConfirmPin.visibility = View.VISIBLE
                dialogBinding.btnSavePin.text = "Update PIN"
            }

            PinModalMode.REMOVE_PIN -> {
                dialogBinding.tvPinDialogTitle.text = "Remove Security PIN"
                dialogBinding.tvPinDialogSubtitle.text = "Verify your current PIN to switch back to swipe unlock."
                dialogBinding.tilOldPin.visibility = View.VISIBLE
                dialogBinding.tilNewPin.visibility = View.GONE
                dialogBinding.tilConfirmPin.visibility = View.GONE
                dialogBinding.btnSavePin.text = "Remove PIN"
            }

            PinModalMode.VERIFY_FOR_CONTROL_PANEL -> {
                dialogBinding.tvPinDialogTitle.text = "Control Panel Locked"
                dialogBinding.tvPinDialogSubtitle.text = "Enter your current PIN to open Control Panel."
                dialogBinding.tilOldPin.visibility = View.VISIBLE
                dialogBinding.tilNewPin.visibility = View.GONE
                dialogBinding.tilConfirmPin.visibility = View.GONE
                dialogBinding.btnSavePin.text = "Verify"
            }
        }

        dialogBinding.btnSavePin.setOnClickListener {
            val oldPin = dialogBinding.etOldPin.text?.toString()?.trim().orEmpty()
            val newPin = dialogBinding.etNewPin.text?.toString()?.trim().orEmpty()
            val confirmPin = dialogBinding.etConfirmPin.text?.toString()?.trim().orEmpty()

            if (mode == PinModalMode.VERIFY_FOR_CONTROL_PANEL) {
                if (securityPrefs.verifyPin(oldPin)) {
                    lockoutManager.reset()
                    dialog.dismiss()
                    openControlPanel()
                } else {
                    when (val outcome = lockoutManager.recordFailedAttempt()) {
                        is LockoutManager.AttemptOutcome.LockedOut -> {
                            dialog.dismiss()
                            startLockoutCountdown(outcome.durationMs)
                        }
                        is LockoutManager.AttemptOutcome.Warning -> {
                            dialogBinding.tvPinError.visibility = View.VISIBLE
                            dialogBinding.tvPinError.text =
                                "Incorrect PIN • ${outcome.attemptsRemaining} attempts remaining"
                        }
                        is LockoutManager.AttemptOutcome.Incorrect -> {
                            dialogBinding.tvPinError.visibility = View.VISIBLE
                            dialogBinding.tvPinError.text = "Incorrect PIN."
                        }
                    }
                }
                return@setOnClickListener
            }

            if (mode == PinModalMode.REMOVE_PIN) {
                if (!securityPrefs.verifyPin(oldPin)) {
                    dialogBinding.tvPinError.visibility = View.VISIBLE
                    dialogBinding.tvPinError.text = "Current PIN is incorrect."
                    return@setOnClickListener
                }
                securityPrefs.clearPin()
                lockoutManager.reset()
                dialog.dismiss()
                refreshControlPanelData()
                Toast.makeText(this, "PIN removed. Swipe mode active.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (mode == PinModalMode.UPDATE_PIN && !securityPrefs.verifyPin(oldPin)) {
                dialogBinding.tvPinError.visibility = View.VISIBLE
                dialogBinding.tvPinError.text = "Current PIN is incorrect."
                return@setOnClickListener
            }

            if (newPin.length !in SecurityPrefs.MIN_PIN_LENGTH..SecurityPrefs.MAX_PIN_LENGTH ||
                !newPin.all { it.isDigit() }
            ) {
                dialogBinding.tvPinError.visibility = View.VISIBLE
                dialogBinding.tvPinError.text = "PIN must be 4 to 6 numeric digits."
                return@setOnClickListener
            }

            if (newPin != confirmPin) {
                dialogBinding.tvPinError.visibility = View.VISIBLE
                dialogBinding.tvPinError.text = "PIN entries do not match."
                return@setOnClickListener
            }

            securityPrefs.setPin(newPin)
            lockoutManager.reset()
            dialog.dismiss()
            refreshControlPanelData()
            Toast.makeText(this, "Security PIN saved.", Toast.LENGTH_SHORT).show()
        }

        dialogBinding.btnCancelPin.setOnClickListener {
            dialog.dismiss()
        }

        activeModalDialog?.dismiss()
        activeModalDialog = dialog
        dialog.setOnDismissListener {
            if (activeModalDialog === dialog) activeModalDialog = null
        }
        dialog.show()
    }

    private fun showLauncherPickerDialog(forwardImmediatelyOnPick: Boolean) {
        val launchers = LauncherUtils.getInstalledLaunchers(this)
        if (launchers.isEmpty()) {
            Toast.makeText(this, "No other launchers installed on this device.", Toast.LENGTH_LONG).show()
            return
        }

        val dialogBinding = DialogLauncherPickerBinding.inflate(LayoutInflater.from(this))
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(!forwardImmediatelyOnPick)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        if (forwardImmediatelyOnPick) {
            dialogBinding.tvPickerSubtitle.text =
                "Select your main launcher to finish unlocking and forward immediately."
            dialogBinding.btnClosePicker.visibility = View.GONE
        }

        val currentPkg = securityPrefs.getTargetLauncher()
        val adapter = LauncherAdapter(launchers, currentPkg) { selected ->
            securityPrefs.setTargetLauncher(selected.packageName)
            dialog.dismiss()
            if (forwardImmediatelyOnPick) {
                if (LauncherUtils.launchTargetLauncher(this, selected.packageName)) {
                    finish()
                }
            } else {
                refreshControlPanelData()
                Toast.makeText(this, "Target launcher: ${selected.label}", Toast.LENGTH_SHORT).show()
            }
        }

        dialogBinding.rvLaunchers.layoutManager = LinearLayoutManager(this)
        dialogBinding.rvLaunchers.adapter = adapter

        dialogBinding.btnClosePicker.setOnClickListener {
            dialog.dismiss()
        }

        activeModalDialog?.dismiss()
        activeModalDialog = dialog
        dialog.setOnDismissListener {
            if (activeModalDialog === dialog) activeModalDialog = null
        }
        dialog.show()
    }

    private fun showPowerWarningBanner() {
        powerWarningDismissRunnable?.let { mainHandler.removeCallbacks(it) }

        val banner = binding.bannerPowerWarning
        if (banner.visibility != View.VISIBLE) {
            banner.alpha = 0f
            banner.translationY = -24f
            banner.visibility = View.VISIBLE
            banner.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .start()
        }

        val runnable = Runnable { dismissPowerWarningBanner() }
        powerWarningDismissRunnable = runnable
        mainHandler.postDelayed(runnable, POWER_BANNER_AUTO_DISMISS_MS)
    }

    private fun dismissPowerWarningBanner() {
        powerWarningDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        powerWarningDismissRunnable = null

        val banner = binding.bannerPowerWarning
        if (banner.visibility == View.VISIBLE) {
            banner.animate()
                .alpha(0f)
                .translationY(-24f)
                .setDuration(150L)
                .withEndAction {
                    banner.visibility = View.GONE
                }
                .start()
        }
    }

    private fun applySystemUiGuards() {
        val controller = window.insetsController ?: return
        if (securityPrefs.isLocked) {
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (securityPrefs.blockNotificationPanelOnLock) {
                controller.hide(WindowInsets.Type.systemBars())
            } else {
                controller.show(WindowInsets.Type.statusBars())
                controller.hide(WindowInsets.Type.navigationBars())
            }
        } else {
            controller.show(WindowInsets.Type.systemBars())
        }
    }

    private fun startShadeCollapseLoop() {
        if (isShadeCollapseLoopRunning) return
        isShadeCollapseLoopRunning = true
        mainHandler.post(shadeCollapseLoopRunnable)
    }

    private fun stopShadeCollapseLoop() {
        isShadeCollapseLoopRunning = false
        shadeCollapseAttempts = 0
        mainHandler.removeCallbacks(shadeCollapseLoopRunnable)
    }

    private fun isDeviceInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    private fun updateTimeFormatButtonsUi(use24Hour: Boolean) {
        val selectedBg = ContextCompat.getColorStateList(this, R.color.cyan_primary)
        val unselectedBg = ContextCompat.getColorStateList(this, android.R.color.transparent)
        val selectedText = ContextCompat.getColor(this, R.color.white)
        val unselectedText = ContextCompat.getColor(this, R.color.text_secondary)

        binding.btnTimeFormat24h.backgroundTintList = if (use24Hour) selectedBg else unselectedBg
        binding.btnTimeFormat24h.setTextColor(if (use24Hour) selectedText else unselectedText)

        binding.btnTimeFormat12h.backgroundTintList = if (!use24Hour) selectedBg else unselectedBg
        binding.btnTimeFormat12h.setTextColor(if (!use24Hour) selectedText else unselectedText)
    }

    private fun updateDisplayBadge() {
        if (!securityPrefs.showLockScreenTime) {
            binding.tvDisplayBadge.text = "Time Hidden"
            binding.tvDisplayBadge.setTextColor(ContextCompat.getColor(this, R.color.amber_warning))
        } else if (securityPrefs.use24HourTimeFormat) {
            binding.tvDisplayBadge.text = "24-Hour"
            binding.tvDisplayBadge.setTextColor(ContextCompat.getColor(this, R.color.cyan_accent))
        } else {
            binding.tvDisplayBadge.text = "12-Hour"
            binding.tvDisplayBadge.setTextColor(ContextCompat.getColor(this, R.color.cyan_accent))
        }
    }

    private fun refreshBatteryStatus() {
        val stickyIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (stickyIntent != null) {
            lastBatteryState = BatteryStatusHelper.fromIntent(stickyIntent)
        }
        renderBatteryUi()
    }

    private fun renderBatteryUi() {
        val showBar = securityPrefs.showBatteryProgressBar
        val showPercent = securityPrefs.showBatteryPercentage
        val showStatus = securityPrefs.showBatteryChargingStatus

        if (!showBar && !showPercent && !showStatus) {
            binding.batteryContainer.visibility = View.GONE
            return
        }

        binding.batteryContainer.visibility = View.VISIBLE
        val state = lastBatteryState ?: BatteryStatusHelper.fromIntent(null)

        if (showBar) {
            binding.progressBattery.visibility = View.VISIBLE
            binding.progressBattery.progress = state.percentage
            val layerDrawable = binding.progressBattery.progressDrawable?.mutate() as? LayerDrawable
            if (layerDrawable != null) {
                binding.progressBattery.progressDrawable = layerDrawable
                layerDrawable.findDrawableByLayerId(android.R.id.progress)?.let { progressLayer ->
                    DrawableCompat.setTint(progressLayer, state.barColorArgb)
                }
            }
        } else {
            binding.progressBattery.visibility = View.GONE
        }

        binding.tvBatteryChargingStatus.visibility = if (showStatus) View.VISIBLE else View.GONE
        binding.tvBatteryChargingStatus.text = state.statusLabel

        binding.tvBatteryPercent.visibility = if (showPercent) View.VISIBLE else View.GONE
        binding.tvBatteryPercent.text = "${state.percentage}%"

        binding.batteryMetaRow.visibility = if (showStatus || showPercent) View.VISIBLE else View.GONE
    }

    private fun updateClockAndDate() {
        val now = Date()
        binding.tvDate.text = ClockFormatter.formatDateText(now)
        if (securityPrefs.showLockScreenTime) {
            binding.tvClock.visibility = View.VISIBLE
            binding.tvClock.text = ClockFormatter.formatStyledClock(
                now,
                use24Hour = securityPrefs.use24HourTimeFormat
            )
        } else {
            binding.tvClock.visibility = View.GONE
        }
    }

    private fun shakePinDots() {
        ObjectAnimator.ofFloat(
            binding.pinDotsContainer,
            "translationX",
            0f, 22f, -22f, 16f, -16f, 8f, -8f, 0f
        ).apply {
            duration = 380L
            interpolator = CycleInterpolator(1f)
            start()
        }
    }

    private fun vibrateError() {
        vibrateOneShot(180L)
    }

    private fun vibrateSuccess() {
        vibrateOneShot(40L)
    }

    private fun vibrateOneShot(durationMs: Long) {
        try {
            val vibrator = getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?: @Suppress("DEPRECATION") (getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
            if (vibrator?.hasVibrator() == true) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun maybeStartFaceRecognition() {
        if (isDestroyed || isFinishing) return
        if (!isForegroundActive || !hasWindowFocus()) return
        if (!securityPrefs.isLocked || isControlPanelOpen) return
        if (!securityPrefs.faceRecognitionEnabled) return
        if (activeModalDialog?.isShowing == true) return
        if (!isDeviceInteractive()) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        faceRecognitionManager.startRecognition(this) { result ->
            if (!isDestroyed && securityPrefs.isLocked && !isControlPanelOpen) {
                faceRecognitionView.render(result)
            }
        }
    }

    private fun launchFaceEnrollment(userId: Long?, userName: String?) {
        isOpeningExternalSettings = true
        stopShadeCollapseLoop()
        faceRecognitionManager.resetForNewWakeSession()
        LockMonitorService.syncOverlayGuards(this, suspendTemporarily = true)
        faceEnrollmentLauncher.launch(FaceEnrollmentActivity.createIntent(this, userId, userName))
    }

    private fun requestCameraPermissionFromControlPanel() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            faceControlPanel.refresh()
            return
        }
        isOpeningExternalSettings = true
        stopShadeCollapseLoop()
        LockMonitorService.syncOverlayGuards(this, suspendTemporarily = true)
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    override fun onDestroy() {
        super.onDestroy()
        isForegroundActive = false
        faceRecognitionManager.release()
        fingerprintControlPanel.release()
        stopShadeCollapseLoop()
        lockoutTimer?.cancel()
        powerWarningDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        activeModalDialog?.dismiss()
        try {
            unregisterReceiver(timeTickReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(powerLongPressReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val POWER_BANNER_AUTO_DISMISS_MS = 3000L

        @Volatile
        var isForegroundActive: Boolean = false
            private set
    }
}
