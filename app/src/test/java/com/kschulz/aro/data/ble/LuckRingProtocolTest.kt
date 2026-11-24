package com.kschulz.aro.data.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LuckRingProtocolTest {

    private val profileId = 1L
    private val nowMs = 1_711_800_000_000L
    private val todayEpochDay = 19812L

    @Test
    fun `encodeFrames builds single 20-byte frame for payload up to 10 bytes`() {
        val payload = byteArrayOf(0x01, 0x02, 0x03)
        val frames = LuckRingProtocol.encodeFrames(
            cmd = LuckRingProtocol.CMD_TYPE_SEND,
            dataType = LuckRingProtocol.DATA_TYPE_REAL_HR,
            payload = payload,
            n = 7,
        )

        assertEquals(1, frames.size)
        val frame = frames[0].bytes
        assertEquals(20, frame.size)
        assertEquals(0x00.toByte(), frame[0])
        assertEquals(0x01.toByte(), frame[1])
        assertEquals(0x00.toByte(), frame[2]) // 0 continuation pages
        assertEquals(7.toByte(), frame[3])
        assertEquals(LuckRingProtocol.CMD_TYPE_SEND.toByte(), frame[4])
        assertEquals(LuckRingProtocol.DATA_TYPE_REAL_HR.toByte(), frame[5])
        assertEquals(3.toByte(), frame[8]) // length lo
        assertEquals(0.toByte(), frame[9]) // length hi
        assertEquals(0x01.toByte(), frame[10])
        assertEquals(0x02.toByte(), frame[11])
        assertEquals(0x03.toByte(), frame[12])
    }

    @Test
    fun `encodeFrames and PacketReassembler round-trip multi-page packet`() {
        val payload = ByteArray(35) { (it + 1).toByte() }
        val frames = LuckRingProtocol.encodeFrames(
            cmd = LuckRingProtocol.CMD_TYPE_SEND,
            dataType = LuckRingProtocol.DATA_TYPE_APP_SYNC,
            payload = payload,
            n = 42,
        )

        // 35 bytes -> 10 bytes in header page + 19 bytes in page 1 + 6 bytes in page 2 = 3 frames
        assertEquals(3, frames.size)
        assertEquals(2.toByte(), frames[0].bytes[2]) // 2 continuation pages
        assertEquals(1.toByte(), frames[1].bytes[0]) // page 1
        assertEquals(2.toByte(), frames[2].bytes[0]) // page 2

        val reassembler = LuckRingProtocol.PacketReassembler()
        assertTrue(reassembler.onChunk(frames[0].bytes).isEmpty())
        assertTrue(reassembler.onChunk(frames[1].bytes).isEmpty())
        val completed = reassembler.onChunk(frames[2].bytes)

        assertEquals(1, completed.size)
        val packet = completed.first()
        assertEquals(42, packet.n)
        assertEquals(LuckRingProtocol.CMD_TYPE_SEND, packet.cmd)
        assertEquals(LuckRingProtocol.DATA_TYPE_APP_SYNC, packet.dataType)
        assertArrayEquals(payload, packet.payload)
    }

    @Test
    fun `buildAckFrame echoes sequence and dataType`() {
        val ack = LuckRingProtocol.buildAckFrame(
            dataType = LuckRingProtocol.DATA_TYPE_HISTORY_HEART,
            n = 19,
        ).bytes
        assertEquals(20, ack.size)
        assertEquals(19.toByte(), ack[3])
        assertEquals(LuckRingProtocol.CMD_TYPE_ACK.toByte(), ack[4])
        assertEquals(LuckRingProtocol.DATA_TYPE_HISTORY_HEART.toByte(), ack[5])
        assertEquals(1.toByte(), ack[8])
        assertEquals(1.toByte(), ack[10])
    }

    @Test
    fun `parseBatteryPayload clamps battery percentage and parses charging flag`() {
        val parsed = LuckRingProtocol.parseBatteryPayload(byteArrayOf(88, 0x01))
        assertNotNull(parsed)
        assertEquals(88, parsed!!.level)
        assertTrue(parsed.isCharging)
    }

    @Test
    fun `parseHeartRatePayload parses 5-byte history structs`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(2) // total items
            .put(2.toByte()) // count
            .putInt(ts)
            .put(74.toByte())
            .putInt(ts + 300)
            .put(82.toByte())
            .array()

        val parsed = LuckRingProtocol.parseHeartRatePayload(
            profileId = profileId,
            nowEpochMs = nowMs,
            dataType = LuckRingProtocol.DATA_TYPE_HISTORY_HEART,
            payload = payload,
        )
        assertEquals(2, parsed.size)
        assertEquals(74, parsed[0].bpm)
        assertEquals(82, parsed[1].bpm)
    }

    @Test
    fun `parseBloodPressurePayload parses 6-byte structs`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .put(1.toByte())
            .putInt(ts)
            .put(122.toByte()) // systolic
            .put(78.toByte())  // diastolic
            .array()

        val parsed = LuckRingProtocol.parseBloodPressurePayload(
            profileId = profileId,
            nowEpochMs = nowMs,
            payload = payload,
        )
        assertEquals(1, parsed.size)
        assertEquals(122, parsed[0].sbp)
        assertEquals(78, parsed[0].dbp)
    }

    @Test
    fun `parseSpo2Payload parses 5-byte structs`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .put(1.toByte())
            .putInt(ts)
            .put(98.toByte())
            .array()

        val parsed = LuckRingProtocol.parseSpo2Payload(
            profileId = profileId,
            nowEpochMs = nowMs,
            payload = payload,
        )
        assertEquals(1, parsed.size)
        assertEquals(98, parsed[0].percent)
    }

    @Test
    fun `parseTemperaturePayload parses tenths of Celsius`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .put(1.toByte())
            .putInt(ts)
            .putShort(368.toShort()) // 36.8 C
            .putShort(0)
            .array()

        val parsed = LuckRingProtocol.parseTemperaturePayload(
            profileId = profileId,
            nowEpochMs = nowMs,
            payload = payload,
        )
        assertEquals(1, parsed.size)
        assertEquals(36.8, parsed[0].bodyCelsius, 0.01)
    }

    @Test
    fun `parseHrvStressPayload parses raw stress without random substitution`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .put(1.toByte())
            .putInt(ts)
            .put(85.toByte())
            .array()

        val parsed = LuckRingProtocol.parseHrvStressPayload(
            profileId = profileId,
            nowEpochMs = nowMs,
            payload = payload,
        )
        assertEquals(1, parsed.size)
        assertEquals(85, parsed[0].score)
    }

    @Test
    fun `parseSportPayload parses 20-byte K6_Sport structs`() {
        val ts = 1_711_799_000
        val payload = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1)
            .put(1.toByte())
            .putInt(ts)
            .putInt(4500) // steps
            .putInt(3200) // distanceM (24-bit LE)
            .putInt(185)  // calories (24-bit LE)
            .putInt(1800) // durationSec
            .array()

        val parsed = LuckRingProtocol.parseSportPayload(
            profileId = profileId,
            todayEpochDay = todayEpochDay,
            nowEpochMs = nowMs,
            dataType = LuckRingProtocol.DATA_TYPE_REAL_SPORT,
            payload = payload,
        )
        assertEquals(1, parsed.size)
        assertEquals(4500, parsed[0].steps)
        assertEquals(3200, parsed[0].distanceMeters)
        assertEquals(185, parsed[0].calories)
    }

    @Test
    fun `parseSleepPayload parses 76-byte K6_Sleep transition group`() {
        val startSec = 1_711_753_200 // 00:00
        val deepSec = startSec + 30 * 60
        val lightSec = deepSec + 90 * 60
        val wakeSec = lightSec + 120 * 60

        val buf = ByteBuffer.allocate(3 + 76).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(1) // total groups
        buf.put(1.toByte()) // groupCount = 1
        buf.put(4.toByte()) // validItems = 4
        // Slot 0: SLEEP_TYPE_START (1) -> Light (2), 30 min
        buf.put(LuckRingProtocol.SLEEP_TYPE_START.toByte())
        buf.putInt(startSec)
        // Slot 1: SLEEP_TYPE_DEEP (2) -> Deep (1), 90 min
        buf.put(LuckRingProtocol.SLEEP_TYPE_DEEP.toByte())
        buf.putInt(deepSec)
        // Slot 2: SLEEP_TYPE_LIGHT (3) -> Light (2), 120 min
        buf.put(LuckRingProtocol.SLEEP_TYPE_LIGHT.toByte())
        buf.putInt(lightSec)
        // Slot 3: SLEEP_TYPE_WAKEUP (4)
        buf.put(LuckRingProtocol.SLEEP_TYPE_WAKEUP.toByte())
        buf.putInt(wakeSec)

        val parsed = LuckRingProtocol.parseSleepPayload(
            profileId = profileId,
            nowEpochMs = nowMs,
            payload = buf.array(),
        )
        assertEquals(1, parsed.size)
        val (session, segments) = parsed[0]
        assertEquals(240 * 60_000L, session.endEpoch - session.startEpoch)
        assertEquals(3, segments.size)
        assertEquals(2, segments[0].stage) // Light
        assertEquals(30, segments[0].durationMin)
        assertEquals(1, segments[1].stage) // Deep
        assertEquals(90, segments[1].durationMin)
        assertEquals(2, segments[2].stage) // Light
        assertEquals(120, segments[2].durationMin)
    }

    @Test
    fun `buildMixInfoPayload and parsePacket unpack nested K6_MixInfoStruct properties`() {
        val batterySub = byteArrayOf(94, 0x00)
        val hrSub = byteArrayOf(0x01, 68)

        val mixPayload = LuckRingProtocol.buildMixInfoPayload(
            listOf(
                LuckRingProtocol.DATA_TYPE_BATTERY_INFO to batterySub,
                LuckRingProtocol.DATA_TYPE_REAL_HR to hrSub,
            ),
        )

        val batch = LuckRingProtocol.parsePacket(
            profileId = profileId,
            todayEpochDay = todayEpochDay,
            nowEpochMs = nowMs,
            dataType = LuckRingProtocol.DATA_TYPE_DEV_SYNC,
            payload = mixPayload,
        )

        assertNotNull(batch.battery)
        assertEquals(94, batch.battery!!.level)
        assertEquals(1, batch.heartRates.size)
        assertEquals(68, batch.heartRates[0].bpm)
        assertEquals(68, batch.livePulse)
    }

    @Test
    fun `PacketReassembler accepts L17 ring notifications with devType 0xFF and echoes devType in ACK`() {
        // Real L17 frame captured from logcat: 00 FF 00 04 21 03 00 00 02 00 5B 00 00 00 00 19 00 00 00 00
        val raw = byteArrayOf(
            0x00, 0xFF.toByte(), 0x00, 0x04, 0x21, 0x03, 0x00, 0x00, 0x02, 0x00,
            0x5B, 0x00, 0x00, 0x00, 0x00, 0x19, 0x00, 0x00, 0x00, 0x00,
        )
        val reassembler = LuckRingProtocol.PacketReassembler()
        val packets = reassembler.onChunk(raw)

        assertEquals(1, packets.size)
        val pkt = packets.first()
        assertEquals(0xFF, pkt.devType)
        assertEquals(LuckRingProtocol.CMD_TYPE_SEND, pkt.cmd)
        assertEquals(LuckRingProtocol.DATA_TYPE_BATTERY_INFO, pkt.dataType)
        assertEquals(4, pkt.n)
        assertArrayEquals(byteArrayOf(0x5B, 0x00), pkt.payload)
        assertEquals(0xFF, reassembler.lastSeenDevType)

        val ack = LuckRingProtocol.buildAckFrame(pkt.dataType, pkt.n, pkt.devType).bytes
        assertEquals(0xFF.toByte(), ack[1])
        assertEquals(4.toByte(), ack[3])
        assertEquals(LuckRingProtocol.CMD_TYPE_ACK.toByte(), ack[4])
        assertEquals(LuckRingProtocol.DATA_TYPE_BATTERY_INFO.toByte(), ack[5])
    }
}
