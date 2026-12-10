package com.rsos.lock.data

import com.rsos.lock.face.FaceEmbedder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sqrt

class EmbeddingSerializationTest {

    @Test
    fun `float array round-trips losslessly through byte serialization`() {
        val original = FloatArray(192) { i -> (i - 96) * 0.0125f }
        val bytes = EmbeddingSerialization.floatsToBytes(original)
        assertEquals(192 * 4, bytes.size)

        val restored = EmbeddingSerialization.bytesToFloats(bytes)
        assertArrayEquals(original, restored, 0f)
    }

    @Test
    fun `l2Normalize produces unit norm vector and handles zero safely`() {
        val vec = floatArrayOf(3f, 4f, 0f)
        val normalized = FaceEmbedder.l2Normalize(vec)
        val norm = sqrt(normalized.sumOf { (it * it).toDouble() }).toFloat()
        assertEquals(1.0f, norm, 1e-5f)
        assertEquals(0.6f, normalized[0], 1e-5f)
        assertEquals(0.8f, normalized[1], 1e-5f)

        val zeros = floatArrayOf(0f, 0f, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), FaceEmbedder.l2Normalize(zeros), 0f)
    }
}
