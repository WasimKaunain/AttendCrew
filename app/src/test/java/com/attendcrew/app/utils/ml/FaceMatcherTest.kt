package com.attendcrew.app.utils.ml

import com.attendcrew.app.data.local.db.WorkerEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceMatcherTest {

    private fun vec(vararg values: Float): FloatArray = values

    @Test
    fun correctWorkerSelectedAndHighestMatchPasses() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "E210234" to vec(0.92f, 0.3919f, 0f),
            "E750468" to vec(0.75f, 0.6614f, 0f),
            "E913369" to vec(0.67f, 0.7424f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "E210234",
            candidates = candidates
        )

        assertTrue(eval.wouldPass)
        assertEquals("MATCH", eval.reason)
        assertEquals("E210234", eval.bestWorkerId)
        assertEquals("E750468", eval.secondBestWorkerId)
        assertTrue((eval.margin ?: 0f) >= FaceMatcher.DEFAULT_MIN_MARGIN)
        assertEquals(3, eval.candidateCount)
    }

    @Test
    fun personASelectsPersonBButPersonAIsBestMatchIsRejected() {
        // Reproduces real-world case: Wasim (E210234) selects Tarique (E913369)
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "E913369" to vec(0.6685f, 0.7437f, 0f),
            "E210234" to vec(0.8654f, 0.5011f, 0f),
            "E750468" to vec(0.7493f, 0.6622f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "E913369",
            candidates = candidates
        )

        assertFalse(eval.wouldPass)
        assertEquals("OTHER_WORKER_BEST", eval.reason)
        assertEquals("E210234", eval.bestWorkerId)
        assertEquals("Face does not match the selected worker.", FaceMatcher.rejectionMessageFor(eval.reason))
    }

    @Test
    fun selectedWorkerIsBestButBelowAbsoluteThresholdIsRejected() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "W1" to vec(0.72f, 0.6940f, 0f),
            "W2" to vec(0.50f, 0.8660f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = candidates,
            threshold = 0.78f,
            minMargin = 0.06f
        )

        assertFalse(eval.wouldPass)
        assertEquals("BELOW_THRESHOLD", eval.reason)
        assertEquals("W1", eval.bestWorkerId)
    }

    @Test
    fun selectedWorkerIsBestButMarginInsufficientIsRejected() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "W1" to vec(0.84f, 0.5426f, 0f),
            "W2" to vec(0.81f, 0.5864f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = candidates,
            threshold = 0.78f,
            minMargin = 0.06f
        )

        assertFalse(eval.wouldPass)
        assertEquals("INSUFFICIENT_MARGIN", eval.reason)
        assertEquals("W1", eval.bestWorkerId)
        assertTrue((eval.margin ?: 1f) < 0.06f)
    }

    @Test
    fun equalOrNearlyEqualScoresAreRejected() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "W1" to vec(0.85f, 0.5268f, 0f),
            "W2" to vec(0.85f, 0.5268f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = candidates,
            threshold = 0.78f,
            minMargin = 0.06f
        )

        assertFalse(eval.wouldPass)
        assertEquals("INSUFFICIENT_MARGIN", eval.reason)
        assertEquals(0f, eval.margin ?: -1f, 1e-4f)
    }

    @Test
    fun missingSelectedWorkerEmbeddingIsRejected() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "W2" to vec(0.90f, 0.4359f, 0f),
            "W3" to vec(0.60f, 0.80f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = candidates
        )

        assertFalse(eval.wouldPass)
        assertEquals("TARGET_NOT_ENROLLED", eval.reason)
        assertNull(eval.targetScore)
    }

    @Test
    fun invalidCandidateEmbeddingsAreIgnoredSafely() {
        val probe = vec(1f, 0f, 0f)
        val candidates = listOf(
            "W_ZERO" to vec(0f, 0f, 0f),
            "W_NAN" to vec(Float.NaN, 0f, 0f),
            "W_INF" to vec(Float.POSITIVE_INFINITY, 0f, 0f),
            "W_WRONG_DIM" to vec(1f, 0f),
            "W1" to vec(0.90f, 0.4359f, 0f),
            "W2" to vec(0.70f, 0.7141f, 0f)
        )

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = candidates
        )

        assertTrue(eval.wouldPass)
        assertEquals(2, eval.candidateCount)
        assertEquals("W1", eval.bestWorkerId)
    }

    @Test
    fun invalidProbeEmbeddingIsRejected() {
        val eval = FaceMatcher.evaluateTargetMatch(
            probe = vec(0f, 0f, 0f),
            targetId = "W1",
            candidates = listOf("W1" to vec(1f, 0f, 0f))
        )

        assertFalse(eval.wouldPass)
        assertEquals("INVALID_PROBE", eval.reason)
    }

    @Test
    fun emptyCandidateListIsRejected() {
        val eval = FaceMatcher.evaluateTargetMatch(
            probe = vec(1f, 0f, 0f),
            targetId = "W1",
            candidates = emptyList()
        )

        assertFalse(eval.wouldPass)
        assertEquals("NO_VALID_CANDIDATES", eval.reason)
        assertNull(eval.bestWorkerId)
        assertNull(eval.targetScore)
        assertEquals(0, eval.candidateCount)
    }

    @Test
    fun singleCandidateUsesStricterSingleCandidateThreshold() {
        val probe = vec(1f, 0f, 0f)
        // 0.79 passes 0.78 1:N threshold, but fails stricter 0.82 single-candidate policy
        val belowSingle = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = listOf("W1" to vec(0.79f, 0.6131f, 0f))
        )
        assertFalse(belowSingle.wouldPass)
        assertEquals("SINGLE_CANDIDATE_BELOW_THRESHOLD", belowSingle.reason)
        assertNull(belowSingle.secondBestScore)
        assertNull(belowSingle.margin)

        // 0.85 passes stricter 0.82 single-candidate policy
        val aboveSingle = FaceMatcher.evaluateTargetMatch(
            probe = probe,
            targetId = "W1",
            candidates = listOf("W1" to vec(0.85f, 0.5268f, 0f))
        )
        assertTrue(aboveSingle.wouldPass)
        assertEquals("MATCH_SINGLE_CANDIDATE", aboveSingle.reason)
    }

    @Test
    fun activeEnrolledCandidatesFiltersInactiveAndMissingEmbeddings() {
        val workers = listOf(
            WorkerEntity("W1", "Active Enrolled", status = "active", embedding = vec(1f, 0f)),
            WorkerEntity("W2", "Null Status Enrolled", status = null, embedding = vec(0f, 1f)),
            WorkerEntity("W3", "Inactive Enrolled", status = "inactive", embedding = vec(1f, 0f)),
            WorkerEntity("W4", "Active No Embedding", status = "active", embedding = null),
            WorkerEntity("W5", "Active Empty Embedding", status = "active", embedding = floatArrayOf())
        )

        val candidates = FaceMatcher.activeEnrolledCandidates(workers)
        assertEquals(listOf("W1", "W2"), candidates.map { it.first })
    }

    @Test
    fun diagnosticReportHandlesNoFaceDetectedAndResolvedMatchNames() {
        val noFace = FaceMatcher.buildDiagnosticReport(
            selectedWorkerId = "E913369",
            selectedWorkerName = "Tarique Naukhez",
            faceDetected = false,
            evaluation = null,
            workerNamesById = emptyMap()
        )
        assertFalse(noFace.faceDetected)
        assertFalse(noFace.authorized)
        assertEquals("NO_FACE_DETECTED", noFace.reason)

        val eval = FaceMatcher.evaluateTargetMatch(
            probe = vec(1f, 0f, 0f),
            targetId = "E913369",
            candidates = listOf(
                "E913369" to vec(0.6685f, 0.7437f, 0f),
                "E210234" to vec(0.8654f, 0.5011f, 0f),
                "E750468" to vec(0.7493f, 0.6622f, 0f)
            )
        )
        val report = FaceMatcher.buildDiagnosticReport(
            selectedWorkerId = "E913369",
            selectedWorkerName = "Tarique Naukhez",
            faceDetected = true,
            evaluation = eval,
            workerNamesById = mapOf(
                "E913369" to "Tarique Naukhez",
                "E210234" to "Test worker",
                "E750468" to "Muhammad Shahzad"
            )
        )
        assertTrue(report.faceDetected)
        assertFalse(report.authorized)
        assertEquals("OTHER_WORKER_BEST", report.reason)
        assertEquals("Test worker", report.bestWorkerName)
        assertEquals("Muhammad Shahzad", report.secondBestWorkerName)
        assertEquals(3, report.candidateCount)
    }

    @Test
    fun faceCountPolicyAcceptsOnlySingleFaceAndRejectsZeroOrMultiple() {
        assertEquals(FaceCountPolicyResult.NO_FACE, FaceDetectorHelper.evaluateFaceCount(0))
        assertEquals(FaceCountPolicyResult.SINGLE_FACE, FaceDetectorHelper.evaluateFaceCount(1))
        assertEquals(FaceCountPolicyResult.MULTIPLE_FACES, FaceDetectorHelper.evaluateFaceCount(2))
        assertEquals(FaceCountPolicyResult.MULTIPLE_FACES, FaceDetectorHelper.evaluateFaceCount(5))
    }
}
