package com.attendcrew.app.utils.ml

import com.attendcrew.app.data.local.db.WorkerEntity
import kotlin.math.sqrt

object FaceMatcher {

    /**
     * Calibrated from empirical MobileFaceNet distribution on AttendCrew:
     * - Observed live genuine match: 0.8654 (margin 0.1161 over runner-up 0.7493)
     * - Observed live impostor matches: 0.6685, 0.7104, 0.7493
     * - Stored DB different-person pairs peak at 0.7943 (most <= 0.741)
     */
    const val DEFAULT_MATCH_THRESHOLD = 0.78f
    const val DEFAULT_MIN_MARGIN = 0.06f
    const val DEFAULT_SINGLE_CANDIDATE_THRESHOLD = 0.82f

    data class MatchResult(
        val bestWorkerId: String?,
        val bestSimilarity: Float,
        val threshold: Float,
        val passed: Boolean
    )

    /**
     * Cosine similarity for L2-normalized embeddings.
     * If embeddings are normalized (they are in [FaceEmbeddingManager]), cosine is dot product.
     */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in 0 until n) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na <= 0f || nb <= 0f) return 0f
        return dot / (sqrt(na) * sqrt(nb))
    }

    data class TargetMatchEvaluation(
        val targetId: String,
        val bestWorkerId: String?,
        val secondBestWorkerId: String?,
        val targetScore: Float?,
        val bestScore: Float?,
        val secondBestScore: Float?,
        val margin: Float?,
        val candidateCount: Int,
        val threshold: Float,
        val minMargin: Float,
        val singleCandidateThreshold: Float,
        val wouldPass: Boolean,
        val reason: String
    )

    fun rejectionMessageFor(reason: String): String = when (reason) {
        "TARGET_NOT_ENROLLED", "NO_VALID_CANDIDATES" -> "Face not enrolled for this worker."
        "OTHER_WORKER_BEST" -> "Face does not match the selected worker."
        "INSUFFICIENT_MARGIN" -> "Face match is ambiguous. Please align your face and try again."
        "BELOW_THRESHOLD", "SINGLE_CANDIDATE_BELOW_THRESHOLD" ->
            "Face verification failed. Please try again in better lighting."
        else -> "Face verification failed."
    }

    data class DiagnosticReport(
        val selectedWorkerId: String,
        val selectedWorkerName: String,
        val faceDetected: Boolean,
        val selectedSimilarity: Float?,
        val bestWorkerId: String?,
        val bestWorkerName: String?,
        val bestSimilarity: Float?,
        val secondBestWorkerId: String?,
        val secondBestWorkerName: String?,
        val secondBestSimilarity: Float?,
        val margin: Float?,
        val candidateCount: Int,
        val authorized: Boolean,
        val reason: String,
        val rejectionMessage: String?
    )

    fun activeEnrolledCandidates(workers: List<WorkerEntity>): List<Pair<String, FloatArray>> =
        workers
            .filter { w ->
                (w.status == null || w.status.equals("active", ignoreCase = true)) &&
                    w.embedding != null &&
                    w.embedding.isNotEmpty()
            }
            .map { w -> w.workerId to w.embedding!! }

    fun buildDiagnosticReport(
        selectedWorkerId: String,
        selectedWorkerName: String,
        faceDetected: Boolean,
        evaluation: TargetMatchEvaluation?,
        workerNamesById: Map<String, String>
    ): DiagnosticReport {
        if (!faceDetected || evaluation == null) {
            return DiagnosticReport(
                selectedWorkerId = selectedWorkerId,
                selectedWorkerName = selectedWorkerName,
                faceDetected = false,
                selectedSimilarity = null,
                bestWorkerId = null,
                bestWorkerName = null,
                bestSimilarity = null,
                secondBestWorkerId = null,
                secondBestWorkerName = null,
                secondBestSimilarity = null,
                margin = null,
                candidateCount = 0,
                authorized = false,
                reason = "NO_FACE_DETECTED",
                rejectionMessage = "No face detected. Please align your face and try again."
            )
        }
        return DiagnosticReport(
            selectedWorkerId = selectedWorkerId,
            selectedWorkerName = selectedWorkerName,
            faceDetected = true,
            selectedSimilarity = evaluation.targetScore,
            bestWorkerId = evaluation.bestWorkerId,
            bestWorkerName = evaluation.bestWorkerId?.let { workerNamesById[it] ?: it },
            bestSimilarity = evaluation.bestScore,
            secondBestWorkerId = evaluation.secondBestWorkerId,
            secondBestWorkerName = evaluation.secondBestWorkerId?.let { workerNamesById[it] ?: it },
            secondBestSimilarity = evaluation.secondBestScore,
            margin = evaluation.margin,
            candidateCount = evaluation.candidateCount,
            authorized = evaluation.wouldPass,
            reason = evaluation.reason,
            rejectionMessage = if (evaluation.wouldPass) null else rejectionMessageFor(evaluation.reason)
        )
    }

    private fun isValidEmbedding(embedding: FloatArray, expectedSize: Int): Boolean {
        if (embedding.isEmpty() || embedding.size != expectedSize) return false
        var normSq = 0f
        for (v in embedding) {
            if (!v.isFinite()) return false
            normSq += v * v
        }
        return normSq > 1e-12f
    }

    /**
     * Evaluates a captured probe embedding against all active enrolled candidates (1:N),
     * computing top-1, top-2, target score, and margin for diagnostic/calibrated matching.
     */
    fun evaluateTargetMatch(
        probe: FloatArray,
        targetId: String,
        candidates: List<Pair<String, FloatArray>>,
        threshold: Float = DEFAULT_MATCH_THRESHOLD,
        minMargin: Float = DEFAULT_MIN_MARGIN,
        singleCandidateThreshold: Float = DEFAULT_SINGLE_CANDIDATE_THRESHOLD
    ): TargetMatchEvaluation {
        if (!isValidEmbedding(probe, probe.size)) {
            return TargetMatchEvaluation(
                targetId = targetId,
                bestWorkerId = null,
                secondBestWorkerId = null,
                targetScore = null,
                bestScore = null,
                secondBestScore = null,
                margin = null,
                candidateCount = 0,
                threshold = threshold,
                minMargin = minMargin,
                singleCandidateThreshold = singleCandidateThreshold,
                wouldPass = false,
                reason = "INVALID_PROBE"
            )
        }

        var bestId: String? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var secondId: String? = null
        var secondScore = Float.NEGATIVE_INFINITY
        var targetScore: Float? = null
        var validCount = 0

        for ((id, emb) in candidates) {
            if (!isValidEmbedding(emb, probe.size)) continue
            validCount++
            val sim = cosineSimilarity(probe, emb)
            if (id == targetId) {
                targetScore = sim
            }
            if (sim > bestScore) {
                secondScore = bestScore
                secondId = bestId
                bestScore = sim
                bestId = id
            } else if (sim > secondScore) {
                secondScore = sim
                secondId = id
            }
        }

        if (validCount == 0 || bestId == null) {
            return TargetMatchEvaluation(
                targetId = targetId,
                bestWorkerId = null,
                secondBestWorkerId = null,
                targetScore = null,
                bestScore = null,
                secondBestScore = null,
                margin = null,
                candidateCount = 0,
                threshold = threshold,
                minMargin = minMargin,
                singleCandidateThreshold = singleCandidateThreshold,
                wouldPass = false,
                reason = "NO_VALID_CANDIDATES"
            )
        }

        val resolvedSecondScore = if (secondId != null) secondScore else null
        val margin = if (resolvedSecondScore != null) bestScore - resolvedSecondScore else null

        val (wouldPass, reason) = when {
            targetScore == null -> false to "TARGET_NOT_ENROLLED"
            bestId != targetId -> false to "OTHER_WORKER_BEST"
            validCount == 1 -> {
                if (bestScore >= singleCandidateThreshold) true to "MATCH_SINGLE_CANDIDATE"
                else false to "SINGLE_CANDIDATE_BELOW_THRESHOLD"
            }
            bestScore < threshold -> false to "BELOW_THRESHOLD"
            margin != null && margin < minMargin -> false to "INSUFFICIENT_MARGIN"
            else -> true to "MATCH"
        }

        return TargetMatchEvaluation(
            targetId = targetId,
            bestWorkerId = bestId,
            secondBestWorkerId = secondId,
            targetScore = targetScore,
            bestScore = bestScore,
            secondBestScore = resolvedSecondScore,
            margin = margin,
            candidateCount = validCount,
            threshold = threshold,
            minMargin = minMargin,
            singleCandidateThreshold = singleCandidateThreshold,
            wouldPass = wouldPass,
            reason = reason
        )
    }

    fun bestMatch(
        probe: FloatArray,
        candidates: List<Pair<String, FloatArray>>,
        threshold: Float
    ): MatchResult {
        var bestId: String? = null
        var best = -1f
        for ((id, emb) in candidates) {
            val sim = cosineSimilarity(probe, emb)
            if (sim > best) {
                best = sim
                bestId = id
            }
        }
        return MatchResult(
            bestWorkerId = bestId,
            bestSimilarity = best,
            threshold = threshold,
            passed = best >= threshold
        )
    }
}
