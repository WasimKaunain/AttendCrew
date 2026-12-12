package com.attendcrew.app.data.local.db

import android.content.Context
import com.attendcrew.app.work.OutboxStore

class AttendanceOutboxRepository(context: Context) : OutboxStore {
    private val db = AppDatabase.getInstance(context)
    private val dao = db.attendanceOutboxDao()

    suspend fun enqueue(item: AttendanceOutboxEntity): Long = dao.insert(item)

    override suspend fun pending(limit: Int): List<AttendanceOutboxEntity> = dao.getPending(limit)

    override suspend fun claimInFlight(id: Long, attemptCount: Int, attemptAt: Long): Boolean =
        dao.claimInFlight(id, attemptCount, attemptAt) > 0

    override suspend fun markResult(
        id: Long,
        status: String,
        error: String?,
        httpStatus: Int?,
        attemptCount: Int,
        lastAttemptAt: Long?
    ) = dao.updateSyncResult(id, status, error, httpStatus, attemptCount, lastAttemptAt)

    override suspend fun recoverStaleInFlight(staleBeforeMillis: Long): Int =
        dao.recoverStaleInFlight(staleBeforeMillis)

    suspend fun delete(id: Long) = dao.deleteById(id)
    suspend fun clearAll() = dao.clearAll()

    fun observePendingCount() = dao.observePendingCount()
    fun observeRejectedCount() = dao.observeRejectedCount()
    fun observeInFlightCount() = dao.observeInFlightCount()
    fun observeRetryableFailedCount() = dao.observeRetryableFailedCount()
}
