package com.rsos.lock.ui

import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.rsos.lock.LauncherAdapter
import com.rsos.lock.LauncherUtils
import com.rsos.lock.R
import com.rsos.lock.RootPropertyHelper
import com.rsos.lock.SecurityPrefs
import com.rsos.lock.databinding.ActivityMainBinding
import com.rsos.lock.databinding.DialogLauncherPickerBinding
import com.rsos.lock.fingerprint.FingerprintEventParser
import com.rsos.lock.fingerprint.FingerprintGestureAction
import com.rsos.lock.fingerprint.FingerprintGestureConfig
import com.rsos.lock.fingerprint.FingerprintGestureType
import com.rsos.lock.fingerprint.InputDeviceCandidate

/**
 * Controller for the "Fingerprint Gestures" card inside the RSOS Control Panel.
 */
class FingerprintControlPanel(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val securityPrefs: SecurityPrefs,
    private val onShowDialog: (AlertDialog) -> Unit
) {

    private var isUpdatingUi = false
    private var isSetupExpanded = false
    private var cancelActiveNodeTest: (() -> Unit)? = null

    fun setup() {
        setupDropdown(
            view = binding.dropdownFpOffSingle,
            options = FingerprintGestureAction.SCREEN_OFF_OPTIONS
        ) { selected ->
            securityPrefs.fingerprintScreenOffSingleTap = selected
        }

        setupDropdown(
            view = binding.dropdownFpOffDouble,
            options = FingerprintGestureAction.SCREEN_OFF_OPTIONS
        ) { selected ->
            securityPrefs.fingerprintScreenOffDoubleTap = selected
        }

        setupDropdown(
            view = binding.dropdownFpOnSingle,
            options = FingerprintGestureAction.SCREEN_ON_OPTIONS
        ) { selected ->
            securityPrefs.fingerprintScreenOnSingleTap = selected
            updateScreenOnAppRow(FingerprintGestureType.SINGLE_TAP, selected)
            if (selected == FingerprintGestureAction.OPEN_APP &&
                securityPrefs.getFingerprintScreenOnAppPackage(FingerprintGestureType.SINGLE_TAP).isEmpty()
            ) {
                showAppPickerDialog(FingerprintGestureType.SINGLE_TAP)
            }
        }

        setupDropdown(
            view = binding.dropdownFpOnDouble,
            options = FingerprintGestureAction.SCREEN_ON_OPTIONS
        ) { selected ->
            securityPrefs.fingerprintScreenOnDoubleTap = selected
            updateScreenOnAppRow(FingerprintGestureType.DOUBLE_TAP, selected)
            if (selected == FingerprintGestureAction.OPEN_APP &&
                securityPrefs.getFingerprintScreenOnAppPackage(FingerprintGestureType.DOUBLE_TAP).isEmpty()
            ) {
                showAppPickerDialog(FingerprintGestureType.DOUBLE_TAP)
            }
        }

        setupDropdown(
            view = binding.dropdownFpOnLong,
            options = FingerprintGestureAction.SCREEN_ON_OPTIONS
        ) { selected ->
            securityPrefs.fingerprintScreenOnLongTap = selected
            updateScreenOnAppRow(FingerprintGestureType.LONG_TAP, selected)
            if (selected == FingerprintGestureAction.OPEN_APP &&
                securityPrefs.getFingerprintScreenOnAppPackage(FingerprintGestureType.LONG_TAP).isEmpty()
            ) {
                showAppPickerDialog(FingerprintGestureType.LONG_TAP)
            }
        }

        binding.btnFpOnSinglePickApp.setOnClickListener {
            showAppPickerDialog(FingerprintGestureType.SINGLE_TAP)
        }
        binding.btnFpOnDoublePickApp.setOnClickListener {
            showAppPickerDialog(FingerprintGestureType.DOUBLE_TAP)
        }
        binding.btnFpOnLongPickApp.setOnClickListener {
            showAppPickerDialog(FingerprintGestureType.LONG_TAP)
        }

        binding.switchFpMaster.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            handleMasterToggleChanged(isChecked)
        }

        binding.rowFpSetupToggle.setOnClickListener {
            setSetupExpanded(!isSetupExpanded)
        }

        binding.etFpNodePath.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingUi) return
                val entered = s?.toString()?.trim().orEmpty()
                if (entered != securityPrefs.fingerprintInputNodePath) {
                    securityPrefs.fingerprintInputNodePath = entered
                    updateStatusBadgeAndChildState(securityPrefs.fingerprintGesturesEnabled)
                    renderNodeStatusText(entered, securityPrefs.fingerprintNodeConfirmed)
                }
            }
        })

        binding.btnFpDetectNodes.setOnClickListener {
            detectNodes()
        }

        binding.btnFpTestNode.setOnClickListener {
            testConfiguredNode()
        }

        binding.sliderFpLongTap.addOnChangeListener { _, value, fromUser ->
            val ms = value.toLong().coerceIn(
                FingerprintGestureConfig.MIN_LONG_TAP_MS,
                FingerprintGestureConfig.MAX_LONG_TAP_MS
            )
            binding.tvFpLongTapValue.text = "$ms ms"
            if (fromUser && !isUpdatingUi) {
                securityPrefs.fingerprintLongTapMs = ms
            }
        }

        binding.sliderFpDoubleTap.addOnChangeListener { _, value, fromUser ->
            val ms = value.toLong().coerceIn(
                FingerprintGestureConfig.MIN_DOUBLE_TAP_MS,
                FingerprintGestureConfig.MAX_DOUBLE_TAP_MS
            )
            binding.tvFpDoubleTapValue.text = "$ms ms"
            if (fromUser && !isUpdatingUi) {
                securityPrefs.fingerprintDoubleTapMs = ms
            }
        }
    }

    fun refresh() {
        isUpdatingUi = true
        try {
            val enabled = securityPrefs.fingerprintGesturesEnabled
            binding.switchFpMaster.isChecked = enabled

            binding.dropdownFpOffSingle.setText(securityPrefs.fingerprintScreenOffSingleTap.label, false)
            binding.dropdownFpOffDouble.setText(securityPrefs.fingerprintScreenOffDoubleTap.label, false)
            val onSingleAction = securityPrefs.fingerprintScreenOnSingleTap
            val onDoubleAction = securityPrefs.fingerprintScreenOnDoubleTap
            val onLongAction = securityPrefs.fingerprintScreenOnLongTap

            binding.dropdownFpOnSingle.setText(onSingleAction.label, false)
            binding.dropdownFpOnDouble.setText(onDoubleAction.label, false)
            binding.dropdownFpOnLong.setText(onLongAction.label, false)

            updateScreenOnAppRow(FingerprintGestureType.SINGLE_TAP, onSingleAction)
            updateScreenOnAppRow(FingerprintGestureType.DOUBLE_TAP, onDoubleAction)
            updateScreenOnAppRow(FingerprintGestureType.LONG_TAP, onLongAction)

            val nodePath = securityPrefs.fingerprintInputNodePath
            if (binding.etFpNodePath.text?.toString() != nodePath) {
                binding.etFpNodePath.setText(nodePath)
            }

            val longTapMs = securityPrefs.fingerprintLongTapMs
            binding.sliderFpLongTap.value = longTapMs.toFloat()
            binding.tvFpLongTapValue.text = "$longTapMs ms"

            val doubleTapMs = securityPrefs.fingerprintDoubleTapMs
            binding.sliderFpDoubleTap.value = doubleTapMs.toFloat()
            binding.tvFpDoubleTapValue.text = "$doubleTapMs ms"

            updateStatusBadgeAndChildState(enabled)
            renderNodeStatusText(nodePath, securityPrefs.fingerprintNodeConfirmed)
        } finally {
            isUpdatingUi = false
        }
    }

    fun release() {
        cancelActiveNodeTest?.invoke()
        cancelActiveNodeTest = null
    }

    private fun handleMasterToggleChanged(isChecked: Boolean) {
        if (!isChecked) {
            securityPrefs.fingerprintGesturesEnabled = false
            updateStatusBadgeAndChildState(false)
            return
        }

        val nodePath = binding.etFpNodePath.text?.toString()?.trim().orEmpty()
        if (!FingerprintEventParser.isValidInputNodePath(nodePath)) {
            revertMasterToggleOff()
            setSetupExpanded(true)
            binding.tvFpNodeStatus.text = "Set a valid /dev/input/eventX node first (tap Detect or enter path)."
            binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            binding.etFpNodePath.requestFocus()
            return
        }

        if (nodePath != securityPrefs.fingerprintInputNodePath) {
            securityPrefs.fingerprintInputNodePath = nodePath
        }

        if (!securityPrefs.fingerprintNodeConfirmed) {
            val dialog = AlertDialog.Builder(activity)
                .setTitle("Confirm Sensor Node")
                .setMessage(
                    "$nodePath has not been verified with a live tap yet. " +
                        "Run Test first to confirm it matches your fingerprint sensor, or enable anyway?"
                )
                .setNegativeButton("Test First") { _, _ ->
                    revertMasterToggleOff()
                    setSetupExpanded(true)
                    testConfiguredNode()
                }
                .setPositiveButton("Enable Anyway") { _, _ ->
                    securityPrefs.fingerprintGesturesEnabled = true
                    updateStatusBadgeAndChildState(true)
                }
                .setOnCancelListener {
                    revertMasterToggleOff()
                }
                .create()
            onShowDialog(dialog)
            dialog.show()
            return
        }

        securityPrefs.fingerprintGesturesEnabled = true
        updateStatusBadgeAndChildState(true)
    }

    private fun revertMasterToggleOff() {
        isUpdatingUi = true
        binding.switchFpMaster.isChecked = false
        isUpdatingUi = false
        securityPrefs.fingerprintGesturesEnabled = false
        updateStatusBadgeAndChildState(false)
    }

    private fun updateStatusBadgeAndChildState(enabled: Boolean) {
        val nodeValid = FingerprintEventParser.isValidInputNodePath(securityPrefs.fingerprintInputNodePath)
        val confirmed = securityPrefs.fingerprintNodeConfirmed

        when {
            !enabled -> {
                binding.tvFpStatusBadge.text = "Disabled"
                binding.tvFpStatusBadge.setTextColor(ContextCompat.getColor(activity, R.color.text_muted))
            }

            !nodeValid -> {
                binding.tvFpStatusBadge.text = "Node Needed"
                binding.tvFpStatusBadge.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            }

            !confirmed -> {
                binding.tvFpStatusBadge.text = "Unverified"
                binding.tvFpStatusBadge.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            }

            else -> {
                binding.tvFpStatusBadge.text = "Active"
                binding.tvFpStatusBadge.setTextColor(ContextCompat.getColor(activity, R.color.green_active))
            }
        }

        setViewHierarchyEnabled(binding.fpChildControlsContainer, enabled)
        binding.fpChildControlsContainer.alpha = if (enabled) 1.0f else 0.42f
    }

    private fun renderNodeStatusText(nodePath: String, confirmed: Boolean) {
        when {
            nodePath.isEmpty() -> {
                binding.tvFpNodeStatus.text = "Node not configured yet. Tap Detect or enter /dev/input/eventX."
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            }

            !FingerprintEventParser.isValidInputNodePath(nodePath) -> {
                binding.tvFpNodeStatus.text = "Invalid path format. Expected /dev/input/eventX."
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            }

            confirmed -> {
                binding.tvFpNodeStatus.text = "✓ Confirmed node: $nodePath"
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.green_active))
            }

            else -> {
                binding.tvFpNodeStatus.text = "Node set ($nodePath) — tap Test and touch the sensor to confirm."
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            }
        }
    }

    private fun setSetupExpanded(expanded: Boolean) {
        isSetupExpanded = expanded
        binding.fpSetupContainer.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.tvFpSetupToggleLabel.text = if (expanded) "Collapse ▴" else "Expand ▾"
    }

    private fun detectNodes() {
        binding.btnFpDetectNodes.isEnabled = false
        binding.tvFpNodeStatus.text = "Scanning /dev/input/* via root..."
        binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))

        RootPropertyHelper.detectInputDevicesAsync { candidates, success ->
            if (activity.isDestroyed) return@detectInputDevicesAsync
            binding.btnFpDetectNodes.isEnabled = true

            if (!success) {
                binding.tvFpNodeStatus.text = "Root access failed. Grant su in Magisk and try Detect again."
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
                return@detectInputDevicesAsync
            }

            if (candidates.isEmpty()) {
                binding.tvFpNodeStatus.text = "No /dev/input/eventX nodes found."
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
                return@detectInputDevicesAsync
            }

            showDevicePickerDialog(candidates)
        }
    }

    private fun showDevicePickerDialog(candidates: List<InputDeviceCandidate>) {
        val labels = candidates.map { candidate ->
            val tag = if (candidate.isLikelyFingerprint) " [Likely FP]" else ""
            "${candidate.path} — ${candidate.name}$tag"
        }.toTypedArray()

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Select Fingerprint Input Node")
            .setItems(labels) { _, which ->
                val chosen = candidates[which]
                isUpdatingUi = true
                binding.etFpNodePath.setText(chosen.path)
                isUpdatingUi = false
                securityPrefs.fingerprintInputNodePath = chosen.path
                updateStatusBadgeAndChildState(securityPrefs.fingerprintGesturesEnabled)
                renderNodeStatusText(chosen.path, confirmed = false)
                Toast.makeText(activity, "Selected ${chosen.path}. Tap Test to confirm.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()

        onShowDialog(dialog)
        dialog.show()
    }

    private fun testConfiguredNode() {
        cancelActiveNodeTest?.invoke()
        cancelActiveNodeTest = null

        val nodePath = binding.etFpNodePath.text?.toString()?.trim().orEmpty()
        if (!FingerprintEventParser.isValidInputNodePath(nodePath)) {
            binding.tvFpNodeStatus.text = "Invalid path. Use format /dev/input/eventX."
            binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            return
        }

        if (nodePath != securityPrefs.fingerprintInputNodePath) {
            securityPrefs.fingerprintInputNodePath = nodePath
        }

        binding.btnFpTestNode.isEnabled = false
        binding.btnFpTestNode.text = "Listening..."
        binding.tvFpNodeStatus.text = "Checking $nodePath..."
        binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.cyan_accent))

        cancelActiveNodeTest = RootPropertyHelper.testInputNodeForTapAsync(
            nodePath = nodePath,
            timeoutMs = 5_000L,
            onStatus = { message ->
                if (activity.isDestroyed) return@testInputNodeForTapAsync
                binding.tvFpNodeStatus.text = message
                binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.cyan_accent))
            },
            onComplete = { confirmed, message ->
                cancelActiveNodeTest = null
                if (activity.isDestroyed) return@testInputNodeForTapAsync
                binding.btnFpTestNode.isEnabled = true
                binding.btnFpTestNode.text = "Test"
                binding.tvFpNodeStatus.text = message
                if (confirmed) {
                    securityPrefs.fingerprintNodeConfirmed = true
                    binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.green_active))
                } else {
                    binding.tvFpNodeStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
                }
                updateStatusBadgeAndChildState(securityPrefs.fingerprintGesturesEnabled)
            }
        )
    }

    private fun updateScreenOnAppRow(
        gesture: FingerprintGestureType,
        action: FingerprintGestureAction
    ) {
        val (row, labelView) = when (gesture) {
            FingerprintGestureType.SINGLE_TAP -> binding.rowFpOnSingleApp to binding.tvFpOnSingleApp
            FingerprintGestureType.DOUBLE_TAP -> binding.rowFpOnDoubleApp to binding.tvFpOnDoubleApp
            FingerprintGestureType.LONG_TAP -> binding.rowFpOnLongApp to binding.tvFpOnLongApp
        }

        if (action != FingerprintGestureAction.OPEN_APP) {
            row.visibility = View.GONE
            return
        }

        row.visibility = View.VISIBLE
        renderSelectedAppLabel(labelView, securityPrefs.getFingerprintScreenOnAppPackage(gesture))
    }

    private fun renderSelectedAppLabel(labelView: TextView, packageName: String) {
        if (packageName.isEmpty()) {
            labelView.text = "No app selected"
            labelView.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            return
        }

        if (!LauncherUtils.isPackageInstalled(activity, packageName)) {
            labelView.text = "Not installed: $packageName"
            labelView.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            return
        }

        val appLabel = try {
            val info = activity.packageManager.getApplicationInfo(packageName, 0)
            activity.packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            packageName
        }
        labelView.text = "App: $appLabel"
        labelView.setTextColor(ContextCompat.getColor(activity, R.color.cyan_accent))
    }

    private fun showAppPickerDialog(gesture: FingerprintGestureType) {
        val apps = LauncherUtils.getInstalledLaunchableApps(activity)
        if (apps.isEmpty()) {
            Toast.makeText(activity, "No launchable apps found.", Toast.LENGTH_LONG).show()
            return
        }

        val gestureName = when (gesture) {
            FingerprintGestureType.SINGLE_TAP -> "Single Tap"
            FingerprintGestureType.DOUBLE_TAP -> "Double Tap"
            FingerprintGestureType.LONG_TAP -> "Long Tap"
        }

        val dialogBinding = DialogLauncherPickerBinding.inflate(LayoutInflater.from(activity))
        dialogBinding.tvPickerTitle.text = "Select App ($gestureName)"
        dialogBinding.tvPickerSubtitle.text =
            "Choose the app to launch on $gestureName when the screen is on and unlocked."

        val dialog = AlertDialog.Builder(activity)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val currentPkg = securityPrefs.getFingerprintScreenOnAppPackage(gesture)
        val adapter = LauncherAdapter(apps, currentPkg.ifEmpty { null }) { selected ->
            securityPrefs.setFingerprintScreenOnAppPackage(gesture, selected.packageName)
            updateScreenOnAppRow(gesture, FingerprintGestureAction.OPEN_APP)
            dialog.dismiss()
            Toast.makeText(
                activity,
                "$gestureName app: ${selected.label}",
                Toast.LENGTH_SHORT
            ).show()
        }

        dialogBinding.rvLaunchers.layoutManager = LinearLayoutManager(activity)
        dialogBinding.rvLaunchers.adapter = adapter
        dialogBinding.btnClosePicker.setOnClickListener { dialog.dismiss() }

        onShowDialog(dialog)
        dialog.show()
    }

    private fun setupDropdown(
        view: AutoCompleteTextView,
        options: List<FingerprintGestureAction>,
        onSelected: (FingerprintGestureAction) -> Unit
    ) {
        val labels = options.map { it.label }
        val adapter = ArrayAdapter(activity, R.layout.item_fp_dropdown, labels)
        view.setAdapter(adapter)
        view.setDropDownBackgroundResource(R.color.surface_elevated)
        view.setOnItemClickListener { _, _, position, _ ->
            if (isUpdatingUi) return@setOnItemClickListener
            options.getOrNull(position)?.let(onSelected)
        }
    }

    private fun setViewHierarchyEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                setViewHierarchyEnabled(view.getChildAt(i), enabled)
            }
        }
    }
}
