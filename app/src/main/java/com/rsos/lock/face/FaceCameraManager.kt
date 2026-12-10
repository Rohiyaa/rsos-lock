package com.rsos.lock.face

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Manages the CameraX front-camera lifecycle strictly bound to a visible [LifecycleOwner].
 * Guarantees proper cleanup of [ImageProxy], [ImageAnalysis], [ProcessCameraProvider],
 * and the dedicated background analyzer executor.
 */
class FaceCameraManager(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var imageAnalysis: ImageAnalysis? = null

    @Volatile
    private var analysisExecutor: ExecutorService? = null

    @Volatile
    private var isStarted = false

    fun startFrontCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView? = null,
        targetSize: Size = Size(480, 360),
        onFrame: (ImageProxy) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isStarted) return
        isStarted = true

        val executor = ensureExecutor()
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            if (!isStarted) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                bindUseCases(
                    provider = provider,
                    lifecycleOwner = lifecycleOwner,
                    previewView = previewView,
                    targetSize = targetSize,
                    executor = executor,
                    onFrame = onFrame,
                    onError = onError
                )
            } catch (e: Exception) {
                isStarted = false
                onError(e.message ?: "Unable to start front camera")
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun bindUseCases(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView?,
        targetSize: Size,
        executor: ExecutorService,
        onFrame: (ImageProxy) -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            val selector = CameraSelector.DEFAULT_FRONT_CAMERA
            if (!provider.hasCamera(selector)) {
                isStarted = false
                onError("Front camera unavailable")
                return
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        targetSize,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()

            analysis.setAnalyzer(executor) { imageProxy ->
                if (!isStarted) {
                    imageProxy.close()
                    return@setAnalyzer
                }
                try {
                    onFrame(imageProxy)
                } finally {
                    imageProxy.close()
                }
            }

            provider.unbindAll()
            if (previewView != null) {
                val preview = Preview.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .build()
                preview.surfaceProvider = previewView.surfaceProvider
                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            } else {
                provider.bindToLifecycle(lifecycleOwner, selector, analysis)
            }
            imageAnalysis = analysis
        } catch (e: Exception) {
            isStarted = false
            onError(e.message ?: "Front camera bind failed")
        }
    }

    fun stopCamera() {
        isStarted = false
        val runnable = Runnable {
            try {
                imageAnalysis?.clearAnalyzer()
            } catch (_: Exception) {
            }
            imageAnalysis = null

            try {
                cameraProvider?.unbindAll()
            } catch (_: Exception) {
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            mainHandler.post(runnable)
        }
    }

    fun release() {
        stopCamera()
        cameraProvider = null
        val exec = analysisExecutor
        analysisExecutor = null
        if (exec != null && !exec.isShutdown) {
            exec.shutdown()
            try {
                exec.awaitTermination(300L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun ensureExecutor(): ExecutorService {
        val current = analysisExecutor
        if (current != null && !current.isShutdown) return current
        return Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rsos-face-cam").apply { isDaemon = true }
        }.also { analysisExecutor = it }
    }
}
