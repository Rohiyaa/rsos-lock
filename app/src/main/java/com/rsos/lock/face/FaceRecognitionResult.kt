package com.rsos.lock.face

import java.util.Calendar

/**
 * Outcome emitted by the passive on-device face recognition pipeline.
 */
sealed class FaceRecognitionResult {
    data object Idle : FaceRecognitionResult()
    data object NoFace : FaceRecognitionResult()
    data object MultipleFaces : FaceRecognitionResult()
    data object PoorQuality : FaceRecognitionResult()
    data object Evaluating : FaceRecognitionResult()
    data class Recognized(
        val userId: Long,
        val userName: String,
        val similarity: Float
    ) : FaceRecognitionResult()
    data class Unmatched(
        val bestSimilarity: Float,
        val nonMatchConfidence: Float = 0f
    ) : FaceRecognitionResult()
    data class CameraError(val reason: String) : FaceRecognitionResult()
}

object GreetingFormatter {

    fun shouldShowIntruderGreeting(nonMatchConfidence: Float): Boolean {
        return nonMatchConfidence > FaceMatcher.INTRUDER_CONFIDENCE_THRESHOLD
    }

    fun timeGreeting(calendar: Calendar = Calendar.getInstance()): String {
        return greetingForHour(calendar.get(Calendar.HOUR_OF_DAY))
    }

    fun greetingForHour(hourOfDay: Int): String {
        return when (hourOfDay) {
            in 5..11 -> "Good Morning"
            in 12..16 -> "Good Afternoon"
            else -> "Good Evening"
        }
    }
}
