package com.rsos.lock.face

import com.rsos.lock.data.EnrolledUserEmbeddings
import com.rsos.lock.data.FaceUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class FaceMatcherTest {

    private val matcher = FaceMatcher(
        matchThreshold = 0.62f,
        minMargin = 0.08f,
        topKPerUser = 3
    )

    @Test
    fun `returns NoEnrolledUsers when database has no active profiles`() {
        val probe = basisVector(dim = 192, index = 0)
        assertEquals(FaceMatchDecision.NoEnrolledUsers, matcher.match(probe, emptyList()))
    }

    @Test
    fun `recognizes single registered user above threshold`() {
        val rohitBase = basisVector(192, 0)
        val rohitSamples = listOf(
            perturb(rohitBase, 1, 0.15f),
            perturb(rohitBase, 2, 0.18f),
            perturb(rohitBase, 3, 0.12f),
            perturb(rohitBase, 4, 0.20f),
            perturb(rohitBase, 5, 0.16f)
        )
        val enrolled = listOf(
            EnrolledUserEmbeddings(FaceUser(id = 1L, name = "Rohit"), rohitSamples)
        )

        val probe = perturb(rohitBase, 6, 0.15f)
        val decision = matcher.match(probe, enrolled)
        assertTrue(decision is FaceMatchDecision.Matched)
        val matched = decision as FaceMatchDecision.Matched
        assertEquals(1L, matched.userId)
        assertEquals("Rohit", matched.userName)
        assertTrue(matched.score >= 0.62f)
    }

    @Test
    fun `identifies Shubham rather than first user Rohit when Shubham faces camera`() {
        val rohitBase = deterministicRandomUnitVector(192, seed = 101)
        val shubhamBase = deterministicRandomUnitVector(192, seed = 202)

        val enrolled = listOf(
            EnrolledUserEmbeddings(
                FaceUser(id = 1L, name = "Rohit"),
                List(5) { idx -> mixVectors(rohitBase, deterministicRandomUnitVector(192, 1000 + idx), 0.15f) }
            ),
            EnrolledUserEmbeddings(
                FaceUser(id = 2L, name = "Shubham"),
                List(5) { idx -> mixVectors(shubhamBase, deterministicRandomUnitVector(192, 2000 + idx), 0.15f) }
            )
        )

        val rohitProbe = mixVectors(rohitBase, deterministicRandomUnitVector(192, 9001), 0.12f)
        val rohitResult = matcher.match(rohitProbe, enrolled) as FaceMatchDecision.Matched
        assertEquals("Rohit", rohitResult.userName)

        val shubhamProbe = mixVectors(shubhamBase, deterministicRandomUnitVector(192, 9002), 0.12f)
        val shubhamResult = matcher.match(shubhamProbe, enrolled) as FaceMatchDecision.Matched
        assertEquals(2L, shubhamResult.userId)
        assertEquals("Shubham", shubhamResult.userName)
    }

    @Test
    fun `returns Unknown for unrelated face below calibrated threshold`() {
        val rohitBase = deterministicRandomUnitVector(192, seed = 101)
        val strangerProbe = deterministicRandomUnitVector(192, seed = 777)

        val enrolled = listOf(
            EnrolledUserEmbeddings(FaceUser(id = 1L, name = "Rohit"), listOf(rohitBase))
        )

        val decision = matcher.match(strangerProbe, enrolled)
        assertTrue(decision is FaceMatchDecision.Unknown)
    }

    @Test
    fun `returns Uncertain when best and second-best users are within margin`() {
        val base = basisVector(192, 0)
        // Two synthetic vectors with cosine ~0.82 to probe (within 0.08 margin of each other)
        val user1Vec = mixAngle(base, basisVector(192, 1), rad = 0.55)
        val user2Vec = mixAngle(base, basisVector(192, 2), rad = 0.58)

        val enrolled = listOf(
            EnrolledUserEmbeddings(FaceUser(id = 1L, name = "UserA"), listOf(user1Vec)),
            EnrolledUserEmbeddings(FaceUser(id = 2L, name = "UserB"), listOf(user2Vec))
        )

        val decision = matcher.match(base, enrolled)
        assertTrue(decision is FaceMatchDecision.Uncertain)
    }

    @Test
    fun `computes non-match confidence above 90 percent only for clearly low similarity`() {
        assertEquals(0f, matcher.computeNonMatchConfidence(0.62f), 1e-4f)
        assertEquals(0f, matcher.computeNonMatchConfidence(0.80f), 1e-4f)
        assertEquals(1f, matcher.computeNonMatchConfidence(0.25f), 1e-4f)
        assertEquals(1f, matcher.computeNonMatchConfidence(0.05f), 1e-4f)

        val borderline = matcher.computeNonMatchConfidence(0.45f)
        assertTrue(borderline in 0.40f..0.55f)
        assertFalse(GreetingFormatter.shouldShowIntruderGreeting(borderline))

        val highNonMatch = matcher.computeNonMatchConfidence(0.26f)
        assertTrue(highNonMatch > 0.90f)
        assertTrue(GreetingFormatter.shouldShowIntruderGreeting(highNonMatch))
        assertFalse(GreetingFormatter.shouldShowIntruderGreeting(0.90f))
    }

    private fun basisVector(dim: Int, index: Int): FloatArray {
        return FloatArray(dim).apply { this[index] = 1.0f }
    }

    private fun perturb(base: FloatArray, orthIndex: Int, weight: Float): FloatArray {
        val v = base.copyOf()
        v[orthIndex] += weight
        return FaceEmbedder.l2Normalize(v)
    }

    private fun mixAngle(a: FloatArray, orth: FloatArray, rad: Double): FloatArray {
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return FloatArray(a.size) { i -> a[i] * c + orth[i] * s }
    }

    private fun mixVectors(a: FloatArray, b: FloatArray, bWeight: Float): FloatArray {
        val out = FloatArray(a.size) { i -> a[i] * (1f - bWeight) + b[i] * bWeight }
        return FaceEmbedder.l2Normalize(out)
    }

    private fun deterministicRandomUnitVector(dim: Int, seed: Int): FloatArray {
        val rng = Random(seed)
        val v = FloatArray(dim) { (rng.nextFloat() * 2f) - 1f }
        return FaceEmbedder.l2Normalize(v)
    }
}
