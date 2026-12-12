package com.attendcrew.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.attendcrew.app.data.api.ApiService
import com.attendcrew.app.data.api.RetrofitInstance
import com.attendcrew.app.data.local.db.AttendanceOutboxEntity
import com.attendcrew.app.data.local.db.AttendanceOutboxRepository
import com.attendcrew.app.data.local.db.AttendanceSyncer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

object SyncCoordinator {
    val mutex = Mutex()
}

class AttendanceSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        SyncCoordinator.mutex.withLock {
            val repo = AttendanceOutboxRepository(applicationContext)
            val api = RetrofitInstance.getApi(applicationContext)

            val processor = OutboxSyncProcessor(
                store = repo,
                uploader = OutboxUploader { item -> uploadItem(api, item) },
                onSyncedBatch = { AttendanceSyncer.syncAttendance(applicationContext) },
                onDeletePhoto = { path -> runCatching { File(path).delete() } }
            )

            when (processor.processAll()) {
                SyncOutcome.SUCCESS -> Result.success()
                SyncOutcome.RETRY -> Result.retry()
                SyncOutcome.AUTH_EXPIRED -> {
                    Log.w("OUTBOX_SYNC", "Sync paused due to 401 authentication expiry")
                    Result.failure()
                }
            }
        }
    }

    private suspend fun uploadItem(api: ApiService, item: AttendanceOutboxEntity): UploadOutcome {
        return try {
            val workerIdBody = item.workerId.toRequestBody("text/plain".toMediaTypeOrNull())
            val latBody = item.latitude.toString().toRequestBody("text/plain".toMediaTypeOrNull())
            val lonBody = item.longitude.toString().toRequestBody("text/plain".toMediaTypeOrNull())
            val timeBody = item.deviceTimeUtc.toRequestBody("text/plain".toMediaTypeOrNull())
            val verifiedBody = item.localVerified.toString().toRequestBody("text/plain".toMediaTypeOrNull())

            val similarityBody = item.similarityScore?.toString()?.toRequestBody("text/plain".toMediaTypeOrNull())
            val thresholdBody = item.threshold?.toString()?.toRequestBody("text/plain".toMediaTypeOrNull())
            val deviceIdBody = item.deviceAttendanceId.toRequestBody("text/plain".toMediaTypeOrNull())

            val photoPart = item.photoPath?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    val req = file.asRequestBody("image/jpeg".toMediaTypeOrNull())
                    MultipartBody.Part.createFormData("photo", file.name, req)
                } else null
            }

            val resp = if (item.mode == "checkin") {
                api.offlineCheckIn(
                    workerId = workerIdBody,
                    latitude = latBody,
                    longitude = lonBody,
                    deviceTimeUtc = timeBody,
                    localVerified = verifiedBody,
                    similarityScore = similarityBody,
                    threshold = thresholdBody,
                    deviceAttendanceId = deviceIdBody,
                    photo = photoPart
                )
            } else {
                api.offlineCheckOut(
                    workerId = workerIdBody,
                    latitude = latBody,
                    longitude = lonBody,
                    deviceTimeUtc = timeBody,
                    localVerified = verifiedBody,
                    similarityScore = similarityBody,
                    threshold = thresholdBody,
                    deviceAttendanceId = deviceIdBody,
                    photo = photoPart
                )
            }

            val body = resp.body()
            val detail = if (resp.isSuccessful) {
                body?.detail ?: resp.message()
            } else {
                resp.errorBody()?.string()?.take(200) ?: resp.message()
            }
            Log.d(
                "OUTBOX_SYNC",
                "Uploaded id=${item.id} mode=${item.mode} code=${resp.code()} persisted=${body?.persisted == true}"
            )
            UploadOutcome.HttpResult(
                code = resp.code(),
                message = detail,
                persisted = resp.isSuccessful && (body?.persisted == true),
                photoStored = body?.photoStored == true,
                outcome = body?.outcome,
                deviceAttendanceId = body?.deviceAttendanceId
            )
        } catch (e: Exception) {
            Log.w("OUTBOX_SYNC", "Network/upload failure id=${item.id}: ${e.javaClass.simpleName}")
            UploadOutcome.NetworkFailure(e.message ?: e.javaClass.simpleName)
        }
    }
}
