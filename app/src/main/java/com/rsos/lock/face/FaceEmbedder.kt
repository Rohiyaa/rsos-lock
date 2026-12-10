package com.rsos.lock.face

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Generates L2-normalized 192-D face embeddings using the bundled offline MobileFaceNet TFLite model.
 *
 * Model details:
 * - Asset: assets/mobilefacenet.tflite (MobileFaceNet float32, Apache-2.0 / BSD-3-Clause)
 * - Input: [1, 112, 112, 3] FLOAT32 RGB normalized via (pixel - 128.0f) / 128.0f
 * - Output: [1, 192] FLOAT32 embedding vector
 */
class FaceEmbedder(context: Context) : Closeable {

    private val interpreter: Interpreter
    private val inputBuffer: ByteBuffer = ByteBuffer
        .allocateDirect(1 * INPUT_SIZE * INPUT_SIZE * CHANNELS * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val pixelScratch = IntArray(INPUT_SIZE * INPUT_SIZE)
    private val outputBuffer = Array(1) { FloatArray(EMBEDDING_DIM) }
    private val inferenceLock = Any()

    @Volatile
    private var isClosed = false

    init {
        val modelBuffer = loadModelFile(context.applicationContext, MODEL_ASSET_NAME)
        val options = Interpreter.Options().apply {
            setNumThreads(2)
        }
        interpreter = Interpreter(modelBuffer, options)
    }

    /**
     * Aligns, crops, normalizes, and embeds [sample] into an L2-normalized 192-D float vector.
     * Note: callers remain responsible for recycling [sample.uprightBitmap] or passing [recycleSource] = true.
     */
    fun embed(sample: DetectedFaceSample, recycleSource: Boolean = true): FloatArray? {
        if (isClosed) {
            if (recycleSource && !sample.uprightBitmap.isRecycled) {
                sample.uprightBitmap.recycle()
            }
            return null
        }

        val aligned = cropAndAlignFace(sample)
        if (recycleSource && !sample.uprightBitmap.isRecycled) {
            sample.uprightBitmap.recycle()
        }
        if (aligned == null) return null

        return try {
            synchronized(inferenceLock) {
                if (isClosed) return null
                fillInputBuffer(aligned)
                val out = outputBuffer[0]
                out.fill(0f)
                interpreter.run(inputBuffer, outputBuffer)
                l2Normalize(out.copyOf())
            }
        } finally {
            if (!aligned.isRecycled) {
                aligned.recycle()
            }
        }
    }

    private fun cropAndAlignFace(sample: DetectedFaceSample): Bitmap? {
        val src = sample.uprightBitmap
        if (src.isRecycled || src.width <= 0 || src.height <= 0) return null

        val box = sample.boundingBox
        val boxCenterX = box.exactCenterX()
        val boxCenterY = box.exactCenterY()

        // Expand slightly around ML Kit face box so forehead/chin margins match MobileFaceNet training crops
        val cropSide = (maxOf(box.width(), box.height()) * CROP_EXPANSION_FACTOR).coerceAtLeast(32f)

        var rotationDeg = 0f
        var pivotX = boxCenterX
        var pivotY = boxCenterY

        val leftEye = sample.leftEye
        val rightEye = sample.rightEye
        if (leftEye != null && rightEye != null) {
            // In image coordinates, subject's right eye is on the left (smaller x) in un-mirrored views,
            // or vice-versa; order by x so roll correction stays within [-45, +45] degrees.
            val (firstEye, secondEye) = if (leftEye.x <= rightEye.x) {
                leftEye to rightEye
            } else {
                rightEye to leftEye
            }
            val dx = secondEye.x - firstEye.x
            val dy = secondEye.y - firstEye.y
            if (dx > 1f) {
                val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                if (angleDeg in -45f..45f) {
                    rotationDeg = -angleDeg
                    pivotX = (firstEye.x + secondEye.x) * 0.5f
                    pivotY = (firstEye.y + secondEye.y) * 0.5f
                }
            }
        }

        val scale = INPUT_SIZE.toFloat() / cropSide
        val matrix = Matrix().apply {
            postTranslate(-pivotX, -pivotY)
            if (rotationDeg != 0f) {
                postRotate(rotationDeg)
            }
            postTranslate(pivotX - boxCenterX, pivotY - boxCenterY)
            postScale(scale, scale)
            postTranslate(INPUT_SIZE * 0.5f, INPUT_SIZE * 0.5f)
        }

        val output = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawBitmap(src, matrix, PAINT_FILTER)
        return output
    }

    private fun fillInputBuffer(bitmap: Bitmap) {
        inputBuffer.rewind()
        bitmap.getPixels(pixelScratch, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        for (pixel in pixelScratch) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            inputBuffer.putFloat((r - PIXEL_MEAN) / PIXEL_STD)
            inputBuffer.putFloat((g - PIXEL_MEAN) / PIXEL_STD)
            inputBuffer.putFloat((b - PIXEL_MEAN) / PIXEL_STD)
        }
        inputBuffer.rewind()
    }

    override fun close() {
        isClosed = true
        synchronized(inferenceLock) {
            try {
                interpreter.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val MODEL_ASSET_NAME = "mobilefacenet.tflite"
        const val INPUT_SIZE = 112
        const val CHANNELS = 3
        const val EMBEDDING_DIM = 192

        private const val PIXEL_MEAN = 128.0f
        private const val PIXEL_STD = 128.0f
        private const val CROP_EXPANSION_FACTOR = 1.15f

        private val PAINT_FILTER = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun l2Normalize(vector: FloatArray): FloatArray {
            var sumSq = 0.0
            for (v in vector) {
                sumSq += v * v
            }
            val norm = sqrt(sumSq).toFloat()
            if (norm <= 1e-12f) return vector
            for (i in vector.indices) {
                vector[i] /= norm
            }
            return vector
        }

        private fun loadModelFile(context: Context, assetPath: String): MappedByteBuffer {
            val fd = context.assets.openFd(assetPath)
            FileInputStream(fd.fileDescriptor).use { inputStream ->
                val channel = inputStream.channel
                return channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
            }
        }
    }
}
