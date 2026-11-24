package com.kschulz.aro.data.ble

import com.kschulz.aro.data.model.BloodPressure
import com.kschulz.aro.data.model.BpSource
import com.kschulz.aro.data.model.HeartRateSample
import com.kschulz.aro.data.model.Profile
import com.kschulz.aro.data.model.SleepSegment
import com.kschulz.aro.data.model.SleepSession
import com.kschulz.aro.data.model.Spo2Sample
import com.kschulz.aro.data.model.StepDay
import com.kschulz.aro.data.model.StressSample
import com.kschulz.aro.data.model.TemperatureSample
import java.util.TimeZone
import kotlin.math.abs

/**
 * BLE protocol codec and payload parser for the Luck Ring / L17 smart ring family
 * (`com.kewo.coolring` / `ce.com.cenewbluesdk.proxy.CEDevK6Proxy`, `CEProtocolB` framing).
 *
 * GATT transport:
 * - Primary Service UUID: [GattUuids.LUCK_RING_SERVICE] (`0000f618-0000-1000-8000-00805f9b34fb`)
 * - Write Characteristic: characteristic inside `0xF618` with `PROPERTY_WRITE` / `PROPERTY_WRITE_NO_RESPONSE`
 * - Notify Characteristic: characteristic inside `0xF618` with `PROPERTY_NOTIFY` (CCCD `0x2902`)
 *
 * 20-byte `CEProtocolB` framing:
 * - Header frame (`pageIndex == 0`):
 *   `[0x00, 0x01(devType), totalContPages, n, cmd, dataType, crcLo, crcHi, lenLo, lenHi, data[0..9]]`
 * - Continuation frames (`pageIndex == 1..totalContPages` when `dataLength > 10`):
 *   `[pageIndex, data[10 + (pageIndex - 1) * 19 .. +18]]`
 * - App-to-Ring ACK frame (`cmd = 4`, `CMD_TYPE_ACK`):
 *   `[0x00, 0x01, 0x00, rxN, 0x04, rxDataType, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00...]`
 */
object LuckRingProtocol {
    const val FRAME_LEN = 20
    const val HEADER_LEN = 10
    const val HEADER_DATA_LEN = 10
    const val CONT_DATA_LEN = 19
    const val DEV_TYPE_K6 = 0x01
    const val REQUIRED_MTU = 247

    // CEBC command types (header byte[4] & 0x0F)
    const val CMD_TYPE_SEND = 1
    const val CMD_TYPE_SEND_NO_ACK = 2
    const val CMD_TYPE_REQUEST = 3
    const val CMD_TYPE_ACK = 4

    const val ACK_TYPE_SUCCESS = 1

    // CEBC$K6 DATA_TYPE_* opcodes (header byte[5] & 0xFF)
    const val DATA_TYPE_DEVINFO = 2                     // 0x02
    const val DATA_TYPE_BATTERY_INFO = 3                // 0x03
    const val DATA_TYPE_REAL_SPORT = 4                  // 0x04
    const val DATA_TYPE_HISTORY_SPORT = 5               // 0x05
    const val DATA_TYPE_SLEEP = 6                       // 0x06
    const val DATA_TYPE_REAL_HEART = 7                  // 0x07
    const val DATA_TYPE_HISTORY_HEART = 8               // 0x08
    const val DATA_TYPE_DEV_SYNC = 9                    // 0x09
    const val DATA_TYPE_MIX_SPORT = 10                  // 0x0A
    const val DATA_TYPE_REAL_BP = 18                    // 0x12
    const val DATA_TYPE_REAL_O2 = 20                    // 0x14
    const val DATA_TYPE_HR_CONTROL = 21                 // 0x15
    const val DATA_TYPE_FUNCTION_CONTROL = 22           // 0x16
    const val DATA_TYPE_HARDWARE_INFO = 23              // 0x17
    const val DATA_TYPE_REAL_HR = 24                    // 0x18
    const val DATA_TYPE_HISTORY_O2 = 40                 // 0x28
    const val DATA_TYPE_HISTORY_BP = 41                 // 0x29
    const val DATA_TYPE_HISTORY_HRV = 42                // 0x2A
    const val DATA_TYPE_SLEEP_MONITOR = 43              // 0x2B
    const val DATA_TYPE_REAL_HRV = 45                   // 0x2D
    const val DATA_TYPE_REAL_TEMP = 46                  // 0x2E
    const val DATA_TYPE_HISTORY_TEMP = 47               // 0x2F
    const val DATA_TYPE_SPORT_NEW_DATA_REAL = 50        // 0x32
    const val DATA_TYPE_SPORT_NEW_DATA_RECORD = 51      // 0x33
    const val DATA_TYPE_BODY_RECOVERY_DATA = 52         // 0x34
    const val DATA_TYPE_BODY_RECOVERY_DATA_RECORD = 53  // 0x35
    const val DATA_TYPE_SETTING = 72                    // 0x48
    const val DATA_TYPE_USERINFO = 102                  // 0x66
    const val DATA_TYPE_LANGUAGE_SETTING = 103          // 0x67
    const val DATA_TYPE_TIME = 104                      // 0x68
    const val DATA_TYPE_SET_DATA_SWITCH = 109           // 0x6D
    const val DATA_TYPE_APP_SYNC = 110                  // 0x6E
    const val DATA_TYPE_SET_TARGET = 111                // 0x6F
    const val DATA_TYPE_PAIR_FINISH = 120               // 0x78
    const val DATA_TYPE_UNIT_SETTING = 121              // 0x79
    const val DATA_TYPE_CALL_ALARM = 122                // 0x7A
    const val DATA_TYPE_MESSAGE_ALARM = 123             // 0x7B
    const val DATA_TYPE_GET_DEV_DATA = 124              // 0x7C
    const val DATA_TYPE_HEART_AUTO_SWITCH = 128         // 0x80
    const val DATA_TYPE_MOTION_DATA = 144               // 0x90
    const val DATA_TYPE_APP_OPENING = 165               // 0xA5

    // K6_Sleep transition types
    const val SLEEP_TYPE_START = 1
    const val SLEEP_TYPE_DEEP = 2
    const val SLEEP_TYPE_LIGHT = 3
    const val SLEEP_TYPE_WAKEUP = 4
    const val SLEEP_TYPE_MOVEMENT = 5

    data class K6Packet(
        val cmd: Int,
        val dataType: Int,
        val n: Int,
        val payload: ByteArray,
        val devType: Int = DEV_TYPE_K6,
    )

    data class BatteryInfo(
        val level: Int,
        val isCharging: Boolean,
    )

    data class ParsedHealthBatch(
        val battery: BatteryInfo? = null,
        val steps: List<StepDay> = emptyList(),
        val heartRates: List<HeartRateSample> = emptyList(),
        val bloodPressures: List<BloodPressure> = emptyList(),
        val spo2Samples: List<Spo2Sample> = emptyList(),
        val temperatures: List<TemperatureSample> = emptyList(),
        val stressSamples: List<StressSample> = emptyList(),
        val sleepSessions: List<Pair<SleepSession, List<SleepSegment>>> = emptyList(),
        val livePulse: Int? = null,
        val liveSbp: Int? = null,
        val liveDbp: Int? = null,
        val liveSpo2: Int? = null,
        val liveTempCelsius: Float? = null,
        val measurementEnded: Boolean = false,
    )

    /**
     * Encodes a K6 message into one or more 20-byte `CEProtocolB` frames.
     */
    fun encodeFrames(
        cmd: Int,
        dataType: Int,
        payload: ByteArray? = null,
        n: Int = if (payload == null || payload.isEmpty()) 0 else 1,
        devType: Int = DEV_TYPE_K6,
    ): List<Frame> {
        val data = payload ?: ByteArray(0)
        val dataLen = data.size
        val contPages = if (dataLen <= HEADER_DATA_LEN) {
            0
        } else {
            (dataLen - HEADER_DATA_LEN + CONT_DATA_LEN - 1) / CONT_DATA_LEN
        }
        val frames = ArrayList<Frame>(1 + contPages)

        val header = ByteArray(FRAME_LEN)
        header[0] = 0x00
        header[1] = (devType and 0xFF).toByte()
        header[2] = (contPages and 0xFF).toByte()
        header[3] = (n and 0xFF).toByte()
        header[4] = (cmd and 0xFF).toByte()
        header[5] = (dataType and 0xFF).toByte()
        // bytes 6..7: CRC16 (0x0000 in TX per CEDevData.figureCrc16())
        header[6] = 0x00
        header[7] = 0x00
        header[8] = (dataLen and 0xFF).toByte()
        header[9] = ((dataLen ushr 8) and 0xFF).toByte()
        val firstChunk = minOf(HEADER_DATA_LEN, dataLen)
        if (firstChunk > 0) {
            System.arraycopy(data, 0, header, HEADER_LEN, firstChunk)
        }
        frames.add(Frame(header))

        for (page in 1..contPages) {
            val cont = ByteArray(FRAME_LEN)
            cont[0] = (page and 0xFF).toByte()
            val offset = HEADER_DATA_LEN + (page - 1) * CONT_DATA_LEN
            val count = minOf(CONT_DATA_LEN, dataLen - offset)
            if (count > 0) {
                System.arraycopy(data, offset, cont, 1, count)
            }
            frames.add(Frame(cont))
        }
        return frames
    }

    /**
     * Builds a single [Frame] containing the 20-byte `CEProtocolB` page(s) for [dataType].
     * Uses [CMD_TYPE_REQUEST] (`3`) when [payload] is null or empty, and [CMD_TYPE_SEND] (`1`)
     * when [payload] is non-empty.
     */
    fun buildFrame(dataType: Int, payload: ByteArray? = null, devType: Int = DEV_TYPE_K6): Frame {
        val hasPayload = payload != null && payload.isNotEmpty()
        val cmd = if (hasPayload) CMD_TYPE_SEND else CMD_TYPE_REQUEST
        val n = if (hasPayload) 1 else 0
        val pages = encodeFrames(cmd = cmd, dataType = dataType, payload = payload, n = n, devType = devType)
        if (pages.size == 1) return pages[0]
        val combined = ByteArray(pages.size * FRAME_LEN)
        pages.forEachIndexed { idx, frame ->
            System.arraycopy(frame.bytes, 0, combined, idx * FRAME_LEN, FRAME_LEN)
        }
        return Frame(combined)
    }

    /**
     * Builds the 20-byte app-to-ring `CMD_TYPE_ACK` (`4`) frame sent after receiving a complete packet.
     */
    fun buildAckFrame(dataType: Int, n: Int = 1, devType: Int = DEV_TYPE_K6): Frame =
        encodeFrames(
            cmd = CMD_TYPE_ACK,
            dataType = dataType,
            payload = byteArrayOf(ACK_TYPE_SUCCESS.toByte()),
            n = n,
            devType = devType,
        ).first()

    /**
     * Stateful `CEProtocolB` multi-page packet reassembler.
     * Supports both 20-byte segmented BLE notifications (`page 0`, `page 1`, ...) and
     * single-notification MTU>20 frames.
     */
    class PacketReassembler {
        private var currentCmd = 0
        private var currentDataType = 0
        private var currentN = 0
        private var currentDevType = DEV_TYPE_K6
        private var expectedTotalPages = 0
        private var expectedLen = 0
        private var buffer: ByteArray? = null
        private var lastPageIndex = 0

        @Volatile
        var lastSeenDevType: Int = DEV_TYPE_K6
            private set

        @Synchronized
        fun reset() {
            currentCmd = 0
            currentDataType = 0
            currentN = 0
            currentDevType = DEV_TYPE_K6
            expectedTotalPages = 0
            expectedLen = 0
            buffer = null
            lastPageIndex = 0
        }

        @Synchronized
        fun onChunk(raw: ByteArray): List<K6Packet> {
            if (raw.isEmpty()) return emptyList()
            // If multiple 20-byte CEProtocolB frames were coalesced into one notification, split them
            if (raw.size > FRAME_LEN && raw.size % FRAME_LEN == 0 && (raw[0].toInt() and 0xFF) == 0) {
                val results = mutableListOf<K6Packet>()
                var offset = 0
                while (offset < raw.size) {
                    results += onSinglePage(raw.copyOfRange(offset, offset + FRAME_LEN))
                    offset += FRAME_LEN
                }
                return results
            }
            return onSinglePage(raw)
        }

        private fun onSinglePage(raw: ByteArray): List<K6Packet> {
            val pageIndex = raw[0].toInt() and 0xFF
            if (pageIndex == 0) {
                if (raw.size < HEADER_LEN) return emptyList()
                val devType = raw[1].toInt() and 0xFF
                if (devType != 0) {
                    lastSeenDevType = devType
                }
                val totalPages = raw[2].toInt() and 0xFF
                val n = raw[3].toInt() and 0xFF
                val cmd = raw[4].toInt() and 0x0F
                val dataType = raw[5].toInt() and 0xFF
                val dataLen = (raw[8].toInt() and 0xFF) or ((raw[9].toInt() and 0xFF) shl 8)
                if (dataLen < 0 || dataLen > 8192) {
                    reset()
                    return emptyList()
                }
                val availableInFirst = raw.size - HEADER_LEN
                if (totalPages == 0 || availableInFirst >= dataLen) {
                    val payload = ByteArray(dataLen)
                    val copyLen = minOf(dataLen, availableInFirst)
                    if (copyLen > 0) {
                        System.arraycopy(raw, HEADER_LEN, payload, 0, copyLen)
                    }
                    reset()
                    return listOf(
                        K6Packet(
                            cmd = cmd,
                            dataType = dataType,
                            n = n,
                            payload = payload,
                            devType = if (devType != 0) devType else DEV_TYPE_K6,
                        ),
                    )
                }
                val buf = ByteArray(dataLen)
                val copyLen = minOf(HEADER_DATA_LEN, minOf(dataLen, availableInFirst))
                if (copyLen > 0) {
                    System.arraycopy(raw, HEADER_LEN, buf, 0, copyLen)
                }
                currentCmd = cmd
                currentDataType = dataType
                currentN = n
                currentDevType = if (devType != 0) devType else DEV_TYPE_K6
                expectedTotalPages = totalPages
                expectedLen = dataLen
                buffer = buf
                lastPageIndex = 0
                return emptyList()
            } else {
                val buf = buffer ?: return emptyList()
                if (pageIndex < 1 || pageIndex > expectedTotalPages) {
                    reset()
                    return emptyList()
                }
                val offset = HEADER_DATA_LEN + (pageIndex - 1) * CONT_DATA_LEN
                if (offset < expectedLen && raw.size > 1) {
                    val copyLen = minOf(CONT_DATA_LEN, minOf(expectedLen - offset, raw.size - 1))
                    if (copyLen > 0) {
                        System.arraycopy(raw, 1, buf, offset, copyLen)
                    }
                }
                lastPageIndex = pageIndex
                if (pageIndex >= expectedTotalPages) {
                    val completed = K6Packet(
                        cmd = currentCmd,
                        dataType = currentDataType,
                        n = currentN,
                        payload = buf,
                        devType = currentDevType,
                    )
                    reset()
                    return listOf(completed)
                }
                return emptyList()
            }
        }
    }

    // =========================================================================
    // TX Payload Builders
    // =========================================================================

    /** `DATA_TYPE_PAIR_FINISH = 120` (`0x78`): 2-byte pair-complete confirmation `[0x01, 0x00]`. */
    fun buildPairFinishPayload(status: Int = 1): ByteArray =
        byteArrayOf((status and 0xFF).toByte(), 0x00)

    /**
     * `DATA_TYPE_TIME = 104` (`0x68`, `K6_CESyncTime`):
     * 9-byte time sync payload:
     * - `bytes[0..3]` = UTC epoch seconds (4-byte LE)
     * - `bytes[4..7]` = local timezone offset in seconds (4-byte LE)
     * - `bytes[8]` = `(mdFormat shl 1) xor timeFormat` (`0` = 24h)
     */
    fun buildTimeSyncPayload(
        epochMs: Long,
        tzOffsetMs: Int = TimeZone.getDefault().getOffset(epochMs),
        is24Hour: Boolean = true,
    ): ByteArray {
        val out = ByteArray(9)
        putInt32LE(out, 0, (epochMs / 1000L).toInt())
        putInt32LE(out, 4, tzOffsetMs / 1000)
        out[8] = if (is24Hour) 0x00 else 0x01
        return out
    }

    /**
     * `DATA_TYPE_USERINFO = 102` (`0x66`, `K6_SendUserInfo`):
     * 9-byte user profile payload:
     * - `bytes[0..3]` = `userId` (4-byte LE)
     * - `bytes[4]` = `sex` (`0` = female, `1` = male)
     * - `bytes[5]` = `age`
     * - `bytes[6]` = `heightCm`
     * - `bytes[7]` = `weightKg`
     * - `bytes[8]` = `0`
     */
    fun buildUserInfoPayload(
        userId: Int = 1,
        gender: Int,
        age: Int,
        heightCm: Int,
        weightKg: Int,
    ): ByteArray {
        val out = ByteArray(9)
        putInt32LE(out, 0, userId)
        out[4] = (gender.coerceIn(0, 1) and 0xFF).toByte()
        out[5] = (age.coerceIn(5, 120) and 0xFF).toByte()
        out[6] = (heightCm.coerceIn(50, 250) and 0xFF).toByte()
        out[7] = (weightKg.coerceIn(20, 250) and 0xFF).toByte()
        out[8] = 0x00
        return out
    }

    /**
     * `DATA_TYPE_SET_TARGET = 111` (`0x6F`, `K6_SendGoal`):
     * 16-byte activity & sleep target payload:
     * - `bytes[0..3]` = `targetSteps` (4-byte LE)
     * - `bytes[4..7]` = `targetDistanceMeters` (4-byte LE)
     * - `bytes[8..11]` = `targetCalories` (4-byte LE)
     * - `bytes[12..13]` = `targetSleepMinutes` (2-byte LE)
     * - `bytes[14..15]` = `targetDurationMinutes` (2-byte LE)
     */
    fun buildGoalPayload(
        goalSteps: Int,
        goalDistanceMeters: Int = 5_000,
        goalCalories: Int = 300,
        goalSleepMinutes: Int = 480,
        goalDurationMinutes: Int = 60,
    ): ByteArray {
        val out = ByteArray(16)
        putInt32LE(out, 0, goalSteps.coerceAtLeast(100))
        putInt32LE(out, 4, goalDistanceMeters.coerceAtLeast(100))
        putInt32LE(out, 8, goalCalories.coerceAtLeast(10))
        putInt16LE(out, 12, goalSleepMinutes.coerceAtLeast(60))
        putInt16LE(out, 14, goalDurationMinutes.coerceAtLeast(10))
        return out
    }

    /**
     * `DATA_TYPE_HEART_AUTO_SWITCH = 128` (`0x80`, `K6_DATA_TYPE_HEART_AUTO_SWITCH`):
     * 8-byte automatic monitoring schedule payload:
     * - `bytes[0]` = `autoHrOnOff` (`1` = on, `0` = off)
     * - `bytes[1]` = `hr24hOnOff` (`1` = on, `0` = off)
     * - `bytes[2]` = `intervalMinutes`
     * - `bytes[3]` = `autoO2OnOff` (`1` = on, `0` = off)
     * - `bytes[4..7]` = `0x00`
     */
    fun buildAutoHeartSwitchPayload(
        hrEnabled: Boolean,
        intervalMinutes: Int,
        spo2Enabled: Boolean = true,
    ): ByteArray {
        val out = ByteArray(8)
        val onByte = if (hrEnabled) 0x01.toByte() else 0x00.toByte()
        out[0] = onByte
        out[1] = onByte
        out[2] = (intervalMinutes.coerceIn(5, 120) and 0xFF).toByte()
        out[3] = if (spo2Enabled) 0x01 else 0x00
        return out
    }

    /**
     * `K6_MixInfoStruct` serializer used by `DATA_TYPE_APP_SYNC = 110` (`0x6E`).
     */
    fun buildMixInfoPayload(properties: List<Pair<Int, ByteArray>>): ByteArray {
        val encodedProps = properties.map { (type, data) ->
            val propLen = 3 + data.size
            val prop = ByteArray(propLen)
            putInt16LE(prop, 0, propLen)
            prop[2] = (type and 0xFF).toByte()
            System.arraycopy(data, 0, prop, 3, data.size)
            prop
        }
        val totalPropsBytes = encodedProps.sumOf { it.size }
        val out = ByteArray(3 + totalPropsBytes)
        putInt16LE(out, 0, totalPropsBytes + 1)
        out[2] = (encodedProps.size and 0xFF).toByte()
        var offset = 3
        for (prop in encodedProps) {
            System.arraycopy(prop, 0, out, offset, prop.size)
            offset += prop.size
        }
        return out
    }

    /**
     * Builds the `DATA_TYPE_APP_SYNC = 110` (`0x6E`) composite sync payload (`K6SendDataManager.sendAynInfoDetail`),
     * bundling user profile (`102`), time sync (`104`), device data request (`124`: `[0x01, 0xFF, 0xFF, 0x00, 0x00]`),
     * language (`103`), foreground data switch (`109`), goals (`111`), and pair finish (`120`: `[0x01, 0x00]`).
     */
    fun buildAppSyncPayload(
        epochMs: Long,
        tzOffsetMs: Int = TimeZone.getDefault().getOffset(epochMs),
        profile: Profile? = null,
        currentYear: Int = 2026,
    ): ByteArray {
        val props = mutableListOf<Pair<Int, ByteArray>>()
        if (profile != null) {
            props += DATA_TYPE_USERINFO to buildUserInfoPayload(
                userId = 1,
                gender = profile.gender,
                age = profile.age(currentYear),
                heightCm = profile.heightCm,
                weightKg = profile.weightKg,
            )
        }
        props += DATA_TYPE_TIME to buildTimeSyncPayload(epochMs, tzOffsetMs)
        props += DATA_TYPE_GET_DEV_DATA to byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00)
        props += DATA_TYPE_LANGUAGE_SETTING to byteArrayOf(0x01) // English
        props += DATA_TYPE_SET_DATA_SWITCH to byteArrayOf(0x01)  // App in foreground
        if (profile != null) {
            props += DATA_TYPE_SET_TARGET to buildGoalPayload(
                goalSteps = profile.goalSteps,
                goalDistanceMeters = profile.goalDistanceMeters,
                goalCalories = profile.goalCalories,
                goalSleepMinutes = profile.goalSleepMinutes,
            )
        }
        props += DATA_TYPE_PAIR_FINISH to buildPairFinishPayload(1)
        return buildMixInfoPayload(props)
    }

    /** `DATA_TYPE_REAL_HR = 24` (`0x18`, `K6_DATA_TYPE_REAL_HR`): `[1]` = start, `[0]` = stop. */
    fun buildRealHrPayload(enable: Boolean): ByteArray =
        byteArrayOf(if (enable) 0x01 else 0x00)

    /** `DATA_TYPE_REAL_BP = 18` (`0x12`, `K6_DATA_TYPE_REAL_BP`): 6-byte `[enable, 0, 0, 0, sbp, dbp]`. */
    fun buildRealBpPayload(enable: Boolean, sbp: Int = 0, dbp: Int = 0): ByteArray =
        byteArrayOf(
            if (enable) 0x01 else 0x00,
            0x00,
            0x00,
            0x00,
            (sbp and 0xFF).toByte(),
            (dbp and 0xFF).toByte(),
        )

    /** `DATA_TYPE_REAL_O2 = 20` (`0x14`, `K6_DATA_TYPE_REAL_O2`): 5-byte `[enable, 0, 0, 0, spo2]`. */
    fun buildRealSpo2Payload(enable: Boolean, spo2: Int = 0): ByteArray =
        byteArrayOf(
            if (enable) 0x01 else 0x00,
            0x00,
            0x00,
            0x00,
            (spo2 and 0xFF).toByte(),
        )

    /** `DATA_TYPE_REAL_HRV = 45` (`0x2D`, `K6_DATA_TYPE_REAL_HRV`): `[1]` = start, `[0]` = stop. */
    fun buildRealHrvPayload(enable: Boolean): ByteArray =
        byteArrayOf(if (enable) 0x01 else 0x00)

    /** `DATA_TYPE_REAL_TEMP = 46` (`0x2E`, `K6_DATA_TYPE_REAL_TEMP`): `[1]` = start, `[0]` = stop. */
    fun buildRealTempPayload(enable: Boolean): ByteArray =
        byteArrayOf(if (enable) 0x01 else 0x00)

    // =========================================================================
    // RX Payload Parsers
    // =========================================================================

    /**
     * Parses a `K6_MixInfoStruct` container (`DATA_TYPE_DEV_SYNC = 9` or `DATA_TYPE_APP_SYNC = 110`)
     * into its embedded `(innerDataType, innerPayload)` property list.
     */
    fun parseMixInfoProperties(payload: ByteArray): List<Pair<Int, ByteArray>> {
        if (payload.size < 3) return emptyList()
        val itemCount = payload[2].toInt() and 0xFF
        val out = ArrayList<Pair<Int, ByteArray>>(itemCount)
        var offset = 3
        for (i in 0 until itemCount) {
            if (offset + 3 > payload.size) break
            val propLen = readUInt16LE(payload, offset)
            if (propLen < 3 || offset + propLen > payload.size) break
            val innerType = payload[offset + 2].toInt() and 0xFF
            val innerData = payload.copyOfRange(offset + 3, offset + propLen)
            out.add(innerType to innerData)
            offset += propLen
        }
        return out
    }

    /**
     * `DATA_TYPE_BATTERY_INFO = 3` (`0x03`, `ProcessDATA_TYPE_BATTERY_INFO`):
     * `payload[0]` = battery percentage (`0..100`), `payload[1]` = charging state (`1` = charging).
     */
    fun parseBatteryPayload(payload: ByteArray): BatteryInfo? {
        if (payload.isEmpty()) return null
        val level = (payload[0].toInt() and 0xFF).coerceIn(0, 100)
        val charging = payload.size >= 2 && (payload[1].toInt() and 0xFF) == 1
        return BatteryInfo(level = level, isCharging = charging)
    }

    /**
     * Parses `DATA_TYPE_REAL_SPORT = 4` (`0x04`) and `DATA_TYPE_HISTORY_SPORT = 5` (`0x05`) (`K6_Sport`, 20-byte items)
     * as well as `DATA_TYPE_SPORT_NEW_DATA_REAL = 50` (`0x32`, `K6_Mix_sport_Struct`, 24-byte items).
     */
    fun parseSportPayload(
        profileId: Long,
        todayEpochDay: Long,
        nowEpochMs: Long,
        dataType: Int,
        payload: ByteArray,
    ): List<StepDay> {
        if (payload.size < 3) return emptyList()
        val itemCount = payload[2].toInt() and 0xFF
        val bodyLen = payload.size - 3
        if (itemCount <= 0 || bodyLen <= 0) return emptyList()

        val byEpochDay = LinkedHashMap<Long, StepDay>()
        if (dataType == DATA_TYPE_SPORT_NEW_DATA_REAL || (bodyLen % 24 == 0 && bodyLen / itemCount == 24)) {
            var offset = 3
            for (i in 0 until itemCount) {
                if (offset + 24 > payload.size) break
                val steps = readInt32LE(payload, offset + 4)
                val distanceM = readInt32LE(payload, offset + 8)
                val rawCal = readInt32LE(payload, offset + 12)
                val startSec = readUInt32LE(payload, offset + 16)
                val durSec = readInt32LE(payload, offset + 20)
                offset += 24
                if (steps < 0 || steps > 200_000) continue
                val tsMs = deviceSecondsToEpochMillis(startSec, nowEpochMs)
                val epochDay = if (startSec > 0L) epochMsToLocalEpochDay(tsMs) else todayEpochDay
                val kcal = normalizeCaloriesKcal(rawCal)
                val durMin = (durSec.coerceAtLeast(0) / 60).coerceAtLeast(if (steps > 0) (steps / 100).coerceAtLeast(1) else 0)
                mergeStepDay(byEpochDay, profileId, epochDay, steps, kcal, distanceM.coerceAtLeast(0), durMin)
            }
        } else {
            // Standard 20-byte K6_Sport records
            var offset = 3
            for (i in 0 until itemCount) {
                if (offset + 20 > payload.size) break
                val startSec = readUInt32LE(payload, offset)
                val steps = readInt32LE(payload, offset + 4)
                val distanceM = readUInt24LE(payload, offset + 8)
                val rawCal = readUInt24LE(payload, offset + 12)
                val durSec = readInt32LE(payload, offset + 16)
                offset += 20
                if (steps < 0 || steps > 200_000) continue
                val tsMs = deviceSecondsToEpochMillis(startSec, nowEpochMs)
                val epochDay = if (startSec > 0L) epochMsToLocalEpochDay(tsMs) else todayEpochDay
                val kcal = normalizeCaloriesKcal(rawCal)
                val durMin = (durSec.coerceAtLeast(0) / 60).coerceAtLeast(if (steps > 0) (steps / 100).coerceAtLeast(1) else 0)
                mergeStepDay(byEpochDay, profileId, epochDay, steps, kcal, distanceM.coerceAtLeast(0), durMin)
            }
        }
        return byEpochDay.values.toList()
    }

    private fun mergeStepDay(
        map: MutableMap<Long, StepDay>,
        profileId: Long,
        epochDay: Long,
        steps: Int,
        kcal: Int,
        distanceM: Int,
        durationMin: Int,
    ) {
        val existing = map[epochDay]
        if (existing == null || steps >= existing.steps) {
            map[epochDay] = StepDay(
                profileId = profileId,
                date = epochDay,
                steps = maxOf(steps, existing?.steps ?: 0),
                distanceMeters = maxOf(distanceM, existing?.distanceMeters ?: 0),
                calories = maxOf(kcal, existing?.calories ?: 0),
                durationMin = maxOf(durationMin, existing?.durationMin ?: 0),
            )
        }
    }

    /**
     * `DATA_TYPE_REAL_HEART = 7` (`0x07`), `DATA_TYPE_HISTORY_HEART = 8` (`0x08`) (`K6_HeartStruct`, 5-byte items
     * after 3-byte header), and `DATA_TYPE_REAL_HR = 24` (`0x18`, 2-byte `[status, bpm]`).
     */
    fun parseHeartRatePayload(
        profileId: Long,
        nowEpochMs: Long,
        dataType: Int,
        payload: ByteArray,
    ): List<HeartRateSample> {
        if (payload.isEmpty()) return emptyList()
        if (dataType == DATA_TYPE_REAL_HR && payload.size <= 4) {
            val status = payload[0].toInt() and 0xFF
            val bpm = if (payload.size >= 2) payload[1].toInt() and 0xFF else status
            return if (status != 0 && bpm in 30..240) {
                listOf(HeartRateSample(profileId = profileId, epochMs = nowEpochMs, bpm = bpm))
            } else {
                emptyList()
            }
        }
        val startOffset = if (payload.size >= 8 && (payload.size - 3) % 5 == 0) 3 else 0
        val out = mutableListOf<HeartRateSample>()
        var offset = startOffset
        while (offset + 5 <= payload.size) {
            val sec = readUInt32LE(payload, offset)
            val bpm = payload[offset + 4].toInt() and 0xFF
            offset += 5
            if (bpm in 30..240) {
                val epochMs = deviceSecondsToEpochMillis(sec, nowEpochMs)
                out.add(HeartRateSample(profileId = profileId, epochMs = epochMs, bpm = bpm))
            }
        }
        return out
    }

    /**
     * `DATA_TYPE_REAL_BP = 18` (`0x12`) and `DATA_TYPE_HISTORY_BP = 41` (`0x29`) (`K6_DATA_TYPE_REAL_BP`, 6-byte items:
     * `bytes[0..3]` = timestampSeconds LE, `byte[4]` = sbp, `byte[5]` = dbp).
     */
    fun parseBloodPressurePayload(
        profileId: Long,
        nowEpochMs: Long,
        payload: ByteArray,
        source: BpSource = BpSource.AUTO,
    ): List<BloodPressure> {
        if (payload.size < 2) return emptyList()
        val startOffset = when {
            payload.size >= 9 && (payload.size - 3) % 6 == 0 -> 3
            payload.size % 6 == 0 -> 0
            else -> -1
        }
        if (startOffset < 0) return emptyList()
        val out = mutableListOf<BloodPressure>()
        var offset = startOffset
        while (offset + 6 <= payload.size) {
            val sec = readUInt32LE(payload, offset)
            val sbp = payload[offset + 4].toInt() and 0xFF
            val dbp = payload[offset + 5].toInt() and 0xFF
            offset += 6
            if (sbp in 70..230 && dbp in 40..150 && sbp > dbp) {
                val epochMs = deviceSecondsToEpochMillis(sec, nowEpochMs)
                out.add(
                    BloodPressure(
                        profileId = profileId,
                        epochMs = epochMs,
                        sbp = sbp,
                        dbp = dbp,
                        source = source,
                    ),
                )
            }
        }
        return out
    }

    /**
     * `DATA_TYPE_REAL_O2 = 20` (`0x14`) and `DATA_TYPE_HISTORY_O2 = 40` (`0x28`) (`K6_DATA_TYPE_REAL_O2`, 5-byte items:
     * `bytes[0..3]` = timestampSeconds LE, `byte[4]` = spo2%).
     */
    fun parseSpo2Payload(
        profileId: Long,
        nowEpochMs: Long,
        payload: ByteArray,
    ): List<Spo2Sample> {
        if (payload.isEmpty()) return emptyList()
        if (payload.size == 2) {
            val status = payload[0].toInt() and 0xFF
            val spo2 = payload[1].toInt() and 0xFF
            return if (status != 0 && spo2 in 70..100) {
                listOf(Spo2Sample(profileId = profileId, epochMs = nowEpochMs, percent = spo2))
            } else {
                emptyList()
            }
        }
        val startOffset = if (payload.size >= 8 && (payload.size - 3) % 5 == 0) 3 else 0
        val out = mutableListOf<Spo2Sample>()
        var offset = startOffset
        while (offset + 5 <= payload.size) {
            val sec = readUInt32LE(payload, offset)
            val spo2 = payload[offset + 4].toInt() and 0xFF
            offset += 5
            if (spo2 in 70..100) {
                val epochMs = deviceSecondsToEpochMillis(sec, nowEpochMs)
                out.add(Spo2Sample(profileId = profileId, epochMs = epochMs, percent = spo2))
            }
        }
        return out
    }

    /**
     * `DATA_TYPE_REAL_TEMP = 46` (`0x2E`) and `DATA_TYPE_HISTORY_TEMP = 47` (`0x2F`) (`K6_TempStruct.parseFloat`):
     * 3-byte header `[allLo, allHi, count]` followed by 8-byte (or 6-byte) items:
     * - `item[0..3]` = timestampSeconds (4-byte LE)
     * - `item[4..5]` = temperature in tenths of °C (2-byte LE unsigned, e.g. `365` -> `36.5 °C`)
     */
    fun parseTemperaturePayload(
        profileId: Long,
        nowEpochMs: Long,
        payload: ByteArray,
    ): List<TemperatureSample> {
        if (payload.size < 2) return emptyList()
        if (payload.size == 2) {
            val rawVal = readUInt16LE(payload, 0)
            val celsius = if (rawVal in 250..430) rawVal / 10.0 else null
            return if (celsius != null) {
                listOf(
                    TemperatureSample(
                        profileId = profileId,
                        epochMs = nowEpochMs,
                        surfaceCelsius = celsius,
                        bodyCelsius = celsius,
                    ),
                )
            } else {
                emptyList()
            }
        }
        val hasHeader = payload.size > 3 && ((payload.size - 3) % 8 == 0 || (payload.size - 3) % 6 == 0)
        val startOffset = if (hasHeader) 3 else 0
        val bodyLen = payload.size - startOffset
        val stride = when {
            bodyLen % 8 == 0 -> 8
            bodyLen % 6 == 0 -> 6
            else -> return emptyList()
        }
        val out = mutableListOf<TemperatureSample>()
        var offset = startOffset
        while (offset + 6 <= payload.size) {
            val sec = readUInt32LE(payload, offset)
            val tenthsC = readUInt16LE(payload, offset + 4)
            offset += stride
            val celsius = tenthsC / 10.0
            if (celsius in 25.0..43.5) {
                val epochMs = deviceSecondsToEpochMillis(sec, nowEpochMs)
                out.add(
                    TemperatureSample(
                        profileId = profileId,
                        epochMs = epochMs,
                        surfaceCelsius = celsius,
                        bodyCelsius = celsius,
                    ),
                )
            }
        }
        return out
    }

    /**
     * `DATA_TYPE_HISTORY_HRV = 42` (`0x2A`) and `DATA_TYPE_REAL_HRV = 45` (`0x2D`):
     * 3-byte header followed by 5-byte `K6_HeartStruct` items (`item[0..3]` = timestampSeconds LE,
     * `item[4]` = stress/HRV index `1..100`).
     */
    fun parseHrvStressPayload(
        profileId: Long,
        nowEpochMs: Long,
        payload: ByteArray,
    ): List<StressSample> {
        if (payload.isEmpty()) return emptyList()
        if (payload.size == 2) {
            val status = payload[0].toInt() and 0xFF
            val value = payload[1].toInt() and 0xFF
            return if (status != 0 && value in 1..100) {
                listOf(StressSample(profileId = profileId, epochMs = nowEpochMs, score = value))
            } else {
                emptyList()
            }
        }
        val startOffset = if (payload.size >= 8 && (payload.size - 3) % 5 == 0) 3 else 0
        val out = mutableListOf<StressSample>()
        var offset = startOffset
        while (offset + 5 <= payload.size) {
            val sec = readUInt32LE(payload, offset)
            val rawScore = payload[offset + 4].toInt() and 0xFF
            offset += 5
            if (rawScore in 1..120) {
                val epochMs = deviceSecondsToEpochMillis(sec, nowEpochMs)
                out.add(
                    StressSample(
                        profileId = profileId,
                        epochMs = epochMs,
                        score = rawScore.coerceIn(1, 100),
                    ),
                )
            }
        }
        return out
    }

    /**
     * `DATA_TYPE_SLEEP = 6` (`0x06`, `ProcessDATA_TYPE_SLEEP_NEW`):
     * - `payload[0..1]` = total items (2-byte LE)
     * - `payload[2]` = `groupCount`
     * - Starting at `offset = 3`, each group is 76 bytes:
     *   - `group[0]` = `validItems` (`0..15`)
     *   - Followed by 15 fixed 5-byte transition slots (`sleepType: u8`, `sleepTimeSeconds: u32 LE`).
     * - Consecutive transitions from `SLEEP_START (1)` to `SLEEP_WAKEUP (4)` form a [SleepSession]
     *   and its stage [SleepSegment]s.
     */
    fun parseSleepPayload(
        profileId: Long,
        nowEpochMs: Long,
        payload: ByteArray,
    ): List<Pair<SleepSession, List<SleepSegment>>> {
        if (payload.size < 4) return emptyList()
        val groupCount = payload[2].toInt() and 0xFF
        if (groupCount <= 0) return emptyList()

        data class Transition(val type: Int, val epochMs: Long)

        val transitions = mutableListOf<Transition>()
        var offset = 3
        for (g in 0 until groupCount) {
            if (offset >= payload.size) break
            val validItems = (payload[offset].toInt() and 0xFF).coerceAtMost(15)
            offset += 1
            for (slot in 0 until 15) {
                if (offset + 5 > payload.size) break
                val sleepType = payload[offset].toInt() and 0xFF
                val sleepSec = readUInt32LE(payload, offset + 1)
                offset += 5
                if (slot < validItems && sleepSec > 0L && sleepType in 1..5) {
                    val epochMs = deviceSecondsToEpochMillis(sleepSec, nowEpochMs)
                    transitions.add(Transition(type = sleepType, epochMs = epochMs))
                }
            }
        }
        if (transitions.size < 2) return emptyList()

        // Group transitions into sessions delimited by SLEEP_TYPE_START (1) .. SLEEP_TYPE_WAKEUP (4)
        val rawSessions = mutableListOf<List<Transition>>()
        var current = mutableListOf<Transition>()
        for (t in transitions) {
            if (t.type == SLEEP_TYPE_START) {
                if (current.size >= 2) rawSessions.add(current)
                current = mutableListOf(t)
            } else {
                if (current.isEmpty()) current.add(t) else current.add(t)
                if (t.type == SLEEP_TYPE_WAKEUP) {
                    if (current.size >= 2) rawSessions.add(current)
                    current = mutableListOf()
                }
            }
        }
        if (current.size >= 2) rawSessions.add(current)

        val results = mutableListOf<Pair<SleepSession, List<SleepSegment>>>()
        for (sessionTransitions in rawSessions) {
            val ordered = sessionTransitions.sortedBy { it.epochMs }
            val startMs = ordered.first().epochMs
            val endMs = ordered.last().epochMs
            if (endMs <= startMs) continue

            val segments = mutableListOf<SleepSegment>()
            var deepMin = 0
            var lightMin = 0
            var awakeMin = 0

            for (i in 0 until ordered.size - 1) {
                val prev = ordered[i]
                val next = ordered[i + 1]
                val durMin = ((next.epochMs - prev.epochMs) / 60_000L).toInt()
                if (durMin <= 0 || durMin > 14 * 60) continue
                val stage = when (prev.type) {
                    SLEEP_TYPE_DEEP -> {
                        deepMin += durMin
                        1 // Deep
                    }
                    SLEEP_TYPE_MOVEMENT, SLEEP_TYPE_WAKEUP -> {
                        awakeMin += durMin
                        4 // Awake
                    }
                    else -> {
                        // SLEEP_TYPE_START (1) is mapped to SLEEP_LIGHT (3) in ProcessDATA_TYPE_SLEEP_NEW
                        lightMin += durMin
                        2 // Light
                    }
                }
                segments.add(
                    SleepSegment(
                        sessionId = 0L,
                        stage = stage,
                        durationMin = durMin,
                    ),
                )
            }
            val totalSleepMin = deepMin + lightMin
            if (totalSleepMin <= 0 || segments.isEmpty()) continue
            val session = SleepSession(
                profileId = profileId,
                startEpoch = startMs,
                endEpoch = endMs,
                isNap = totalSleepMin < 180,
            )
            results.add(session to segments)
        }
        return results
    }

    /**
     * Unified packet parser for any `DATA_TYPE_*` opcode, including recursive unpacking of
     * `DATA_TYPE_DEV_SYNC = 9` and `DATA_TYPE_APP_SYNC = 110` `K6_MixInfoStruct` containers.
     */
    fun parsePacket(
        profileId: Long,
        todayEpochDay: Long,
        nowEpochMs: Long,
        dataType: Int,
        payload: ByteArray,
    ): ParsedHealthBatch {
        return when (dataType) {
            DATA_TYPE_BATTERY_INFO -> {
                ParsedHealthBatch(battery = parseBatteryPayload(payload))
            }

            DATA_TYPE_REAL_SPORT,
            DATA_TYPE_HISTORY_SPORT,
            DATA_TYPE_SPORT_NEW_DATA_REAL -> {
                ParsedHealthBatch(
                    steps = parseSportPayload(profileId, todayEpochDay, nowEpochMs, dataType, payload),
                )
            }

            DATA_TYPE_REAL_HEART,
            DATA_TYPE_HISTORY_HEART,
            DATA_TYPE_REAL_HR -> {
                val samples = parseHeartRatePayload(profileId, nowEpochMs, dataType, payload)
                val ended = dataType == DATA_TYPE_REAL_HR && payload.isNotEmpty() && (payload[0].toInt() and 0xFF) == 0
                ParsedHealthBatch(
                    heartRates = samples,
                    livePulse = samples.lastOrNull()?.bpm,
                    measurementEnded = ended,
                )
            }

            DATA_TYPE_REAL_BP,
            DATA_TYPE_HISTORY_BP -> {
                val source = if (dataType == DATA_TYPE_REAL_BP) BpSource.MANUAL else BpSource.AUTO
                val bps = parseBloodPressurePayload(profileId, nowEpochMs, payload, source = source)
                val last = bps.lastOrNull()
                val ended = dataType == DATA_TYPE_REAL_BP && payload.size == 1 && (payload[0].toInt() and 0xFF) == 0
                ParsedHealthBatch(
                    bloodPressures = bps,
                    liveSbp = last?.sbp,
                    liveDbp = last?.dbp,
                    measurementEnded = ended,
                )
            }

            DATA_TYPE_REAL_O2,
            DATA_TYPE_HISTORY_O2 -> {
                val samples = parseSpo2Payload(profileId, nowEpochMs, payload)
                val ended = dataType == DATA_TYPE_REAL_O2 && payload.size == 1 && (payload[0].toInt() and 0xFF) == 0
                ParsedHealthBatch(
                    spo2Samples = samples,
                    liveSpo2 = samples.lastOrNull()?.percent,
                    measurementEnded = ended,
                )
            }

            DATA_TYPE_REAL_TEMP,
            DATA_TYPE_HISTORY_TEMP -> {
                val temps = parseTemperaturePayload(profileId, nowEpochMs, payload)
                val ended = dataType == DATA_TYPE_REAL_TEMP && payload.size == 1 && (payload[0].toInt() and 0xFF) == 0
                ParsedHealthBatch(
                    temperatures = temps,
                    liveTempCelsius = temps.lastOrNull()?.bodyCelsius?.toFloat(),
                    measurementEnded = ended,
                )
            }

            DATA_TYPE_REAL_HRV,
            DATA_TYPE_HISTORY_HRV -> {
                val stress = parseHrvStressPayload(profileId, nowEpochMs, payload)
                val ended = dataType == DATA_TYPE_REAL_HRV && payload.size == 1 && (payload[0].toInt() and 0xFF) == 0
                ParsedHealthBatch(
                    stressSamples = stress,
                    measurementEnded = ended,
                )
            }

            DATA_TYPE_SLEEP -> {
                ParsedHealthBatch(
                    sleepSessions = parseSleepPayload(profileId, nowEpochMs, payload),
                )
            }

            DATA_TYPE_DEV_SYNC,
            DATA_TYPE_APP_SYNC -> {
                var merged = ParsedHealthBatch()
                for ((innerType, innerData) in parseMixInfoProperties(payload)) {
                    val sub = parsePacket(profileId, todayEpochDay, nowEpochMs, innerType, innerData)
                    merged = merged.mergeWith(sub)
                }
                merged
            }

            else -> ParsedHealthBatch()
        }
    }

    fun ParsedHealthBatch.mergeWith(other: ParsedHealthBatch): ParsedHealthBatch = ParsedHealthBatch(
        battery = other.battery ?: battery,
        steps = steps + other.steps,
        heartRates = heartRates + other.heartRates,
        bloodPressures = bloodPressures + other.bloodPressures,
        spo2Samples = spo2Samples + other.spo2Samples,
        temperatures = temperatures + other.temperatures,
        stressSamples = stressSamples + other.stressSamples,
        sleepSessions = sleepSessions + other.sleepSessions,
        livePulse = other.livePulse ?: livePulse,
        liveSbp = other.liveSbp ?: liveSbp,
        liveDbp = other.liveDbp ?: liveDbp,
        liveSpo2 = other.liveSpo2 ?: liveSpo2,
        liveTempCelsius = other.liveTempCelsius ?: liveTempCelsius,
        measurementEnded = measurementEnded || other.measurementEnded,
    )

    // =========================================================================
    // Byte & Time Helpers
    // =========================================================================

    /**
     * Converts a 4-byte device timestamp in seconds to UTC epoch milliseconds.
     * In `ce.com.cenewbluesdk.uitl.TimeUtil.s2CForDev(sec, true)`, the ring's internal RTC
     * runs in local-shifted epoch seconds (`utcSec + tzOffsetSec`), so `relativeTime2Timestamp`
     * subtracts the timezone offset. We select whichever interpretation (`rawMs - tzOffset` vs
     * `rawMs`) does not lie in the future relative to [nowEpochMs].
     */
    fun deviceSecondsToEpochMillis(deviceSeconds: Long, nowEpochMs: Long): Long {
        if (deviceSeconds <= 0L) return nowEpochMs
        val rawMs = deviceSeconds * 1000L
        val tz = TimeZone.getDefault()
        val adjustedMs = rawMs - tz.getOffset(rawMs)
        val futureAllowanceMs = 10 * 60_000L
        return when {
            rawMs > nowEpochMs + futureAllowanceMs && adjustedMs <= nowEpochMs + futureAllowanceMs -> adjustedMs
            abs(adjustedMs - nowEpochMs) < abs(rawMs - nowEpochMs) -> adjustedMs
            else -> rawMs
        }
    }

    private fun epochMsToLocalEpochDay(epochMs: Long): Long {
        val tzOffsetMs = TimeZone.getDefault().getOffset(epochMs)
        return (epochMs + tzOffsetMs) / 86_400_000L
    }

    private fun normalizeCaloriesKcal(rawCalories: Int): Int {
        if (rawCalories <= 0) return 0
        // Some K6 firmware revisions report calories in cal (1/1000 kcal) when > 10_000
        return if (rawCalories > 15_000) rawCalories / 1000 else rawCalories
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt24LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        readInt32LE(bytes, offset).toLong() and 0xFFFF_FFFFL

    private fun putInt16LE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putInt32LE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
