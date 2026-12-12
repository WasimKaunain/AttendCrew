package com.attendcrew.app.data.local.db

import com.attendcrew.app.utils.ml.FaceMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerReconciliationTest {

    private class FakeWorkerDao(initial: List<WorkerEntity> = emptyList()) : WorkerDao {
        val rows = initial.associateBy { it.workerId }.toMutableMap()

        override suspend fun upsertAll(workers: List<WorkerEntity>) {
            workers.forEach { rows[it.workerId] = it }
        }

        override suspend fun getById(workerId: String): WorkerEntity? = rows[workerId]

        override suspend fun getAll(): List<WorkerEntity> = rows.values.toList()

        override suspend fun getMaxUpdatedAt(): String? = rows.values.mapNotNull { it.updatedAt }.maxOrNull()

        override suspend fun clearAll() {
            rows.clear()
        }

        override suspend fun count(): Int = rows.size

        override suspend fun getUnenrolledWorkers(): List<WorkerEntity> =
            rows.values.filter { it.embedding == null || it.embedding.isEmpty() }

        override suspend fun updateStatusForIds(workerIds: List<String>, status: String) {
            for (id in workerIds) {
                rows[id]?.let { rows[id] = it.copy(status = status) }
            }
        }
    }

    @Test
    fun deactivatedAndDeletedWorkersBecomeIneligibleWhilePreservingRowsAndEmbeddings() = runBlocking {
        val w1 = WorkerEntity("W1", "Active Worker", status = "active", embedding = floatArrayOf(1f, 0f))
        val w2 = WorkerEntity("W2", "Deactivated Worker", status = "active", embedding = floatArrayOf(0f, 1f))
        val w3 = WorkerEntity("W3", "Deleted Worker", status = "active", embedding = floatArrayOf(0.5f, 0.5f))
        val dao = FakeWorkerDao(listOf(w1, w2, w3))

        // Server now reports only W1 active (W2 deactivated, W3 deleted)
        dao.reconcileActiveWorkers(upserts = emptyList(), activeWorkerIds = listOf("W1"))

        assertEquals(3, dao.count()) // Historical rows preserved
        assertEquals("active", dao.getById("W1")?.status)
        assertEquals("inactive", dao.getById("W2")?.status)
        assertEquals("inactive", dao.getById("W3")?.status)

        val eligibleIds = FaceMatcher.activeEnrolledCandidates(dao.getAll()).map { it.first }
        assertEquals(listOf("W1"), eligibleIds)
    }

    @Test
    fun reactivatedWorkerBecomesEligibleAgainAcrossIncrementalSync() = runBlocking {
        val w1 = WorkerEntity("W1", "Worker 1", status = "active", embedding = floatArrayOf(1f, 0f))
        val w2 = WorkerEntity("W2", "Worker 2", status = "inactive", embedding = floatArrayOf(0f, 1f))
        val dao = FakeWorkerDao(listOf(w1, w2))

        // W2 reactivated on server
        dao.reconcileActiveWorkers(upserts = emptyList(), activeWorkerIds = listOf("W1", "W2"))

        assertEquals("active", dao.getById("W2")?.status)
        val eligibleIds = FaceMatcher.activeEnrolledCandidates(dao.getAll()).map { it.first }.toSet()
        assertTrue(eligibleIds.contains("W1"))
        assertTrue(eligibleIds.contains("W2"))
    }

    @Test
    fun emptyActiveListDeactivatesAllWithoutDeletingRows() = runBlocking {
        val w1 = WorkerEntity("W1", "Worker 1", status = "active", embedding = floatArrayOf(1f, 0f))
        val dao = FakeWorkerDao(listOf(w1))

        dao.reconcileActiveWorkers(upserts = emptyList(), activeWorkerIds = emptyList())

        assertEquals(1, dao.count())
        assertEquals("inactive", dao.getById("W1")?.status)
        assertFalse(FaceMatcher.activeEnrolledCandidates(dao.getAll()).any())
    }
}
