package com.kschulz.aro.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kschulz.aro.data.model.StepHour
import kotlinx.coroutines.flow.Flow

@Dao
interface StepHourDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(hours: List<StepHour>)

    @Query(
        "SELECT * FROM step_hours WHERE profileId = :profileId " +
            "AND epochHour BETWEEN :fromHour AND :toHour " +
            "AND (:ringMac IS NULL OR ringMac = :ringMac) ORDER BY epochHour ASC",
    )
    fun observeBetween(profileId: Long, fromHour: Long, toHour: Long, ringMac: String? = null): Flow<List<StepHour>>

    @Query(
        "SELECT * FROM step_hours WHERE profileId = :profileId " +
            "AND epochHour BETWEEN :fromHour AND :toHour AND ringMac = :ringMac " +
            "ORDER BY epochHour ASC",
    )
    suspend fun getForRingBetween(profileId: Long, fromHour: Long, toHour: Long, ringMac: String): List<StepHour>

    @Query("DELETE FROM step_hours WHERE profileId = :profileId AND epochHour < :beforeHour")
    suspend fun deleteBefore(profileId: Long, beforeHour: Long)
}
