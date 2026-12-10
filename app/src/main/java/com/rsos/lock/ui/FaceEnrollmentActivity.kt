package com.rsos.lock.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.rsos.lock.R
import com.rsos.lock.databinding.ActivityFaceEnrollmentBinding
import com.rsos.lock.face.EnrollmentState
import com.rsos.lock.face.FaceEnrollmentManager
import kotlinx.coroutines.launch

class FaceEnrollmentActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFaceEnrollmentBinding
    private lateinit var enrollmentManager: FaceEnrollmentManager

    private var existingUserId: Long = -1L
    private var isSaving = false
    private var hasEnoughSamples = false

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            binding.tvCameraPermissionOverlay.visibility = View.GONE
            startCameraPreview()
        } else {
            showPermissionDeniedState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFaceEnrollmentBinding.inflate(layoutInflater)
        setContentView(binding.root)

        enrollmentManager = FaceEnrollmentManager(this)
        existingUserId = intent.getLongExtra(EXTRA_USER_ID, -1L)
        val prefilledName = intent.getStringExtra(EXTRA_USER_NAME).orEmpty()

        if (existingUserId > 0L) {
            binding.tvEnrollmentTitle.text = "Re-enroll Face Profile"
            binding.etUserName.setText(prefilledName)
        } else if (prefilledName.isNotBlank()) {
            binding.etUserName.setText(prefilledName)
        }

        setupActions()
    }

    override fun onStart() {
        super.onStart()
        if (hasCameraPermission()) {
            binding.tvCameraPermissionOverlay.visibility = View.GONE
            startCameraPreview()
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStop() {
        super.onStop()
        enrollmentManager.stopPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        enrollmentManager.release()
    }

    private fun setupActions() {
        binding.btnBackEnrollment.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }

        binding.btnStartCapture.setOnClickListener {
            if (isSaving) return@setOnClickListener
            if (!hasCameraPermission()) {
                requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                return@setOnClickListener
            }

            val name = binding.etUserName.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                binding.tilUserName.error = "Enter a display name first"
                return@setOnClickListener
            }
            binding.tilUserName.error = null
            binding.etUserName.isEnabled = false
            hasEnoughSamples = false
            binding.btnSaveEnrollment.isEnabled = false
            binding.btnStartCapture.text = "Restart Capture"
            enrollmentManager.beginCapture()
        }

        binding.btnSaveEnrollment.setOnClickListener {
            saveProfile()
        }
    }

    private fun startCameraPreview() {
        enrollmentManager.startPreview(
            lifecycleOwner = this,
            previewView = binding.previewViewEnrollment
        ) { state ->
            renderState(state)
        }
    }

    private fun renderState(state: EnrollmentState) {
        when (state) {
            is EnrollmentState.Ready -> {
                binding.btnStartCapture.isEnabled = true
                binding.cardCameraPreview.strokeColor =
                    ContextCompat.getColor(this, R.color.border_subtle)
            }

            is EnrollmentState.Capturing -> {
                binding.tvEnrollmentPrompt.text = state.prompt
                binding.tvSampleCounter.text = "${state.capturedCount} / ${state.targetCount}"
                binding.progressEnrollment.max = state.targetCount
                binding.progressEnrollment.progress = state.capturedCount
                binding.tvEnrollmentFeedback.text = state.feedback.orEmpty()

                val completed = state.capturedCount >= state.targetCount
                hasEnoughSamples = state.capturedCount >= FaceEnrollmentManager.MIN_SAMPLES_TO_SAVE
                binding.btnSaveEnrollment.isEnabled = hasEnoughSamples && !isSaving
                binding.cardCameraPreview.strokeColor = ContextCompat.getColor(
                    this,
                    if (completed) R.color.green_active else R.color.cyan_accent
                )
            }

            is EnrollmentState.Saving -> {
                binding.btnStartCapture.isEnabled = false
                binding.btnSaveEnrollment.isEnabled = false
                binding.tvEnrollmentPrompt.text = "Saving encrypted profile..."
            }

            is EnrollmentState.Completed -> {
                setResult(RESULT_OK)
                finish()
            }

            is EnrollmentState.Error -> {
                binding.etUserName.isEnabled = true
                binding.btnStartCapture.isEnabled = true
                binding.btnSaveEnrollment.isEnabled = false
                binding.tvEnrollmentPrompt.text = "Camera unavailable"
                binding.tvEnrollmentFeedback.text = state.message
                binding.cardCameraPreview.strokeColor =
                    ContextCompat.getColor(this, R.color.red_error)
            }
        }
    }

    private fun saveProfile() {
        if (isSaving || !hasEnoughSamples) return
        val name = binding.etUserName.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            binding.tilUserName.error = "Display name cannot be blank"
            binding.etUserName.isEnabled = true
            return
        }

        isSaving = true
        renderState(EnrollmentState.Saving)

        lifecycleScope.launch {
            try {
                val userId = enrollmentManager.saveEnrollment(
                    userName = name,
                    existingUserId = existingUserId.takeIf { it > 0L }
                )
                renderState(EnrollmentState.Completed(userId, FaceEnrollmentManager.DEFAULT_TARGET_SAMPLES))
            } catch (e: Exception) {
                isSaving = false
                binding.etUserName.isEnabled = true
                binding.btnStartCapture.isEnabled = true
                binding.tvEnrollmentFeedback.text = e.message ?: "Failed to save face profile"
            }
        }
    }

    private fun showPermissionDeniedState() {
        binding.tvCameraPermissionOverlay.visibility = View.VISIBLE
        binding.btnStartCapture.text = "Grant Camera"
        binding.btnSaveEnrollment.isEnabled = false
        binding.tvEnrollmentPrompt.text = "Camera permission needed"
        binding.tvEnrollmentFeedback.text =
            "Grant front camera permission to capture local face embeddings."
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val EXTRA_USER_ID = "extra_face_user_id"
        private const val EXTRA_USER_NAME = "extra_face_user_name"

        fun createIntent(
            context: Context,
            userId: Long? = null,
            userName: String? = null
        ): Intent {
            return Intent(context, FaceEnrollmentActivity::class.java).apply {
                if (userId != null && userId > 0L) {
                    putExtra(EXTRA_USER_ID, userId)
                }
                if (!userName.isNullOrBlank()) {
                    putExtra(EXTRA_USER_NAME, userName)
                }
            }
        }
    }
}
