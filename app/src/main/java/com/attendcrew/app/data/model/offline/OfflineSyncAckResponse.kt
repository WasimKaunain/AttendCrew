package com.attendcrew.app.data.model.offline

import com.google.gson.annotations.SerializedName

data class OfflineSyncAckResponse(
    val persisted: Boolean = false,
    val outcome: String? = null,
    @SerializedName("event_id")
    val eventId: String? = null,
    @SerializedName("device_attendance_id")
    val deviceAttendanceId: String? = null,
    @SerializedName("photo_stored")
    val photoStored: Boolean = false,
    @SerializedName("local_verified")
    val localVerified: Boolean? = null,
    val detail: String? = null,
    val id: String? = null
)
