package com.attendcrew.app.work

import com.attendcrew.app.data.local.db.AttendanceOutboxEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxSyncProcessorTest {

    private class FakeOutboxStore(initial: List<AttendanceOutboxEntity> = emptyList()) : OutboxStore {
        val items = initial.toMutableList()

        override suspend fun pending(limit: Int): List<AttendanceOutboxEntity> =
            items.filter { it.status == "new" || it.status == "failed" }
                .sortedBy { it.createdAt }
                .take(limit)

        override suspend fun claimInFlight(id: Long, attemptCount: Int, attemptAt: Long): Boolean {
            val idx = items.indexOfFirst { it.id == id && (it.status == "new" || it.status == "failed") }
            if (idx == -1) return false
            items[idx] = items[idx].copy(
                status = "in_flight",
                attemptCount = attemptCount,
                lastError = null,
                lastAttemptAt = attemptAt
            )
            return true
        }

        override suspend fun markResult(
            id: Long,
            status: String,
            error: String?,
            httpStatus: Int?,
            attemptCount: Int,
            lastAttemptAt: Long?
        ) {
            val idx = items.indexOfFirst { it.id == id }
            if (idx != -1) {
                items[idx] = items[idx].copy(
                    status = status,
                    lastError = error,
                    httpStatus = httpStatus,
                    attemptCount = attemptCount,
                    lastAttemptAt = lastAttemptAt
                )
            }
        }

        override suspend fun recoverStaleInFlight(staleBeforeMillis: Long): Int {
            var recovered = 0
            for (i in items.indices) {
                val it = items[i]
                if (it.status == "in_flight" && (it.lastAttemptAt == null || it.lastAttemptAt < staleBeforeMillis)) {
                    items[i] = it.copy(
                        status = "failed",
                        lastError = it.lastError ?: "Recovered interrupted upload"
                    )
                    recovered++
                }
            }
            return recovered
        }
    }

    private fun sampleItem(
        id: Long,
        workerId: String = "EMP-001",
        localVerified: Boolean = true,
        status: String = "new",
        photoPath: String? = "/tmp/p$id.jpg",
        lastAttemptAt: Long? = null,
        createdAt: Long = id * 1000L
    ) = AttendanceOutboxEntity(
        id = id,
        deviceAttendanceId = "dev-$id",
        workerId = workerId,
        mode = "checkin",
        latitude = 24.7136,
        longitude = 46.6753,
        deviceTimeUtc = "2026-12-12T08:00:00Z",
        localVerified = localVerified,
        similarityScore = if (localVerified) 0.85f else 0.40f,
        threshold = 0.62f,
        photoPath = photoPath,
        status = status,
        lastAttemptAt = lastAttemptAt,
        createdAt = createdAt
    )

    @Test
    fun test01_successfulAttendanceUploadWithExplicitAck() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1)))
        val deleted = mutableListOf<String>()
        var syncedCalls = 0

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    photoStored = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            onSyncedBatch = { syncedCalls++ },
            onDeletePhoto = { deleted.add(it) },
            clock = { 10_000L }
        )

        val outcome = processor.processAll()
        assertEquals(SyncOutcome.SUCCESS, outcome)
        assertEquals("synced", store.items[0].status)
        assertEquals(200, store.items[0].httpStatus)
        assertEquals(listOf("/tmp/p1.jpg"), deleted)
        assertEquals(1, syncedCalls)
    }

    @Test
    fun test02_failedAttemptPersistedAndAcknowledged() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1, localVerified = false)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "recorded",
                    persisted = true,
                    photoStored = true,
                    outcome = "failed_attempt_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            onDeletePhoto = { deleted.add(it) }
        )

        val outcome = processor.processAll()
        assertEquals(SyncOutcome.SUCCESS, outcome)
        assertEquals("synced", store.items[0].status)
        assertEquals(200, store.items[0].httpStatus)
        assertFalse(store.items[0].localVerified)
        assertEquals(listOf("/tmp/p1.jpg"), deleted)
    }

    @Test
    fun test03_failedAttemptRejectedWith403DoesNotDeletePhoto() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1, localVerified = false)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { UploadOutcome.HttpResult(403, "Site incharge must select a site first") },
            onDeletePhoto = { deleted.add(it) }
        )

        val outcome = processor.processAll()
        assertEquals(SyncOutcome.SUCCESS, outcome)
        assertEquals("rejected", store.items[0].status)
        assertEquals(403, store.items[0].httpStatus)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun test04_200WithoutPersistedFlagRetriesWithoutDeletingPhoto() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { UploadOutcome.HttpResult(200, "OK", persisted = false) },
            onDeletePhoto = { deleted.add(it) }
        )

        assertEquals(SyncOutcome.RETRY, processor.processAll())
        assertEquals("failed", store.items[0].status)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun test05_rejectedEventFollowedByValidEventDoesNotBlock() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1), sampleItem(2)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                if (item.id == 1L) UploadOutcome.HttpResult(400, "Already checked in today")
                else UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            onDeletePhoto = { deleted.add(it) }
        )

        val outcome = processor.processAll()
        assertEquals(SyncOutcome.SUCCESS, outcome)
        assertEquals("rejected", store.items[0].status)
        assertEquals("synced", store.items[1].status)
        assertEquals(listOf("/tmp/p2.jpg"), deleted)
    }

    @Test
    fun test06_401AuthenticationExpiryPausesQueue() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1), sampleItem(2)))
        var uploads = 0

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader {
                uploads++
                UploadOutcome.HttpResult(401, "Unauthorized")
            }
        )

        val outcome = processor.processAll()
        assertEquals(SyncOutcome.AUTH_EXPIRED, outcome)
        assertEquals(1, uploads)
        assertEquals("failed", store.items[0].status)
        assertEquals("new", store.items[1].status)
    }

    @Test
    fun test07_408_429_5xx_retry() = runBlocking {
        for (code in listOf(408, 429, 502)) {
            val store = FakeOutboxStore(listOf(sampleItem(1)))
            val processor = OutboxSyncProcessor(
                store = store,
                uploader = OutboxUploader { UploadOutcome.HttpResult(code, "Err") }
            )
            assertEquals(SyncOutcome.RETRY, processor.processAll())
            assertEquals("failed", store.items[0].status)
            assertEquals(code, store.items[0].httpStatus)
        }
    }

    @Test
    fun test08_longRunningUploadExceedingTwoMinutesNotReclaimedPrematurely() = runBlocking {
        // Default lease is 5 minutes (300_000 ms); upload started 150s ago must stay in_flight
        val activeSlowItem = sampleItem(1, status = "in_flight", lastAttemptAt = 10_000L)
        val store = FakeOutboxStore(listOf(activeSlowItem))
        var uploads = 0

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader {
                uploads++
                UploadOutcome.HttpResult(200, "OK", persisted = true)
            },
            clock = { 160_000L } // 150s elapsed (> 2 min, < 5 min)
        )

        assertEquals(SyncOutcome.SUCCESS, processor.processAll())
        assertEquals(0, uploads)
        assertEquals("in_flight", store.items[0].status)
    }

    @Test
    fun test09_processTerminationRecoversStaleInFlightAfterFiveMinutes() = runBlocking {
        val staleItem = sampleItem(1, status = "in_flight", lastAttemptAt = 1_000L)
        val store = FakeOutboxStore(listOf(staleItem))

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            clock = { 310_000L } // > 300_000ms default lease
        )

        assertEquals(SyncOutcome.SUCCESS, processor.processAll())
        assertEquals("synced", store.items[0].status)
    }

    @Test
    fun test10_twoConcurrentWorkersSerializedAndDoNotDoubleUpload() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1)))
        var uploadCount = 0

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                delay(25)
                uploadCount++
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            }
        )

        val d1 = async { SyncCoordinator.mutex.withLock { processor.processAll() } }
        val d2 = async { SyncCoordinator.mutex.withLock { processor.processAll() } }
        assertEquals(SyncOutcome.SUCCESS, d1.await())
        assertEquals(SyncOutcome.SUCCESS, d2.await())
        assertEquals(1, uploadCount)
        assertEquals("synced", store.items[0].status)
    }

    @Test
    fun test11_batchProcessingBeyond20Records() = runBlocking {
        val many = (1L..25L).map { sampleItem(it) }
        val store = FakeOutboxStore(many)

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            batchSize = 20
        )

        assertEquals(SyncOutcome.SUCCESS, processor.processAll())
        assertTrue(store.items.all { it.status == "synced" })
    }

    @Test
    fun test12_emptyQueue() = runBlocking {
        val store = FakeOutboxStore(emptyList())
        var called = false
        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader {
                called = true
                UploadOutcome.HttpResult(200, "OK", persisted = true)
            }
        )
        assertEquals(SyncOutcome.SUCCESS, processor.processAll())
        assertFalse(called)
    }

    @Test
    fun test13_serverPersistedThenLostResponseThenRetry() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1)))
        val serverPersisted = mutableSetOf<String>()
        var dropFirstResponse = true

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                serverPersisted.add(item.deviceAttendanceId)
                if (dropFirstResponse) {
                    dropFirstResponse = false
                    UploadOutcome.NetworkFailure("SocketTimeoutException")
                } else {
                    UploadOutcome.HttpResult(
                        code = 200,
                        message = "OK",
                        persisted = true,
                        outcome = "attendance_recorded",
                        deviceAttendanceId = item.deviceAttendanceId
                    )
                }
            }
        )

        assertEquals(SyncOutcome.RETRY, processor.processAll())
        assertEquals("failed", store.items[0].status)
        assertEquals(SyncOutcome.SUCCESS, processor.processAll())
        assertEquals("synced", store.items[0].status)
        assertEquals(1, serverPersisted.size)
    }

    @Test
    fun test14_mismatchedAckDeviceAttendanceIdRetriesWithoutDeletingPhoto() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader {
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded",
                    deviceAttendanceId = "dev-different"
                )
            },
            onDeletePhoto = { deleted.add(it) }
        )

        assertEquals(SyncOutcome.RETRY, processor.processAll())
        assertEquals("failed", store.items[0].status)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun test15_invalidAckOutcomeForEventRetriesWithoutDeletingPhoto() = runBlocking {
        val store = FakeOutboxStore(listOf(sampleItem(1, localVerified = false)))
        val deleted = mutableListOf<String>()

        val processor = OutboxSyncProcessor(
            store = store,
            uploader = OutboxUploader { item ->
                UploadOutcome.HttpResult(
                    code = 200,
                    message = "OK",
                    persisted = true,
                    outcome = "attendance_recorded", // invalid for localVerified=false
                    deviceAttendanceId = item.deviceAttendanceId
                )
            },
            onDeletePhoto = { deleted.add(it) }
        )

        assertEquals(SyncOutcome.RETRY, processor.processAll())
        assertEquals("failed", store.items[0].status)
        assertTrue(deleted.isEmpty())
    }
}
