package com.kschulz.aro.ui.home

import com.kschulz.aro.data.model.SleepSession
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class LatestDaySleepGroupTest {

    private val zone = ZoneId.of("Europe/Copenhagen")

    private fun ms(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun returnsAllPeriodsOfLatestDayInChronologicalOrder() {
        val prevDayNap = SleepSession(
            id = 1,
            profileId = 1,
            startEpoch = ms(2026, 11, 25, 14, 0),
            endEpoch = ms(2026, 11, 25, 15, 0),
            isNap = true,
        )
        val nightSleep = SleepSession(
            id = 2,
            profileId = 1,
            startEpoch = ms(2026, 11, 25, 23, 0),
            endEpoch = ms(2026, 11, 26, 6, 30),
            isNap = false,
        )
        val morningNap = SleepSession(
            id = 3,
            profileId = 1,
            startEpoch = ms(2026, 11, 26, 9, 15),
            endEpoch = ms(2026, 11, 26, 10, 45),
            isNap = true,
        )
        val afternoonNap = SleepSession(
            id = 4,
            profileId = 1,
            startEpoch = ms(2026, 11, 26, 14, 0),
            endEpoch = ms(2026, 11, 26, 15, 10),
            isNap = true,
        )

        val result = HomeViewModel.latestDaySleepGroup(
            sessions = listOf(afternoonNap, prevDayNap, nightSleep, morningNap),
            zone = zone,
        )

        assertEquals(listOf(2L, 3L, 4L), result.map { it.id })
    }
}
