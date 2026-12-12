package com.rsos.lock.ui

import android.view.View
import androidx.core.content.ContextCompat
import com.rsos.lock.R
import com.rsos.lock.databinding.ActivityMainBinding
import com.rsos.lock.face.FaceRecognitionResult
import com.rsos.lock.face.GreetingFormatter

/**
 * Passive lock-screen greeting renderer.
 * Displays personalized greetings or a high-confidence intruder greeting without interfering
 * with PIN input, swipe unlock, or touch targets.
 */
class FaceRecognitionView(private val binding: ActivityMainBinding) {

    private var recognizedUserName: String? = null

    fun render(result: FaceRecognitionResult) {
        when (result) {
            is FaceRecognitionResult.Recognized -> {
                recognizedUserName = result.userName
                showRecognizedGreeting(result.userName)
            }

            is FaceRecognitionResult.Unmatched -> {
                if (recognizedUserName != null) return
                if (GreetingFormatter.shouldShowIntruderGreeting(result.nonMatchConfidence)) {
                    showIntruderGreeting()
                } else {
                    clear()
                }
            }

            is FaceRecognitionResult.Idle,
            is FaceRecognitionResult.NoFace,
            is FaceRecognitionResult.MultipleFaces,
            is FaceRecognitionResult.PoorQuality,
            is FaceRecognitionResult.Evaluating,
            is FaceRecognitionResult.CameraError -> {
                if (recognizedUserName != null) {
                    showRecognizedGreeting(recognizedUserName!!)
                } else {
                    clear()
                }
            }
        }
    }

    fun refreshTimeGreetingIfVisible() {
        val name = recognizedUserName ?: return
        showRecognizedGreeting(name)
    }

    fun clear() {
        recognizedUserName = null
        binding.tvFaceGreetingName.visibility = View.GONE
        binding.tvFaceGreetingTime.visibility = View.GONE
        binding.tvFaceUnmatched.visibility = View.GONE
        binding.faceGreetingContainer.visibility = View.GONE
    }

    private fun showRecognizedGreeting(userName: String) {
        val context = binding.root.context
        binding.tvFaceGreetingName.text = "Hello, $userName"
        binding.tvFaceGreetingName.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        binding.tvFaceGreetingTime.text = GreetingFormatter.timeGreeting()
        binding.tvFaceGreetingName.visibility = View.VISIBLE
        binding.tvFaceGreetingTime.visibility = View.VISIBLE
        binding.tvFaceUnmatched.visibility = View.GONE
        binding.faceGreetingContainer.visibility = View.VISIBLE
    }

    private fun showIntruderGreeting() {
        val context = binding.root.context
        binding.tvFaceGreetingName.text = "Hello, Intruder"
        binding.tvFaceGreetingName.setTextColor(ContextCompat.getColor(context, R.color.red_error))
        binding.tvFaceGreetingName.visibility = View.VISIBLE
        binding.tvFaceGreetingTime.visibility = View.GONE
        binding.tvFaceUnmatched.visibility = View.GONE
        binding.faceGreetingContainer.visibility = View.VISIBLE
    }
}
