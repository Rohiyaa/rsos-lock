package com.rsos.lock.face

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.rsos.lock.data.FaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

sealed class EnrollmentState {
    data object Ready : EnrollmentState()
    data class Capturing(
        val capturedCount: Int,
        val targetCount: Int,
        val prompt: String,
        val feedback: String? = null
    ) : EnrollmentState()

    data object Saving : EnrollmentState()
    data class Completed(val userId: Long, val sampleCount: Int) : EnrollmentState()
    data class Error(val message: String) : EnrollmentState()
}

/**
 * Guides interactive front-camera enrollment of 7 quality, diverse face samples per user.
 * Raw camera frames are discarded immediately after embedding extraction.
 */
class FaceEnrollmentManager(
    context: Context,
    private val repository: FaceRepository = FaceRepository.getInstance(context),
    private val targetSamples: Int = DEFAULT_TARGET_SAMPLES
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager = FaceCameraManager(appContext)
    private val detector = FaceDetector(
        minFaceRatio = 0.18f,
        maxHeadYawDeg = 24f,
        maxHeadPitchDeg = 20f,
        maxHeadRollDeg = 22f,
        minMeanLuma = 40f,
        maxMeanLuma = 238f
    )
    private var embedder: FaceEmbedder? = null

    private val collectedEmbeddings = ArrayList<FloatArray>(targetSamples)
    private val collectedPoses = ArrayList<Pair<Float, Float>>(targetSamples)

    @Volatile
    private var isPreviewRunning = false

    @Volatile
    private var isCapturing = false

    @Volatile
    private var lastAttemptElapsedMs = 0L

    @Volatile
    private var lastAcceptedElapsedMs = 0L

    private var onStateChanged: ((EnrollmentState) -> Unit)? = null

    fun startPreview(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        listener: (EnrollmentState) -> Unit
    ) {
        onStateChanged = listener
        if (isPreviewRunning) return

        if (embedder == null) {
            try {
                embedder = FaceEmbedder(appContext)
            } catch (e: Exception) {
                listener(EnrollmentState.Error("Failed to initialize face model: ${e.message ?: "unknown"}"))
                return
            }
        }

        isPreviewRunning = true
        listener(EnrollmentState.Ready)

        cameraManager.startFrontCamera(
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            targetSize = Size(640, 480),
            onFrame = { imageProxy -> analyzeEnrollmentFrame(imageProxy) },
            onError = { reason ->
                mainHandler.post {
                    isPreviewRunning = false
                    isCapturing = false
                    onStateChanged?.invoke(EnrollmentState.Error(reason))
                }
            }
        )
    }

    fun beginCapture() {
        synchronized(collectedEmbeddings) {
            collectedEmbeddings.clear()
            collectedPoses.clear()
        }
        lastAcceptedElapsedMs = 0L
        lastAttemptElapsedMs = 0L
        isCapturing = true
        emitState(
            EnrollmentState.Capturing(
                capturedCount = 0,
                targetCount = targetSamples,
                prompt = promptForStep(0),
                feedback = "Hold steady in normal lighting"
            )
        )
    }

    fun stopCapture() {
        isCapturing = false
        synchronized(collectedEmbeddings) {
            collectedEmbeddings.clear()
            collectedPoses.clear()
        }
    }

    suspend fun saveEnrollment(userName: String, existingUserId: Long?): Long {
        val snapshot = synchronized(collectedEmbeddings) {
            collectedEmbeddings.map { it.copyOf() }
        }
        require(snapshot.size >= MIN_SAMPLES_TO_SAVE) {
            "At least $MIN_SAMPLES_TO_SAVE quality samples are required"
        }
        return withContext(Dispatchers.IO) {
            if (existingUserId != null && existingUserId > 0L) {
                repository.replaceUserEmbeddings(existingUserId, snapshot)
                val trimmed = userName.trim()
                if (trimmed.isNotEmpty()) {
                    repository.updateUserName(existingUserId, trimmed)
                }
                existingUserId
            } else {
                repository.registerUser(userName, snapshot)
            }
        }
    }

    fun stopPreview() {
        isPreviewRunning = false
        isCapturing = false
        cameraManager.stopCamera()
    }

    fun release() {
        stopPreview()
        onStateChanged = null
        cameraManager.release()
        detector.close()
        embedder?.close()
        embedder = null
    }

    private fun analyzeEnrollmentFrame(imageProxy: ImageProxy) {
        if (!isPreviewRunning || !isCapturing) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastAttemptElapsedMs < FRAME_INTERVAL_MS) return
        lastAttemptElapsedMs = now

        val currentCount = synchronized(collectedEmbeddings) { collectedEmbeddings.size }
        if (currentCount >= targetSamples) return

        when (val detection = detector.detectFromImageProxy(imageProxy)) {
            is FaceDetectionOutcome.NoFace -> {
                emitState(
                    EnrollmentState.Capturing(
                        capturedCount = currentCount,
                        targetCount = targetSamples,
                        prompt = promptForStep(currentCount),
                        feedback = "Position your face inside the preview"
                    )
                )
            }

            is FaceDetectionOutcome.MultipleFaces -> {
                emitState(
                    EnrollmentState.Capturing(
                        capturedCount = currentCount,
                        targetCount = targetSamples,
                        prompt = promptForStep(currentCount),
                        feedback = "Only one face should be visible"
                    )
                )
            }

            is FaceDetectionOutcome.PoorQuality -> {
                emitState(
                    EnrollmentState.Capturing(
                        capturedCount = currentCount,
                        targetCount = targetSamples,
                        prompt = promptForStep(currentCount),
                        feedback = "Center face in normal lighting and reduce tilt"
                    )
                )
            }

            is FaceDetectionOutcome.ValidFace -> {
                val sample = detection.sample
                if (now - lastAcceptedElapsedMs < MIN_CAPTURE_INTERVAL_MS) {
                    sample.uprightBitmap.recycle()
                    return
                }

                val activeEmbedder = embedder ?: run {
                    sample.uprightBitmap.recycle()
                    return
                }
                val yaw = sample.eulerY
                val pitch = sample.eulerX
                val embedding = activeEmbedder.embed(sample, recycleSource = true) ?: return

                var acceptedCount = -1
                var feedbackMsg: String? = null
                synchronized(collectedEmbeddings) {
                    if (collectedEmbeddings.size >= targetSamples) return

                    if (!isSampleDiverse(collectedEmbeddings, collectedPoses, embedding, yaw, pitch)) {
                        feedbackMsg = "Move head slightly to capture a new angle"
                    } else {
                        collectedEmbeddings.add(embedding)
                        collectedPoses.add(yaw to pitch)
                        acceptedCount = collectedEmbeddings.size
                        lastAcceptedElapsedMs = now
                    }
                }

                if (acceptedCount > 0) {
                    if (acceptedCount >= targetSamples) {
                        isCapturing = false
                        emitState(
                            EnrollmentState.Capturing(
                                capturedCount = acceptedCount,
                                targetCount = targetSamples,
                                prompt = "All samples captured",
                                feedback = "Ready to save profile"
                            )
                        )
                    } else {
                        emitState(
                            EnrollmentState.Capturing(
                                capturedCount = acceptedCount,
                                targetCount = targetSamples,
                                prompt = promptForStep(acceptedCount),
                                feedback = "Sample $acceptedCount captured"
                            )
                        )
                    }
                } else if (feedbackMsg != null) {
                    emitState(
                        EnrollmentState.Capturing(
                            capturedCount = currentCount,
                            targetCount = targetSamples,
                            prompt = promptForStep(currentCount),
                            feedback = feedbackMsg
                        )
                    )
                }
            }
        }
    }

    private fun isSampleDiverse(
        existingEmbeddings: List<FloatArray>,
        existingPoses: List<Pair<Float, Float>>,
        candidate: FloatArray,
        yaw: Float,
        pitch: Float
    ): Boolean {
        if (existingEmbeddings.isEmpty()) return true
        val lastPose = existingPoses.last()
        val poseDelta = abs(yaw - lastPose.first) + abs(pitch - lastPose.second)
        val maxSim = existingEmbeddings.maxOf { FaceMatcher.cosineSimilarity(it, candidate) }
        // Accept if embedding isn't near-identical OR user shifted pose noticeably
        return maxSim <= MAX_DUPLICATE_SIMILARITY || poseDelta >= MIN_POSE_DELTA_DEG
    }

    private fun promptForStep(step: Int): String {
        return when (step) {
            0 -> "Look straight ahead at the camera"
            1 -> "Turn your head slightly left"
            2 -> "Turn your head slightly right"
            3 -> "Tilt your chin slightly up"
            4 -> "Tilt your chin slightly down"
            5 -> "Look straight with a relaxed expression"
            else -> "Hold steady in natural light for final sample"
        }
    }

    private fun emitState(state: EnrollmentState) {
        mainHandler.post {
            onStateChanged?.invoke(state)
        }
    }

    companion object {
        const val DEFAULT_TARGET_SAMPLES = 7
        const val MIN_SAMPLES_TO_SAVE = 5
        private const val FRAME_INTERVAL_MS = 220L
        private const val MIN_CAPTURE_INTERVAL_MS = 650L
        private const val MAX_DUPLICATE_SIMILARITY = 0.965f
        private const val MIN_POSE_DELTA_DEG = 6.5f
    }
}
