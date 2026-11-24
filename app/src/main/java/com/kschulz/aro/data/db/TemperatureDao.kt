package com.kschulz.aro.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.kschulz.aro.data.model.TemperatureSample
import kotlinx.coroutines.flow.Flow

@Dao
interface TemperatureDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(samples: List<TemperatureSample>)

    @Query(
        "SELECT * FROM temperature_samples WHERE profileId = :profileId AND epochMs BETWEEN :from AND :to " +
            "AND (:ringMac IS NULL OR ringMac = :ringMac) ORDER BY epochMs ASC",
    )
    fun observeBetween(profileId: Long, from: Long, to: Long, ringMac: String? = null): Flow<List<TemperatureSample>>

    @Query(
        "SELECT * FROM temperature_samples WHERE profileId = :profileId " +
            "AND (:ringMac IS NULL OR ringMac = :ringMac) ORDER BY epochMs DESC LIMIT 1",
    )
    fun observeLatest(profileId: Long, ringMac: String? = null): Flow<TemperatureSample?>
}
