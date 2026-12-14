package com.kschulz.aro.data.repository

import com.kschulz.aro.data.ble.RingBleTransport
import com.kschulz.aro.data.db.BodyBatteryDao
import com.kschulz.aro.data.db.BloodPressureDao
import com.kschulz.aro.data.db.HeartRateDao
import com.kschulz.aro.data.db.SleepDao
import com.kschulz.aro.data.db.Spo2Dao
import com.kschulz.aro.data.db.StepDayDao
import com.kschulz.aro.data.db.StepHourDao
import com.kschulz.aro.data.model.BodyBatteryPoint
import com.kschulz.aro.data.model.BloodPressure
import com.kschulz.aro.data.model.BpSource
import com.kschulz.aro.data.model.HeartRateSample
import com.kschulz.aro.data.model.SleepSegment
import com.kschulz.aro.data.model.SleepSession
import com.kschulz.aro.data.model.Spo2Sample
import com.kschulz.aro.data.model.StepDay
import com.kschulz.aro.data.model.StepHour
import com.kschulz.aro.data.model.StressSample
import com.kschulz.aro.data.model.TemperatureSample
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** All health metrics. Reads are scoped to the active profile automatically (so profile
 *  switching is instant); upserts take an explicit [profileId] because the sync engine
 *  writes to whichever profile is active at sync time. Composite-PK upserts make a
 *  re-pull a no-op. */
@Singleton
class HealthRepository @Inject constructor(
    private val steps: StepDayDao,
    private val stepHours: StepHourDao,
    private val sleep: SleepDao,
    private val heartRate: HeartRateDao,
    private val bloodPressure: BloodPressureDao,
    private val bodyBattery: BodyBatteryDao,
    private val spo2: Spo2Dao,
    private val temperature: com.kschulz.aro.data.db.TemperatureDao,
    private val stress: com.kschulz.aro.data.db.StressDao,
    private val settings: SettingsRepository,
    private val transport: RingBleTransport,
) : HealthStore {
    private fun activeRingMac(): String = transport.activeMac.value.orEmpty()

    // ----- Steps -----
    fun observeStepsBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<StepDay>> =
        scoped(emptyList()) { pid ->
            steps.observeBetween(pid, from, to, ringMac).map { rows ->
                if (ringMac == null) combineStepDaysByDate(rows) else rows
            }
        }

    fun observeStepHoursBetween(fromHour: Long, toHour: Long, ringMac: String? = null): Flow<List<StepHour>> =
        scoped(emptyList()) { pid ->
            stepHours.observeBetween(pid, fromHour, toHour, ringMac).map { rows ->
                if (ringMac == null) combineStepHoursByEpochHour(rows) else rows
            }
        }

    fun observeTodaySteps(todayEpochDay: Long, ringMac: String? = null): Flow<StepDay?> =
        scoped(null) { pid ->
            steps.observeForDate(pid, todayEpochDay, ringMac).map { rows ->
                if (ringMac == null) combineStepDaysByDate(rows).firstOrNull() else rows.firstOrNull()
            }
        }

    override suspend fun upsertSteps(profileId: Long, days: List<StepDay>) {
        if (days.isEmpty()) return
        val mac = activeRingMac()
        val tagged = days.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) }
        steps.upsertAll(tagged)

        // For rings/live updates that report only cumulative daily totals for today (e.g. Luck Ring,
        // JRing, Samsung, or live 0x48 refreshes before 0x43 flushes), attribute positive step
        // growth to the current local hour if not already accounted for in step_hours.
        val nowMs = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val todayLocal = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val todayEpochDay = todayLocal.toEpochDay()
        val todayStartHour = todayLocal.atStartOfDay(zone).toInstant().toEpochMilli() / 3_600_000L
        val nowHour = nowMs / 3_600_000L

        for (day in tagged) {
            if (day.date != todayEpochDay || day.steps <= 0) continue
            val existingHours = stepHours.getForRingBetween(
                profileId = profileId,
                fromHour = todayStartHour,
                toHour = todayStartHour + 23,
                ringMac = day.ringMac,
            )
            val recordedSteps = existingHours.sumOf { it.steps }
            if (day.steps > recordedSteps) {
                val deltaSteps = day.steps - recordedSteps
                val deltaDist = (day.distanceMeters - existingHours.sumOf { it.distanceMeters }).coerceAtLeast(0)
                val deltaCal = (day.calories - existingHours.sumOf { it.calories }).coerceAtLeast(0)
                val current = existingHours.firstOrNull { it.epochHour == nowHour }
                stepHours.upsertAll(
                    listOf(
                        StepHour(
                            profileId = profileId,
                            epochHour = nowHour,
                            steps = (current?.steps ?: 0) + deltaSteps,
                            distanceMeters = (current?.distanceMeters ?: 0) + deltaDist,
                            calories = (current?.calories ?: 0) + deltaCal,
                            ringMac = day.ringMac,
                        ),
                    ),
                )
            }
        }
    }

    override suspend fun upsertStepHours(profileId: Long, hours: List<StepHour>) {
        if (hours.isNotEmpty()) {
            val mac = activeRingMac()
            stepHours.upsertAll(
                hours.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) },
            )
        }
    }

    // ----- Sleep -----
    fun observeSleepSessions(from: Long, to: Long, ringMac: String? = null): Flow<List<SleepSession>> =
        scoped(emptyList()) { pid -> sleep.observeSessions(pid, from, to, ringMac) }

    fun observeSleepSegmentsBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<SleepSegment>> =
        scoped(emptyList()) { pid -> sleep.observeSegmentsForWindow(pid, from, to, ringMac) }

    fun observeLatestMainSleep(ringMac: String? = null): Flow<SleepSession?> =
        scoped(null) { pid -> sleep.observeLatestMain(pid, ringMac) }

    fun observeSleepSessionsSince(sinceMs: Long, ringMac: String? = null): Flow<List<SleepSession>> =
        scoped(emptyList()) { pid -> sleep.observeSince(pid, sinceMs, ringMac) }

    fun observeSegments(sessionId: Long): Flow<List<SleepSegment>> =
        sleep.segments(sessionId)

    suspend fun sleepSessionsFor(profileId: Long, from: Long, to: Long): List<SleepSession> =
        sleep.sessionsBetween(profileId, from, to)

    suspend fun heartRateFor(profileId: Long, from: Long, to: Long): List<HeartRateSample> =
        heartRate.observeBetween(profileId, from, to).firstOrNull() ?: emptyList()

    suspend fun stepsFor(profileId: Long, from: Long, to: Long): List<StepDay> =
        combineStepDaysByDate(steps.observeBetween(profileId, from, to).firstOrNull() ?: emptyList())

    override suspend fun upsertSleep(profileId: Long, session: SleepSession, segments: List<SleepSegment>) {
        val mac = activeRingMac()
        sleep.deleteOverlappingSessions(
            profileId = profileId,
            isNap = session.isNap,
            startEpoch = session.startEpoch,
            endEpoch = session.endEpoch,
        )
        val id = sleep.upsertSession(
            session.copy(profileId = profileId, ringMac = session.ringMac.ifBlank { mac }),
        )
        if (segments.isNotEmpty()) {
            sleep.deleteSegments(id)
            sleep.insertSegments(segments.map { it.copy(sessionId = id, id = 0) })
        }
    }

    // ----- Heart rate -----
    fun observeHeartRateBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<HeartRateSample>> =
        scoped(emptyList()) { pid -> heartRate.observeBetween(pid, from, to, ringMac) }

    fun observeLatestHeartRate(ringMac: String? = null): Flow<HeartRateSample?> =
        scoped(null) { pid -> heartRate.observeLatest(pid, ringMac) }

    fun observeAverageHeartRate(from: Long, to: Long): Flow<Int> =
        scoped(0) { pid -> heartRate.observeAverageBetween(pid, from, to) }

    override suspend fun upsertHeartRate(profileId: Long, samples: List<HeartRateSample>) {
        if (samples.isNotEmpty()) {
            val mac = activeRingMac()
            heartRate.upsertAll(samples.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) })
        }
    }

    // ----- Blood pressure -----
    fun observeBloodPressureBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<BloodPressure>> =
        scoped(emptyList()) { pid -> bloodPressure.observeBetween(pid, from, to, ringMac) }

    fun observeLatestBloodPressure(ringMac: String? = null): Flow<BloodPressure?> =
        scoped(null) { pid -> bloodPressure.observeLatest(pid, ringMac) }

    fun observeLatestManualBloodPressure(): Flow<BloodPressure?> =
        scoped(null) { pid -> bloodPressure.observeLatestBySource(pid, BpSource.MANUAL) }

    override suspend fun upsertBloodPressure(profileId: Long, readings: List<BloodPressure>) {
        if (readings.isNotEmpty()) {
            val mac = activeRingMac()
            bloodPressure.upsertAll(
                readings.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) },
            )
        }
    }

    // ----- Body battery (derived wellness metric) -----
    fun observeBodyBatteryBetween(fromHour: Long, toHour: Long): Flow<List<BodyBatteryPoint>> =
        scoped(emptyList()) { pid -> bodyBattery.observeBetween(pid, fromHour, toHour) }

    suspend fun upsertBodyBattery(profileId: Long, points: List<BodyBatteryPoint>) {
        if (points.isNotEmpty()) bodyBattery.upsertAll(points)
    }

    suspend fun deleteBodyBatteryAfter(profileId: Long, afterHour: Long) {
        bodyBattery.deleteAfter(profileId, afterHour)
    }

    suspend fun bloodPressureFor(profileId: Long, from: Long, to: Long): List<BloodPressure> =
        bloodPressure.observeBetween(profileId, from, to).firstOrNull() ?: emptyList()

    suspend fun spo2For(profileId: Long, from: Long, to: Long): List<Spo2Sample> =
        spo2.observeBetween(profileId, from, to).firstOrNull() ?: emptyList()

    suspend fun sleepSegmentsFor(sessionId: Long): List<SleepSegment> =
        sleep.segments(sessionId).firstOrNull() ?: emptyList()

    // ----- Blood oxygen (SpO2) -----
    fun observeSpo2Between(from: Long, to: Long, ringMac: String? = null): Flow<List<Spo2Sample>> =
        scoped(emptyList()) { pid -> spo2.observeBetween(pid, from, to, ringMac) }

    fun observeLatestSpo2(ringMac: String? = null): Flow<Spo2Sample?> =
        scoped(null) { pid -> spo2.observeLatest(pid, ringMac) }

    override suspend fun upsertSpo2(profileId: Long, samples: List<Spo2Sample>) {
        if (samples.isNotEmpty()) {
            val mac = activeRingMac()
            spo2.upsertAll(samples.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) })
        }
    }

    // ----- Temperature -----
    fun observeTemperatureBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<TemperatureSample>> =
        scoped(emptyList()) { pid -> temperature.observeBetween(pid, from, to, ringMac) }

    fun observeLatestTemperature(ringMac: String? = null): Flow<TemperatureSample?> =
        scoped(null) { pid -> temperature.observeLatest(pid, ringMac) }

    override suspend fun upsertTemperature(
        profileId: Long,
        samples: List<TemperatureSample>,
    ) {
        if (samples.isNotEmpty()) {
            val mac = activeRingMac()
            temperature.upsertAll(
                samples.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) },
            )
        }
    }

    // ----- Stress -----
    fun observeStressBetween(from: Long, to: Long, ringMac: String? = null): Flow<List<StressSample>> =
        scoped(emptyList()) { pid -> stress.observeBetween(pid, from, to, ringMac) }

    fun observeLatestStress(ringMac: String? = null): Flow<StressSample?> =
        scoped(null) { pid -> stress.observeLatest(pid, ringMac) }

    override suspend fun upsertStress(
        profileId: Long,
        samples: List<StressSample>,
    ) {
        if (samples.isNotEmpty()) {
            val mac = activeRingMac()
            stress.upsertAll(
                samples.map { it.copy(profileId = profileId, ringMac = it.ringMac.ifBlank { mac }) },
            )
        }
    }

    /** Runs [read] against the active profile, emitting [empty] when there is none. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> scoped(empty: T, read: (Long) -> Flow<T>): Flow<T> =
        settings.observeActiveProfileId()
            .flatMapLatest { pid ->
                if (pid == SettingsRepository.NO_PROFILE) flowOf(empty) else read(pid)
            }
            .catch { emitAll(flowOf(empty)) }

    companion object {
        /**
         * Combines per-ring [StepDay] rows into a single daily total per date.
         * When a date has one or more ring-tagged rows (non-blank [StepDay.ringMac]),
         * legacy untagged rows (blank `ringMac`) for that same date are excluded to
         * avoid double-counting migrated history after a fresh sync.
         */
        fun combineStepDaysByDate(rows: List<StepDay>): List<StepDay> {
            if (rows.isEmpty()) return emptyList()
            return rows
                .groupBy { it.date }
                .toSortedMap()
                .values
                .map { dayRows ->
                    val tagged = dayRows.filter { it.ringMac.isNotBlank() }
                    val active = if (tagged.isNotEmpty()) tagged else dayRows
                    val first = active.first()
                    StepDay(
                        profileId = first.profileId,
                        date = first.date,
                        steps = active.sumOf { it.steps },
                        distanceMeters = active.sumOf { it.distanceMeters },
                        calories = active.sumOf { it.calories },
                        durationMin = active.sumOf { it.durationMin },
                        ringMac = "",
                    )
                }
        }

        /** Combines per-ring [StepHour] rows into a single hourly total per epoch hour. */
        fun combineStepHoursByEpochHour(rows: List<StepHour>): List<StepHour> {
            if (rows.isEmpty()) return emptyList()
            return rows
                .groupBy { it.epochHour }
                .toSortedMap()
                .values
                .map { hourRows ->
                    val tagged = hourRows.filter { it.ringMac.isNotBlank() }
                    val active = if (tagged.isNotEmpty()) tagged else hourRows
                    val first = active.first()
                    StepHour(
                        profileId = first.profileId,
                        epochHour = first.epochHour,
                        steps = active.sumOf { it.steps },
                        distanceMeters = active.sumOf { it.distanceMeters },
                        calories = active.sumOf { it.calories },
                        ringMac = "",
                    )
                }
        }

        /**
         * Computes an on-the-fly hourly [BodyBatteryPoint] curve for a single ring from its
         * filtered sleep sessions, heart rate samples, and daily steps.
         */
        fun computeRingBodyBattery(
            fromHour: Long,
            toHour: Long,
            sessions: List<SleepSession>,
            hrSamples: List<HeartRateSample>,
            stepDays: List<StepDay>,
        ): List<BodyBatteryPoint> {
            if (toHour < fromHour) return emptyList()
            val hasAnySignal = sessions.isNotEmpty() || hrSamples.isNotEmpty() || stepDays.any { it.steps > 0 }
            if (!hasAnySignal) return emptyList()

            val hrByHour = hrSamples
                .filter { it.bpm > 0 }
                .groupBy { it.epochMs / 3_600_000L }
                .mapValues { (_, list) -> list.map { it.bpm }.average().toInt() }
            val stepsByDay = stepDays.associate { it.date to it.steps }

            val inputs = ArrayList<com.kschulz.aro.domain.BodyBatteryAlgorithm.HourlyInput>((toHour - fromHour + 1).toInt())
            var hour = fromHour
            while (hour <= toHour) {
                val hourStartMs = hour * 3_600_000L
                val hourEndMs = hourStartMs + 3_600_000L
                var sleepMin = 0
                for (s in sessions) {
                    val overlapStart = kotlin.math.max(hourStartMs, s.startEpoch)
                    val overlapEnd = kotlin.math.min(hourEndMs, s.endEpoch)
                    if (overlapEnd > overlapStart) {
                        sleepMin += ((overlapEnd - overlapStart) / 60_000L).toInt()
                    }
                }
                sleepMin = sleepMin.coerceIn(0, 60)
                val daySteps = stepsByDay[hour / 24L] ?: 0
                val hourOfDay = ((hour % 24L) + 24L) % 24L
                val hourlySteps = if (daySteps > 0 && sleepMin < 30 && hourOfDay in 7..22) {
                    daySteps / 16
                } else {
                    0
                }
                inputs.add(
                    com.kschulz.aro.domain.BodyBatteryAlgorithm.HourlyInput(
                        epochHour = hour,
                        sleepMinutes = sleepMin,
                        meanHr = hrByHour[hour],
                        steps = hourlySteps,
                    ),
                )
                hour += 1
            }
            return com.kschulz.aro.domain.BodyBatteryAlgorithm.computeHourly(inputs)
        }
    }
}
