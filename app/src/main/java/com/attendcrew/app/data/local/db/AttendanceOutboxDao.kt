package com.attendcrew.app.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AttendanceOutboxDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: AttendanceOutboxEntity): Long

    @Update
    suspend fun update(item: AttendanceOutboxEntity)

    @Query("SELECT * FROM attendance_outbox WHERE status IN ('new','failed') ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getPending(limit: Int = 20): List<AttendanceOutboxEntity>

    @Query(
        """
        UPDATE attendance_outbox
        SET status = 'in_flight',
            attemptCount = :attemptCount,
            lastError = NULL,
            lastAttemptAt = :attemptAt
        WHERE id = :id AND status IN ('new', 'failed')
        """
    )
    suspend fun claimInFlight(id: Long, attemptCount: Int, attemptAt: Long): Int

    @Query(
        """
        UPDATE attendance_outbox
        SET status = :status,
            lastError = :lastError,
            httpStatus = :httpStatus,
            attemptCount = :attemptCount,
            lastAttemptAt = :lastAttemptAt
        WHERE id = :id
        """
    )
    suspend fun updateSyncResult(
        id: Long,
        status: String,
        lastError: String?,
        httpStatus: Int?,
        attemptCount: Int,
        lastAttemptAt: Long?
    )

    @Query(
        """
        UPDATE attendance_outbox
        SET status = 'failed',
            lastError = COALESCE(lastError, 'Recovered interrupted upload')
        WHERE status = 'in_flight'
          AND (lastAttemptAt IS NULL OR lastAttemptAt < :staleBeforeMillis)
        """
    )
    suspend fun recoverStaleInFlight(staleBeforeMillis: Long): Int

    @Query("DELETE FROM attendance_outbox WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM attendance_outbox")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM attendance_outbox WHERE status IN ('new','failed','in_flight')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM attendance_outbox WHERE status = 'rejected'")
    fun observeRejectedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM attendance_outbox WHERE status = 'in_flight'")
    fun observeInFlightCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM attendance_outbox WHERE status = 'failed'")
    fun observeRetryableFailedCount(): Flow<Int>
}
