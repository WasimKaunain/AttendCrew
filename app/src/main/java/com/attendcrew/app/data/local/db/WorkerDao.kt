package com.attendcrew.app.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface WorkerDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(workers: List<WorkerEntity>)

    @Query("SELECT * FROM workers WHERE workerId = :workerId LIMIT 1")
    suspend fun getById(workerId: String): WorkerEntity?

    @Query("SELECT * FROM workers")
    suspend fun getAll(): List<WorkerEntity>

    @Query("SELECT MAX(updatedAt) FROM workers")
    suspend fun getMaxUpdatedAt(): String?

    @Query("DELETE FROM workers")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM workers")
    suspend fun count(): Int

    @Query(""" SELECT * FROM workers WHERE embedding IS NULL OR embedding = '' """)
    suspend fun getUnenrolledWorkers(): List<WorkerEntity>

    @Query("UPDATE workers SET status = :status WHERE workerId IN (:workerIds)")
    suspend fun updateStatusForIds(workerIds: List<String>, status: String)

    /**
     * Atomically upserts synced workers and reconciles active/inactive status against the
     * server's authoritative active worker ID list without deleting historical rows.
     */
    @Transaction
    suspend fun reconcileActiveWorkers(
        upserts: List<WorkerEntity>,
        activeWorkerIds: List<String>?
    ) {
        if (upserts.isNotEmpty()) {
            upsertAll(upserts)
        }
        if (activeWorkerIds == null) return

        val activeSet = activeWorkerIds.toHashSet()
        val upsertedIds = upserts.mapTo(HashSet()) { it.workerId }
        val existing = getAll()

        val toDeactivate = existing
            .filter { it.workerId !in activeSet && !it.status.equals("inactive", ignoreCase = true) }
            .map { it.workerId }
        toDeactivate.chunked(500).forEach { chunk ->
            updateStatusForIds(chunk, "inactive")
        }

        val toReactivate = existing
            .filter {
                it.workerId in activeSet &&
                    it.workerId !in upsertedIds &&
                    it.status.equals("inactive", ignoreCase = true)
            }
            .map { it.workerId }
        toReactivate.chunked(500).forEach { chunk ->
            updateStatusForIds(chunk, "active")
        }
    }
}
