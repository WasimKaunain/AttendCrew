package com.attendcrew.app.utils.ml

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.tasks.await

sealed class FaceDetectionResult {
    data class SingleFace(val croppedBitmap: Bitmap) : FaceDetectionResult()
    data object NoFace : FaceDetectionResult()
    data class MultipleFaces(val count: Int) : FaceDetectionResult()
}

enum class FaceCountPolicyResult {
    NO_FACE,
    SINGLE_FACE,
    MULTIPLE_FACES
}

class FaceDetectorHelper {

    companion object {
        fun evaluateFaceCount(faceCount: Int): FaceCountPolicyResult = when {
            faceCount <= 0 -> FaceCountPolicyResult.NO_FACE
            faceCount == 1 -> FaceCountPolicyResult.SINGLE_FACE
            else -> FaceCountPolicyResult.MULTIPLE_FACES
        }
    }

    private val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setMinFaceSize(0.2f)
            .build()
    )

    suspend fun detectSingleFace(bitmap: Bitmap): FaceDetectionResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        val faces = detector.process(image).await()

        return when (evaluateFaceCount(faces.size)) {
            FaceCountPolicyResult.NO_FACE -> FaceDetectionResult.NoFace
            FaceCountPolicyResult.MULTIPLE_FACES -> FaceDetectionResult.MultipleFaces(faces.size)
            FaceCountPolicyResult.SINGLE_FACE -> {
                val face = faces[0]
                val bounds = face.boundingBox
                val left = bounds.left.coerceAtLeast(0)
                val top = bounds.top.coerceAtLeast(0)
                val width = bounds.width().coerceAtMost(bitmap.width - left)
                val height = bounds.height().coerceAtMost(bitmap.height - top)
                if (width <= 0 || height <= 0) {
                    FaceDetectionResult.NoFace
                } else {
                    FaceDetectionResult.SingleFace(
                        Bitmap.createBitmap(bitmap, left, top, width, height)
                    )
                }
            }
        }
    }

    suspend fun detectFace(bitmap: Bitmap): Bitmap? =
        when (val result = detectSingleFace(bitmap)) {
            is FaceDetectionResult.SingleFace -> result.croppedBitmap
            FaceDetectionResult.NoFace,
            is FaceDetectionResult.MultipleFaces -> null
        }
}
