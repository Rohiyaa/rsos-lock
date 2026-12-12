package com.rsos.lock.face

import com.rsos.lock.data.EnrolledUserEmbeddings
import kotlin.math.sqrt

sealed class FaceMatchDecision {
    data object NoEnrolledUsers : FaceMatchDecision()
    data class Matched(
        val userId: Long,
        val userName: String,
        val score: Float,
        val secondBestScore: Float?
    ) : FaceMatchDecision()

    data class Uncertain(
        val bestScore: Float,
        val secondBestScore: Float?
    ) : FaceMatchDecision()

    data class Unknown(
        val bestScore: Float,
        val nonMatchConfidence: Float = FaceMatcher.computeNonMatchConfidence(bestScore)
    ) : FaceMatchDecision()
}

/**
 * Compares a probe embedding against all registered active users using cosine similarity.
 *
 * Calibration rationale for 192-D L2-normalized MobileFaceNet embeddings:
 * - Same-subject samples across moderate angle/lighting variation typically yield cosine similarity
 *   around 0.65 - 0.88; unrelated faces typically fall below 0.45.
 * - Combining max similarity (60%) and top-k sample mean (40%) prevents a single noisy enrolled
 *   sample from skewing identification when multiple users are registered.
 * - [matchThreshold] (0.62) and [minMargin] (0.08 between #1 and #2 user) reduce false positives.
 */
class FaceMatcher(
    private val matchThreshold: Float = DEFAULT_MATCH_THRESHOLD,
    private val minMargin: Float = DEFAULT_MIN_MARGIN,
    private val topKPerUser: Int = DEFAULT_TOP_K
) {

    fun match(
        probeEmbedding: FloatArray,
        enrolledUsers: List<EnrolledUserEmbeddings>
    ): FaceMatchDecision {
        if (enrolledUsers.isEmpty()) return FaceMatchDecision.NoEnrolledUsers

        val normalizedProbe = normalizeCopy(probeEmbedding)
            ?: return FaceMatchDecision.Unknown(bestScore = 0f, nonMatchConfidence = 0f)

        val userScores = ArrayList<UserScore>(enrolledUsers.size)
        for (entry in enrolledUsers) {
            if (entry.embeddings.isEmpty()) continue
            val sims = entry.embeddings.mapNotNull { candidate ->
                if (candidate.size != normalizedProbe.size) {
                    null
                } else {
                    val normCandidate = normalizeCopy(candidate) ?: return@mapNotNull null
                    cosineSimilarityNormalized(normalizedProbe, normCandidate)
                }
            }
            if (sims.isEmpty()) continue

            val sortedDesc = sims.sortedDescending()
            val maxSim = sortedDesc.first()
            val topK = sortedDesc.take(topKPerUser.coerceAtLeast(1))
            val topKMean = topK.sum() / topK.size.toFloat()
            val combinedScore = 0.6f * maxSim + 0.4f * topKMean

            userScores.add(
                UserScore(
                    userId = entry.user.id,
                    userName = entry.user.name,
                    score = combinedScore
                )
            )
        }

        if (userScores.isEmpty()) return FaceMatchDecision.NoEnrolledUsers

        userScores.sortByDescending { it.score }
        val best = userScores[0]
        val second = userScores.getOrNull(1)

        if (best.score < matchThreshold) {
            return FaceMatchDecision.Unknown(
                bestScore = best.score,
                nonMatchConfidence = computeNonMatchConfidence(best.score)
            )
        }

        if (second != null && (best.score - second.score) < minMargin) {
            return FaceMatchDecision.Uncertain(
                bestScore = best.score,
                secondBestScore = second.score
            )
        }

        return FaceMatchDecision.Matched(
            userId = best.userId,
            userName = best.userName,
            score = best.score,
            secondBestScore = second?.score
        )
    }

    fun computeNonMatchConfidence(bestScore: Float): Float {
        return computeNonMatchConfidence(bestScore, matchThreshold)
    }

    private data class UserScore(
        val userId: Long,
        val userName: String,
        val score: Float
    )

    companion object {
        const val DEFAULT_MATCH_THRESHOLD = 0.62f
        const val DEFAULT_MIN_MARGIN = 0.08f
        const val DEFAULT_TOP_K = 3
        const val INTRUDER_SIMILARITY_FLOOR = 0.25f
        const val INTRUDER_CONFIDENCE_THRESHOLD = 0.90f

        fun computeNonMatchConfidence(
            bestScore: Float,
            matchThreshold: Float = DEFAULT_MATCH_THRESHOLD
        ): Float {
            if (bestScore >= matchThreshold) return 0f
            val span = (matchThreshold - INTRUDER_SIMILARITY_FLOOR).coerceAtLeast(1e-4f)
            return ((matchThreshold - bestScore) / span).coerceIn(0f, 1f)
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return 0f
            val na = normalizeCopy(a) ?: return 0f
            val nb = normalizeCopy(b) ?: return 0f
            return cosineSimilarityNormalized(na, nb)
        }

        private fun cosineSimilarityNormalized(a: FloatArray, b: FloatArray): Float {
            var dot = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
            }
            return dot.coerceIn(-1f, 1f)
        }

        private fun normalizeCopy(vec: FloatArray): FloatArray? {
            if (vec.isEmpty()) return null
            var sumSq = 0.0
            for (v in vec) {
                if (v.isNaN() || v.isInfinite()) return null
                sumSq += v * v
            }
            val norm = sqrt(sumSq).toFloat()
            if (norm <= 1e-12f) return null
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }
    }
}
