package com.rsos.lock.face

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.media.Image
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.io.Closeable
import kotlin.math.abs

data class DetectedFaceSample(
    val uprightBitmap: Bitmap,
    val boundingBox: Rect,
    val leftEye: PointF?,
    val rightEye: PointF?,
    val eulerX: Float,
    val eulerY: Float,
    val eulerZ: Float,
    val meanLuma: Float
)

sealed class FaceDetectionOutcome {
    data object NoFace : FaceDetectionOutcome()
    data object MultipleFaces : FaceDetectionOutcome()
    data object PoorQuality : FaceDetectionOutcome()
    data class ValidFace(val sample: DetectedFaceSample) : FaceDetectionOutcome()
}

/**
 * Google ML Kit face detector wrapper.
 * Strictly handles face detection, landmark extraction, and basic frame quality gating;
 * numerical identity embeddings are generated separately by [FaceEmbedder].
 */
class FaceDetector(
    private val minFaceRatio: Float = 0.16f,
    private val maxHeadYawDeg: Float = 26f,
    private val maxHeadPitchDeg: Float = 22f,
    private val maxHeadRollDeg: Float = 28f,
    private val minMeanLuma: Float = 32f,
    private val maxMeanLuma: Float = 242f
) : Closeable {

    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(minFaceRatio)
            .build()
    )

    @Volatile
    private var isClosed = false

    @OptIn(ExperimentalGetImage::class)
    fun detectFromImageProxy(imageProxy: ImageProxy): FaceDetectionOutcome {
        if (isClosed) return FaceDetectionOutcome.NoFace
        val mediaImage = imageProxy.image ?: return FaceDetectionOutcome.NoFace
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees

        val inputImage = InputImage.fromMediaImage(mediaImage, rotationDegrees)
        val faces = try {
            Tasks.await(detector.process(inputImage))
        } catch (_: Exception) {
            return FaceDetectionOutcome.NoFace
        }

        if (faces.isEmpty()) return FaceDetectionOutcome.NoFace
        if (faces.size > 1) return FaceDetectionOutcome.MultipleFaces

        val face = faces[0]
        val uprightWidth = if (rotationDegrees == 90 || rotationDegrees == 270) {
            imageProxy.height
        } else {
            imageProxy.width
        }
        val uprightHeight = if (rotationDegrees == 90 || rotationDegrees == 270) {
            imageProxy.width
        } else {
            imageProxy.height
        }

        if (!isFaceQualityAcceptable(face, uprightWidth, uprightHeight)) {
            return FaceDetectionOutcome.PoorQuality
        }

        val meanLuma = estimateFaceRegionLuma(
            mediaImage = mediaImage,
            rotationDegrees = rotationDegrees,
            uprightBox = face.boundingBox,
            uprightWidth = uprightWidth,
            uprightHeight = uprightHeight
        )
        if (meanLuma < minMeanLuma || meanLuma > maxMeanLuma) {
            return FaceDetectionOutcome.PoorQuality
        }

        val uprightBitmap = yuv420ToUprightBitmap(mediaImage, rotationDegrees)
            ?: return FaceDetectionOutcome.PoorQuality

        val clampedBox = clampRect(face.boundingBox, uprightBitmap.width, uprightBitmap.height)
        if (clampedBox.width() < MIN_FACE_PIXELS || clampedBox.height() < MIN_FACE_PIXELS) {
            uprightBitmap.recycle()
            return FaceDetectionOutcome.PoorQuality
        }

        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position?.let { PointF(it.x, it.y) }
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position?.let { PointF(it.x, it.y) }

        return FaceDetectionOutcome.ValidFace(
            DetectedFaceSample(
                uprightBitmap = uprightBitmap,
                boundingBox = clampedBox,
                leftEye = leftEye,
                rightEye = rightEye,
                eulerX = face.headEulerAngleX,
                eulerY = face.headEulerAngleY,
                eulerZ = face.headEulerAngleZ,
                meanLuma = meanLuma
            )
        )
    }

    private fun isFaceQualityAcceptable(face: Face, frameW: Int, frameH: Int): Boolean {
        val box = face.boundingBox
        val minDim = minOf(frameW, frameH)
        if (box.width() < MIN_FACE_PIXELS || box.height() < MIN_FACE_PIXELS) return false
        if (box.width() < minDim * minFaceRatio * 0.85f) return false

        // Reject faces clipped heavily by frame borders
        val visibleLeft = box.left.coerceAtLeast(0)
        val visibleTop = box.top.coerceAtLeast(0)
        val visibleRight = box.right.coerceAtMost(frameW)
        val visibleBottom = box.bottom.coerceAtMost(frameH)
        val visibleArea = (visibleRight - visibleLeft).coerceAtLeast(0) *
            (visibleBottom - visibleTop).coerceAtLeast(0)
        val totalArea = (box.width() * box.height()).coerceAtLeast(1)
        if (visibleArea.toFloat() / totalArea.toFloat() < 0.82f) return false

        if (abs(face.headEulerAngleY) > maxHeadYawDeg) return false
        if (abs(face.headEulerAngleX) > maxHeadPitchDeg) return false
        if (abs(face.headEulerAngleZ) > maxHeadRollDeg) return false
        return true
    }

    private fun estimateFaceRegionLuma(
        mediaImage: Image,
        rotationDegrees: Int,
        uprightBox: Rect,
        uprightWidth: Int,
        uprightHeight: Int
    ): Float {
        val yPlane = mediaImage.planes[0]
        val yBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val rawW = mediaImage.width
        val rawH = mediaImage.height

        val box = clampRect(uprightBox, uprightWidth, uprightHeight)
        if (box.width() <= 0 || box.height() <= 0) return 0f

        var sum = 0L
        var count = 0
        val stepX = (box.width() / 8).coerceAtLeast(1)
        val stepY = (box.height() / 8).coerceAtLeast(1)

        var uy = box.top
        while (uy < box.bottom) {
            var ux = box.left
            while (ux < box.right) {
                val rawX: Int
                val rawY: Int
                when (rotationDegrees) {
                    90 -> {
                        rawX = uy
                        rawY = rawH - 1 - ux
                    }
                    180 -> {
                        rawX = rawW - 1 - ux
                        rawY = rawH - 1 - uy
                    }
                    270 -> {
                        rawX = rawW - 1 - uy
                        rawY = ux
                    }
                    else -> {
                        rawX = ux
                        rawY = uy
                    }
                }
                if (rawX in 0 until rawW && rawY in 0 until rawH) {
                    val idx = rawY * rowStride + rawX * pixelStride
                    if (idx in 0 until yBuffer.limit()) {
                        sum += (yBuffer.get(idx).toInt() and 0xFF)
                        count++
                    }
                }
                ux += stepX
            }
            uy += stepY
        }

        return if (count > 0) sum.toFloat() / count else 0f
    }

    private fun yuv420ToUprightBitmap(image: Image, rotationDegrees: Int): Bitmap? {
        val width = image.width
        val height = image.height
        val planes = image.planes
        if (planes.size < 3) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride

        val argb = IntArray(width * height)
        var outIndex = 0
        for (row in 0 until height) {
            val yRowOffset = row * yRowStride
            val uvRowOffset = (row shr 1) * uvRowStride
            for (col in 0 until width) {
                val y = (yBuffer.get(yRowOffset + col * yPixelStride).toInt() and 0xFF)
                val uvColOffset = (col shr 1) * uvPixelStride
                val u = (uBuffer.get(uvRowOffset + uvColOffset).toInt() and 0xFF) - 128
                val v = (vBuffer.get(uvRowOffset + uvColOffset).toInt() and 0xFF) - 128

                val r = (y + ((1436 * v) shr 10)).coerceIn(0, 255)
                val g = (y - ((352 * u + 731 * v) shr 10)).coerceIn(0, 255)
                val b = (y + ((1815 * u) shr 10)).coerceIn(0, 255)
                argb[outIndex++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val rawBitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        if (rotationDegrees == 0) return rawBitmap

        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, width, height, matrix, true)
        if (rotated !== rawBitmap) {
            rawBitmap.recycle()
        }
        return rotated
    }

    private fun clampRect(rect: Rect, width: Int, height: Int): Rect {
        return Rect(
            rect.left.coerceIn(0, width),
            rect.top.coerceIn(0, height),
            rect.right.coerceIn(0, width),
            rect.bottom.coerceIn(0, height)
        )
    }

    override fun close() {
        isClosed = true
        try {
            detector.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MIN_FACE_PIXELS = 76
    }
}
