package com.rsos.lock.face

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.lifecycle.LifecycleOwner
import com.rsos.lock.data.EnrolledUserEmbeddings
import com.rsos.lock.data.FaceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Coordinates the passive on-device face recognition pipeline for the visible lock screen.
 *
 * Battery & privacy safeguards:
 * - Only runs while [MainActivity] is visible, locked, and interactive.
 * - Throttles frame inference to [analysisIntervalMs].
 * - Requires multi-frame consensus before emitting [FaceRecognitionResult.Recognized] or [FaceRecognitionResult.Unmatched].
 * - Automatically stops the camera once a user is reliably identified or after [maxScanDurationMs].
 * - Never triggers device unlock or modifies PIN/swipe authentication.
 */
class FaceRecognitionManager(
    context: Context,
    private val repository: FaceRepository = FaceRepository.getInstance(context),
    private val matcher: FaceMatcher = FaceMatcher(),
    private val analysisIntervalMs: Long = DEFAULT_ANALYSIS_INTERVAL_MS,
    private val requiredMatchStreak: Int = DEFAULT_MATCH_STREAK,
    private val requiredUnmatchedStreak: Int = DEFAULT_UNMATCHED_STREAK,
    private val maxScanDurationMs: Long = DEFAULT_MAX_SCAN_DURATION_MS
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cameraManager = FaceCameraManager(appContext)

    private var faceDetector: FaceDetector? = null
    private var faceEmbedder: FaceEmbedder? = null

    @Volatile
    private var enrolledUsers: List<EnrolledUserEmbeddings> = emptyList()

    @Volatile
    private var isScanning = false

    @Volatile
    private var isMatchLockedIn = false

    @Volatile
    private var lastAnalyzedElapsedMs = 0L

    private var candidateUserId: Long? = null
    private var matchStreak = 0
    private var unmatchedStreak = 0
    private val recentUnmatchedScores = ArrayDeque<Float>()
    private var scanGeneration = 0
    private var onResultListener: ((FaceRecognitionResult) -> Unit)? = null

    private val scanTimeoutRunnable = Runnable {
        if (isScanning && !isMatchLockedIn) {
            stopRecognition(resetMatchState = false)
            onResultListener?.invoke(FaceRecognitionResult.Idle)
        }
    }

    fun startRecognition(
        lifecycleOwner: LifecycleOwner,
        onResult: (FaceRecognitionResult) -> Unit
    ) {
        if (isScanning || isMatchLockedIn) return
        onResultListener = onResult
        val generation = ++scanGeneration

        scope.launch {
            val users = repository.getActiveEnrolledUsers()
            if (generation != scanGeneration) return@launch

            enrolledUsers = users
            if (users.isEmpty()) {
                onResult(FaceRecognitionResult.Idle)
                return@launch
            }

            if (!ensurePipelineInitialized()) {
                onResult(FaceRecognitionResult.CameraError("Face recognition model unavailable"))
                return@launch
            }

            resetStreaks()
            isScanning = true
            lastAnalyzedElapsedMs = 0L
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            mainHandler.postDelayed(scanTimeoutRunnable, maxScanDurationMs)

            cameraManager.startFrontCamera(
                lifecycleOwner = lifecycleOwner,
                onFrame = { imageProxy -> processFrame(imageProxy, generation) },
                onError = { reason ->
                    mainHandler.post {
                        if (generation == scanGeneration) {
                            stopRecognition(resetMatchState = false)
                            onResultListener?.invoke(FaceRecognitionResult.CameraError(reason))
                        }
                    }
                }
            )
        }
    }

    fun stopRecognition(resetMatchState: Boolean = true) {
        scanGeneration++
        isScanning = false
        mainHandler.removeCallbacks(scanTimeoutRunnable)
        cameraManager.stopCamera()
        if (resetMatchState) {
            isMatchLockedIn = false
            resetStreaks()
        }
    }

    fun resetForNewWakeSession() {
        stopRecognition(resetMatchState = true)
    }

    fun release() {
        stopRecognition(resetMatchState = true)
        onResultListener = null
        cameraManager.release()
        faceDetector?.close()
        faceDetector = null
        faceEmbedder?.close()
        faceEmbedder = null
        scope.cancel()
    }

    private fun ensurePipelineInitialized(): Boolean {
        return try {
            if (faceDetector == null) {
                faceDetector = FaceDetector()
            }
            if (faceEmbedder == null) {
                faceEmbedder = FaceEmbedder(appContext)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun processFrame(imageProxy: ImageProxy, generation: Int) {
        if (!isScanning || isMatchLockedIn || generation != scanGeneration) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastAnalyzedElapsedMs < analysisIntervalMs) return
        lastAnalyzedElapsedMs = now

        val detector = faceDetector ?: return
        val embedder = faceEmbedder ?: return

        when (val detection = detector.detectFromImageProxy(imageProxy)) {
            is FaceDetectionOutcome.NoFace -> {
                resetStreaks()
                dispatchResult(generation, FaceRecognitionResult.NoFace)
            }

            is FaceDetectionOutcome.MultipleFaces -> {
                resetStreaks()
                dispatchResult(generation, FaceRecognitionResult.MultipleFaces)
            }

            is FaceDetectionOutcome.PoorQuality -> {
                dispatchResult(generation, FaceRecognitionResult.PoorQuality)
            }

            is FaceDetectionOutcome.ValidFace -> {
                val embedding = embedder.embed(detection.sample, recycleSource = true)
                    ?: return
                val decision = matcher.match(embedding, enrolledUsers)
                handleMatchDecision(decision, generation)
            }
        }
    }

    private fun handleMatchDecision(decision: FaceMatchDecision, generation: Int) {
        when (decision) {
            is FaceMatchDecision.NoEnrolledUsers -> {
                resetStreaks()
                mainHandler.post {
                    if (generation == scanGeneration) {
                        stopRecognition(resetMatchState = false)
                        onResultListener?.invoke(FaceRecognitionResult.Idle)
                    }
                }
            }

            is FaceMatchDecision.Matched -> {
                unmatchedStreak = 0
                recentUnmatchedScores.clear()
                if (candidateUserId == decision.userId) {
                    matchStreak++
                } else {
                    candidateUserId = decision.userId
                    matchStreak = 1
                }

                if (matchStreak >= requiredMatchStreak) {
                    isMatchLockedIn = true
                    mainHandler.post {
                        if (generation == scanGeneration) {
                            stopRecognition(resetMatchState = false)
                            onResultListener?.invoke(
                                FaceRecognitionResult.Recognized(
                                    userId = decision.userId,
                                    userName = decision.userName,
                                    similarity = decision.score
                                )
                            )
                        }
                    }
                } else {
                    dispatchResult(generation, FaceRecognitionResult.Evaluating)
                }
            }

            is FaceMatchDecision.Uncertain,
            is FaceMatchDecision.Unknown -> {
                candidateUserId = null
                matchStreak = 0
                unmatchedStreak++
                val bestScore = when (decision) {
                    is FaceMatchDecision.Uncertain -> decision.bestScore
                    is FaceMatchDecision.Unknown -> decision.bestScore
                    else -> 0f
                }
                recentUnmatchedScores.addLast(bestScore)
                val maxWindow = requiredUnmatchedStreak.coerceAtLeast(1)
                while (recentUnmatchedScores.size > maxWindow) {
                    recentUnmatchedScores.removeFirst()
                }
                val smoothedScore = recentUnmatchedScores.average().toFloat()
                val nonMatchConfidence = if (decision is FaceMatchDecision.Unknown) {
                    matcher.computeNonMatchConfidence(smoothedScore)
                } else {
                    0f
                }
                if (unmatchedStreak >= requiredUnmatchedStreak) {
                    dispatchResult(
                        generation,
                        FaceRecognitionResult.Unmatched(
                            bestSimilarity = smoothedScore,
                            nonMatchConfidence = nonMatchConfidence
                        )
                    )
                } else {
                    dispatchResult(generation, FaceRecognitionResult.Evaluating)
                }
            }
        }
    }

    private fun dispatchResult(generation: Int, result: FaceRecognitionResult) {
        mainHandler.post {
            if (isScanning && !isMatchLockedIn && generation == scanGeneration) {
                onResultListener?.invoke(result)
            }
        }
    }

    private fun resetStreaks() {
        candidateUserId = null
        matchStreak = 0
        unmatchedStreak = 0
        recentUnmatchedScores.clear()
    }

    companion object {
        private const val DEFAULT_ANALYSIS_INTERVAL_MS = 280L
        private const val DEFAULT_MATCH_STREAK = 3
        private const val DEFAULT_UNMATCHED_STREAK = 4
        private const val DEFAULT_MAX_SCAN_DURATION_MS = 20_000L
    }
}
