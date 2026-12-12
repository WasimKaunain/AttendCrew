package com.attendcrew.app.work

import com.attendcrew.app.data.local.db.AttendanceOutboxEntity

interface OutboxStore {
    suspend fun pending(limit: Int = 20): List<AttendanceOutboxEntity>
    suspend fun claimInFlight(id: Long, attemptCount: Int, attemptAt: Long): Boolean
    suspend fun markResult(
        id: Long,
        status: String,
        error: String?,
        httpStatus: Int?,
        attemptCount: Int,
        lastAttemptAt: Long?
    )
    suspend fun recoverStaleInFlight(staleBeforeMillis: Long): Int
}

sealed class UploadOutcome {
    data class HttpResult(
        val code: Int,
        val message: String,
        val persisted: Boolean = false,
        val photoStored: Boolean = false,
        val outcome: String? = null,
        val deviceAttendanceId: String? = null
    ) : UploadOutcome()

    data class NetworkFailure(val message: String) : UploadOutcome()
}

fun interface OutboxUploader {
    suspend fun upload(item: AttendanceOutboxEntity): UploadOutcome
}

enum class SyncOutcome {
    SUCCESS,
    RETRY,
    AUTH_EXPIRED
}

class OutboxSyncProcessor(
    private val store: OutboxStore,
    private val uploader: OutboxUploader,
    private val onSyncedBatch: suspend () -> Unit = {},
    private val onDeletePhoto: (String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val staleInFlightMs: Long = DEFAULT_STALE_IN_FLIGHT_MS,
    private val batchSize: Int = DEFAULT_BATCH_SIZE
) {
    companion object {
        // 5 minutes > OkHttp callTimeout (90s) with >3x safety margin so active uploads are never reclaimed prematurely.
        const val DEFAULT_STALE_IN_FLIGHT_MS = 5 * 60 * 1000L
        const val DEFAULT_BATCH_SIZE = 20
    }

    suspend fun processAll(): SyncOutcome {
        store.recoverStaleInFlight(clock() - staleInFlightMs)

        var anyAttendanceSynced = false
        var shouldRetry = false
        var authExpired = false
        val attemptedIds = HashSet<Long>()

        while (true) {
            val batch = store.pending(limit = batchSize)
                .filter { it.id !in attemptedIds }
            if (batch.isEmpty()) break

            for (item in batch) {
                attemptedIds.add(item.id)
                val attempt = item.attemptCount + 1
                val now = clock()

                if (!store.claimInFlight(item.id, attempt, now)) {
                    continue
                }

                when (val outcome = uploader.upload(item)) {
                    is UploadOutcome.HttpResult -> {
                        val code = outcome.code
                        when {
                            code in 200..299 -> {
                                val ackError = validateAcknowledgement(item, outcome)
                                if (ackError == null) {
                                    store.markResult(
                                        id = item.id,
                                        status = "synced",
                                        error = null,
                                        httpStatus = code,
                                        attemptCount = attempt,
                                        lastAttemptAt = now
                                    )
                                    item.photoPath?.let(onDeletePhoto)
                                    if (item.localVerified) {
                                        anyAttendanceSynced = true
                                    }
                                } else {
                                    store.markResult(
                                        id = item.id,
                                        status = "failed",
                                        error = ackError,
                                        httpStatus = code,
                                        attemptCount = attempt,
                                        lastAttemptAt = now
                                    )
                                    shouldRetry = true
                                }
                            }
                            code == 401 -> {
                                store.markResult(
                                    id = item.id,
                                    status = "failed",
                                    error = "401 ${outcome.message}",
                                    httpStatus = 401,
                                    attemptCount = attempt,
                                    lastAttemptAt = now
                                )
                                authExpired = true
                                break
                            }
                            code == 408 || code == 429 || code in 500..599 -> {
                                store.markResult(
                                    id = item.id,
                                    status = "failed",
                                    error = "$code ${outcome.message}",
                                    httpStatus = code,
                                    attemptCount = attempt,
                                    lastAttemptAt = now
                                )
                                shouldRetry = true
                            }
                            code in 400..499 -> {
                                // Never treat 403/4xx as synced; retain local photo & row for review.
                                store.markResult(
                                    id = item.id,
                                    status = "rejected",
                                    error = "$code ${outcome.message}",
                                    httpStatus = code,
                                    attemptCount = attempt,
                                    lastAttemptAt = now
                                )
                            }
                            else -> {
                                store.markResult(
                                    id = item.id,
                                    status = "failed",
                                    error = "$code ${outcome.message}",
                                    httpStatus = code,
                                    attemptCount = attempt,
                                    lastAttemptAt = now
                                )
                                shouldRetry = true
                            }
                        }
                    }
                    is UploadOutcome.NetworkFailure -> {
                        store.markResult(
                            id = item.id,
                            status = "failed",
                            error = outcome.message,
                            httpStatus = null,
                            attemptCount = attempt,
                            lastAttemptAt = now
                        )
                        shouldRetry = true
                    }
                }
            }

            if (authExpired) break
        }

        if (anyAttendanceSynced) {
            runCatching { onSyncedBatch() }
        }

        return when {
            authExpired -> SyncOutcome.AUTH_EXPIRED
            shouldRetry -> SyncOutcome.RETRY
            else -> SyncOutcome.SUCCESS
        }
    }

    private fun validateAcknowledgement(
        item: AttendanceOutboxEntity,
        result: UploadOutcome.HttpResult
    ): String? {
        if (!result.persisted) {
            return "Server returned ${result.code} without persistence acknowledgement"
        }
        if (result.deviceAttendanceId != item.deviceAttendanceId) {
            return "Acknowledgement device_attendance_id mismatch: expected=${item.deviceAttendanceId}, actual=${result.deviceAttendanceId}"
        }
        val expectedOutcome = if (item.localVerified) "attendance_recorded" else "failed_attempt_recorded"
        if (result.outcome != expectedOutcome) {
            return "Invalid acknowledgement outcome: expected=$expectedOutcome, actual=${result.outcome}"
        }
        return null
    }
}
