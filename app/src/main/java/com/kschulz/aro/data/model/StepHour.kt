package com.kschulz.aro.data.model

import androidx.room.Entity

/** One hour of step activity per ring. Composite PK (profileId, epochHour, ringMac) makes sync
 *  re-pulls idempotent while allowing multiple rings worn on the same hour to be combined. */
@Entity(tableName = "step_hours", primaryKeys = ["profileId", "epochHour", "ringMac"])
data class StepHour(
    val profileId: Long,
    val epochHour: Long,
    val steps: Int,
    val distanceMeters: Int,
    val calories: Int,
    val ringMac: String = "",
)
