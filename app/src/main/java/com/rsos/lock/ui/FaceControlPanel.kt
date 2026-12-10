package com.rsos.lock.ui

import android.Manifest
import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.rsos.lock.R
import com.rsos.lock.SecurityPrefs
import com.rsos.lock.data.FaceRepository
import com.rsos.lock.data.FaceUserSummary
import com.rsos.lock.databinding.ActivityMainBinding
import com.rsos.lock.databinding.DialogEditFaceUserBinding
import kotlinx.coroutines.launch

/**
 * Controller for the "Face Recognition" card inside the Control Panel.
 */
class FaceControlPanel(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val securityPrefs: SecurityPrefs,
    private val repository: FaceRepository,
    private val onLaunchEnrollment: (userId: Long?, userName: String?) -> Unit,
    private val onRequestCameraPermission: () -> Unit,
    private val onShowDialog: (AlertDialog) -> Unit,
    private val onProfilesChanged: () -> Unit
) {

    private var isUpdatingSwitchUi = false
    private val adapter = FaceUserAdapter(
        onEditName = { summary -> showEditNameDialog(summary) },
        onReenroll = { summary -> onLaunchEnrollment(summary.user.id, summary.user.name) },
        onDelete = { summary -> showDeleteConfirmation(summary) }
    )

    fun setup() {
        binding.rvFaceUsers.layoutManager = LinearLayoutManager(activity)
        binding.rvFaceUsers.adapter = adapter
        binding.rvFaceUsers.isNestedScrollingEnabled = false

        binding.switchFaceGreeting.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitchUi) return@setOnCheckedChangeListener
            securityPrefs.faceRecognitionEnabled = isChecked
            updateBadgeUi(isChecked)
            onProfilesChanged()
        }

        binding.btnAddFaceUser.setOnClickListener {
            onLaunchEnrollment(null, null)
        }

        binding.btnGrantCameraPermission.setOnClickListener {
            onRequestCameraPermission()
        }
    }

    fun refresh() {
        val enabled = securityPrefs.faceRecognitionEnabled
        isUpdatingSwitchUi = true
        binding.switchFaceGreeting.isChecked = enabled
        isUpdatingSwitchUi = false
        updateBadgeUi(enabled)

        val hasCam = ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasCam) {
            binding.tvCameraPermStatus.text = "✓ Front camera permission granted"
            binding.tvCameraPermStatus.setTextColor(ContextCompat.getColor(activity, R.color.green_active))
            binding.btnGrantCameraPermission.visibility = View.GONE
        } else {
            binding.tvCameraPermStatus.text = "✕ Camera permission missing (optional)"
            binding.tvCameraPermStatus.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
            binding.btnGrantCameraPermission.visibility = View.VISIBLE
        }

        activity.lifecycleScope.launch {
            val users = repository.getAllUsersSummary()
            if (activity.isDestroyed) return@launch
            adapter.submitList(users)
            if (users.isEmpty()) {
                binding.tvNoFaceUsers.visibility = View.VISIBLE
                binding.rvFaceUsers.visibility = View.GONE
            } else {
                binding.tvNoFaceUsers.visibility = View.GONE
                binding.rvFaceUsers.visibility = View.VISIBLE
            }
        }
    }

    private fun updateBadgeUi(enabled: Boolean) {
        if (enabled) {
            binding.tvFaceRecBadge.text = "Greeting Active"
            binding.tvFaceRecBadge.setTextColor(ContextCompat.getColor(activity, R.color.green_active))
        } else {
            binding.tvFaceRecBadge.text = "Paused"
            binding.tvFaceRecBadge.setTextColor(ContextCompat.getColor(activity, R.color.amber_warning))
        }
    }

    private fun showEditNameDialog(summary: FaceUserSummary) {
        val dialogBinding = DialogEditFaceUserBinding.inflate(LayoutInflater.from(activity))
        dialogBinding.etEditUserName.setText(summary.user.name)
        dialogBinding.etEditUserName.setSelection(summary.user.name.length)

        val dialog = AlertDialog.Builder(activity)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogBinding.btnCancelEditUser.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSaveEditUser.setOnClickListener {
            val newName = dialogBinding.etEditUserName.text?.toString()?.trim().orEmpty()
            if (newName.isEmpty()) {
                dialogBinding.tvEditUserError.visibility = View.VISIBLE
                dialogBinding.tvEditUserError.text = "Display name cannot be blank."
                return@setOnClickListener
            }

            activity.lifecycleScope.launch {
                repository.updateUserName(summary.user.id, newName)
                dialog.dismiss()
                refresh()
                onProfilesChanged()
            }
        }

        onShowDialog(dialog)
        dialog.show()
    }

    private fun showDeleteConfirmation(summary: FaceUserSummary) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Delete Face Profile")
            .setMessage("Remove ${summary.user.name} and all ${summary.sampleCount} stored face embeddings?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                activity.lifecycleScope.launch {
                    repository.deleteUser(summary.user.id)
                    refresh()
                    onProfilesChanged()
                }
            }
            .create()

        onShowDialog(dialog)
        dialog.show()
    }
}
