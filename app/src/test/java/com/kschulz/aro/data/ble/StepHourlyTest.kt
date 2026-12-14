package com.kschulz.aro.data.ble

import com.kschulz.aro.data.model.StepHour
import com.kschulz.aro.data.repository.HealthRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class StepHourlyTest {

    @Test
    fun `parseDetailSportHourly aggregates 15-minute slots into local hourly buckets`() {
        val epochDay = 20_000L
        val dayStartMs = epochDay * 86_400_000L
        val dayStartHour = dayStartMs / 3_600_000L

        fun slotPacket(timeIndex: Int, cal: Int, steps: Int, dist: Int, cur: Int, total: Int): ByteArray =
            byteArrayOf(
                0x26, 0x0B, 0x1A,
                timeIndex.toByte(),
                cur.toByte(),
                total.toByte(),
                (cal and 0xFF).toByte(), ((cal ushr 8) and 0xFF).toByte(),
                (steps and 0xFF).toByte(), ((steps ushr 8) and 0xFF).toByte(),
                (dist and 0xFF).toByte(), ((dist ushr 8) and 0xFF).toByte(),
            )

        // Two slots in hour 8 (indices 32, 34 -> 32/4 = 8) and one slot in hour 14 (index 57 -> 57/4 = 14)
        val packets = listOf(
            slotPacket(timeIndex = 32, cal = 20_000, steps = 400, dist = 300, cur = 0, total = 3),
            slotPacket(timeIndex = 34, cal = 30_000, steps = 600, dist = 450, cur = 1, total = 3),
            slotPacket(timeIndex = 57, cal = 15_000, steps = 250, dist = 190, cur = 2, total = 3),
        )

        val parsed = RingPayloads.parseDetailSportHourly(packets, epochDay, dayStartMs)
        assertNotNull(parsed)
        assertEquals(1250, parsed!!.day.steps)
        assertEquals(2, parsed.hours.size)

        assertEquals(dayStartHour + 8, parsed.hours[0].epochHour)
        assertEquals(1000, parsed.hours[0].steps)
        assertEquals(750, parsed.hours[0].distanceMeters)
        assertEquals(50, parsed.hours[0].calories)

        assertEquals(dayStartHour + 14, parsed.hours[1].epochHour)
        assertEquals(250, parsed.hours[1].steps)
    }

    @Test
    fun `combineStepHoursByEpochHour sums multiple rings per hour`() {
        val rows = listOf(
            StepHour(profileId = 1, epochHour = 480_008L, steps = 500, distanceMeters = 350, calories = 20, ringMac = "AA:01"),
            StepHour(profileId = 1, epochHour = 480_008L, steps = 300, distanceMeters = 220, calories = 12, ringMac = "AA:02"),
            StepHour(profileId = 1, epochHour = 480_009L, steps = 450, distanceMeters = 320, calories = 18, ringMac = "AA:01"),
        )
        val combined = HealthRepository.combineStepHoursByEpochHour(rows)
        assertEquals(2, combined.size)
        assertEquals(800, combined[0].steps)
        assertEquals(570, combined[0].distanceMeters)
        assertEquals(32, combined[0].calories)
        assertEquals(450, combined[1].steps)
    }
}
