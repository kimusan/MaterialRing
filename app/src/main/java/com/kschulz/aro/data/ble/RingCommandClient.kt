package com.kschulz.aro.data.ble

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Concrete [RingCommand] over [RingBleTransport]. Encodes requests with the codec, routes
 * every decoded response to all waiters registered for that cmd, and exposes the always-on
 * real-time values (0x1E heart rate, 0x03 battery, 0x69 live measurement packets) as Flows.
 */
@Singleton
class RingCommandClient @Inject constructor(
    private val transport: RingBleTransport,
    private val codec: RingProtocolCodec,
) : RingCommand {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val waiters = HashMap<Int, MutableList<Channel<ParsedFrame>>>()

    private val _realTimeHeartRate = MutableStateFlow(0)
    val realTimeHeartRate: StateFlow<Int> = _realTimeHeartRate.asStateFlow()

    fun clearRealTimeHeartRate() {
        _realTimeHeartRate.value = 0
    }

    private val _batteryLevel = MutableStateFlow(-1)
    val batteryLevel: StateFlow<Int> = _batteryLevel.asStateFlow()

    private val _liveMeasurements = MutableSharedFlow<RingPayloads.LiveMeasurementPacket>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val liveMeasurements: SharedFlow<RingPayloads.LiveMeasurementPacket> = _liveMeasurements.asSharedFlow()

    private val _liveTemperatures = MutableSharedFlow<JRingProtocol.TemperatureReading>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val liveTemperatures: SharedFlow<JRingProtocol.TemperatureReading> = _liveTemperatures.asSharedFlow()

    /**
     * Autonomous ring-to-app refresh notifications (`0x73` `CMD_DEVICE_NOTIFY`):
     * `0x01` = HR updated, `0x02` = BP updated, `0x03` = SpO2 updated, `0x04` = Steps updated.
     */
    private val _deviceNotifications = MutableSharedFlow<Int>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val deviceNotifications: SharedFlow<Int> = _deviceNotifications.asSharedFlow()

    override val connectionState: StateFlow<ConnectionState>
        get() = transport.connectionState

    override val isConnected: Boolean
        get() = transport.isConnected

    override val activeProtocol: RingProtocol
        get() = transport.activeProtocol.value

    val activeProtocolFlow: StateFlow<RingProtocol>
        get() = transport.activeProtocol

    private val _featureSupport = MutableStateFlow(RingFeatureSupport.defaultsFor(transport.activeProtocol.value))
    val featureSupport: StateFlow<RingFeatureSupport> = _featureSupport.asStateFlow()

    private val _wearingState = MutableStateFlow<Boolean?>(null)
    val wearingState: StateFlow<Boolean?> = _wearingState.asStateFlow()

    private val _samsungHealthPackets = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val samsungHealthPackets: SharedFlow<ByteArray> = _samsungHealthPackets.asSharedFlow()

    private val _luckHealthPackets = MutableSharedFlow<LuckRingProtocol.K6Packet>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val luckHealthPackets: SharedFlow<LuckRingProtocol.K6Packet> = _luckHealthPackets.asSharedFlow()

    private val luckReassembler = LuckRingProtocol.PacketReassembler()

    private var largeDataBuffer: ByteArray? = null
    private var largeDataExpectedLen: Int = 0

    init {
        scope.launch {
            transport.activeProtocol.collect { proto ->
                _featureSupport.value = RingFeatureSupport.defaultsFor(proto)
            }
        }
        scope.launch {
            transport.standardHeartRateNotifies.collect { raw ->
                val offFinger = SamsungRingProtocol.isStandardHrOffFinger(raw)
                val bpm = SamsungRingProtocol.parseStandardHeartRateMeasurement(raw) ?: return@collect
                if (offFinger) {
                    _wearingState.value = false
                    _realTimeHeartRate.value = 0
                } else if (bpm in 30..240) {
                    _wearingState.value = true
                    _realTimeHeartRate.value = bpm
                    _liveMeasurements.tryEmit(
                        RingPayloads.LiveMeasurementPacket(
                            type = 0, // matches both HR and calibrated PPG BP live measurements
                            errCode = 0,
                            value = bpm,
                        ),
                    )
                }
            }
        }
        scope.launch {
            transport.notifies.collect { raw ->
                if (activeProtocol == RingProtocol.JRING) {
                    if (raw.isEmpty()) return@collect
                    val parsed = ParsedFrame(
                        cmd = raw[0].toInt() and 0xFF,
                        error = false,
                        payload = if (raw.size > 1) raw.copyOfRange(1, raw.size) else ByteArray(0),
                    )
                    AroDbg.d("jring rx cmd=0x${parsed.cmd.toString(16)} ${AroDbg.hex(raw)}")
                    routeJRing(parsed)
                    return@collect
                }
                if (activeProtocol == RingProtocol.SAMSUNG) {
                    if (raw.isEmpty()) return@collect
                    AroDbg.d("samsung rx ${raw.size}B ${AroDbg.hex(raw)}")
                    routeSamsung(raw)
                    return@collect
                }
                if (activeProtocol == RingProtocol.LUCK_RING) {
                    if (raw.isEmpty()) return@collect
                    val packets = luckReassembler.onChunk(raw)
                    for (pkt in packets) {
                        AroDbg.d(
                            "luck rx cmd=${pkt.cmd} dataType=${pkt.dataType} (0x${pkt.dataType.toString(16)}) " +
                                "n=${pkt.n} devType=0x${pkt.devType.toString(16)} len=${pkt.payload.size}B ${AroDbg.hex(pkt.payload)}",
                        )
                        if (pkt.cmd != LuckRingProtocol.CMD_TYPE_ACK &&
                            pkt.dataType != LuckRingProtocol.DATA_TYPE_MOTION_DATA
                        ) {
                            val ack = LuckRingProtocol.buildAckFrame(pkt.dataType, pkt.n, pkt.devType)
                            scope.launch { transport.write(ack) }
                        }
                        routeLuckRing(pkt)
                    }
                    return@collect
                }
                val fullFrame = reassembleIfLargeData(raw) ?: return@collect
                val parsed = codec.decode(fullFrame)
                if (parsed == null) {
                    AroDbg.d("decode FAILED ${fullFrame.size}B ${AroDbg.hex(fullFrame)}")
                    return@collect
                }
                AroDbg.d("decode ok $parsed")
                route(parsed)
            }
        }
        scope.launch {
            transport.connectionState.collect { state ->
                if (state != ConnectionState.CONNECTED) {
                    _realTimeHeartRate.value = 0
                    _wearingState.value = null
                    largeDataBuffer = null
                    largeDataExpectedLen = 0
                    luckReassembler.reset()
                    if (state == ConnectionState.DISCONNECTED) {
                        _batteryLevel.value = -1
                    }
                    cancelAllWaiters()
                }
            }
        }
    }

    /**
     * Reassembles multi-chunk `0xBC` big-data packets (`LargeDataParser.smali` lines 99-196),
     * or returns 16-byte command frames directly.
     */
    private fun reassembleIfLargeData(raw: ByteArray): ByteArray? {
        if (raw.size >= RingProtocolCodec.HEADER_LEN &&
            raw[0] == RingProtocolCodec.LARGE_DATA_SYNC_BYTE &&
            largeDataBuffer == null
        ) {
            val len = (raw[2].toInt() and 0xFF) or ((raw[3].toInt() and 0xFF) shl 8)
            return if (raw.size - RingProtocolCodec.HEADER_LEN >= len) {
                raw
            } else {
                largeDataBuffer = raw
                largeDataExpectedLen = len
                null
            }
        }
        val existing = largeDataBuffer
        if (existing != null && raw.size != RingProtocolCodec.CMD_FRAME_LEN) {
            val combined = existing + raw
            return if (combined.size - RingProtocolCodec.HEADER_LEN >= largeDataExpectedLen) {
                largeDataBuffer = null
                largeDataExpectedLen = 0
                combined
            } else {
                largeDataBuffer = combined
                null
            }
        }
        return raw
    }

    private fun encodeFrame(cmd: Int, payload: ByteArray?): Frame = when (activeProtocol) {
        RingProtocol.JRING -> JRingProtocol.buildFrame(cmd, payload)
        RingProtocol.SAMSUNG -> SamsungRingProtocol.buildFrameFromCommandKey(cmd, payload)
        RingProtocol.LUCK_RING -> LuckRingProtocol.buildFrame(cmd, payload, devType = luckReassembler.lastSeenDevType)
        RingProtocol.OUDMON -> codec.encode(cmd, payload)
    }

    private suspend fun writeProtocolFrame(frame: Frame): Boolean {
        if (activeProtocol == RingProtocol.LUCK_RING && frame.bytes.size > LuckRingProtocol.FRAME_LEN) {
            var offset = 0
            while (offset < frame.bytes.size) {
                val end = minOf(offset + LuckRingProtocol.FRAME_LEN, frame.bytes.size)
                if (!transport.write(Frame(frame.bytes.copyOfRange(offset, end)))) return false
                offset = end
            }
            return true
        }
        return transport.write(frame)
    }

    /** Refresh battery level for any supported protocol (0x03 on Oudmon/LuckRing, 0x2A19 on JRing, CH11 0x03 on Samsung). */
    suspend fun refreshBattery(): Int? {
        if (!transport.isConnected) return null
        return when (activeProtocol) {
            RingProtocol.JRING -> {
                val pct = transport.readStandardBatteryLevel()
                if (pct != null) _batteryLevel.value = pct
                pct
            }
            RingProtocol.SAMSUNG -> {
                transport.write(SamsungRingProtocol.buildBatterySyncFrame())
                _batteryLevel.value.takeIf { it in 0..100 }
            }
            RingProtocol.LUCK_RING -> {
                val stdPct = transport.readStandardBatteryLevel()
                if (stdPct != null) {
                    _batteryLevel.value = stdPct
                    return stdPct
                }
                _batteryLevel.value.takeIf { it in 0..100 }?.let { return it }
                request(LuckRingProtocol.DATA_TYPE_BATTERY_INFO, timeoutMs = 800L)
                _batteryLevel.value.takeIf { it in 0..100 }
            }
            RingProtocol.OUDMON -> {
                request(Opcodes.GET_DEVICE_ELECTRICITY_VALUE)
                _batteryLevel.value.takeIf { it in 0..100 }
            }
        }
    }

    /** Write a command frame without waiting for a correlated response packet. */
    suspend fun send(cmd: Int, payload: ByteArray? = null, timeoutMs: Long = 5_000L): Boolean {
        if (!transport.isConnected) return false
        AroDbg.d("send 0x${cmd.toString(16)} payload=${payload?.size ?: 0}B protocol=$activeProtocol")
        return withTimeoutOrNull(timeoutMs) {
            writeProtocolFrame(encodeFrame(cmd, payload))
        } == true
    }

    override suspend fun request(cmd: Int, payload: ByteArray?, timeoutMs: Long): ParsedFrame? {
        if (!transport.isConnected) {
            AroDbg.d("request 0x${cmd.toString(16)} skipped: not connected")
            return null
        }
        AroDbg.d("request 0x${cmd.toString(16)} payload=${payload?.size ?: 0}B timeout=${timeoutMs}ms")
        val channel = register(cmd)
        try {
            val writeTimeoutMs = maxOf(timeoutMs, 5_000L)
            val written = withTimeoutOrNull(writeTimeoutMs) { writeProtocolFrame(encodeFrame(cmd, payload)) } ?: return null
            if (!written) {
                AroDbg.d("request 0x${cmd.toString(16)} write failed")
                return null
            }
            val rsp = withTimeoutOrNull(timeoutMs) {
                runCatching { channel.receive() }.getOrNull()
            }
            if (rsp == null) AroDbg.d("request 0x${cmd.toString(16)} TIMEOUT or disconnected")
            return rsp
        } finally {
            unregister(cmd, channel)
            channel.close()
        }
    }

    override suspend fun collectUntil(
        cmd: Int,
        payload: ByteArray?,
        shouldStop: (ParsedFrame) -> Boolean,
        maxPackets: Int,
        timeoutMs: Long,
    ): List<ParsedFrame> {
        if (!transport.isConnected) return emptyList()
        AroDbg.d("collectUntil 0x${cmd.toString(16)} max=$maxPackets timeout=${timeoutMs}ms")
        val channel = register(cmd)
        val out = mutableListOf<ParsedFrame>()
        try {
            val writeTimeoutMs = maxOf(timeoutMs, 5_000L)
            val written = withTimeoutOrNull(writeTimeoutMs) { writeProtocolFrame(encodeFrame(cmd, payload)) } ?: return emptyList()
            if (!written) return emptyList()
            while (out.size < maxPackets) {
                val next = withTimeoutOrNull(timeoutMs) {
                    runCatching { channel.receive() }.getOrNull()
                }
                if (next == null) {
                    AroDbg.d("collectUntil 0x${cmd.toString(16)} TIMEOUT/closed after ${out.size} packets")
                    break
                }
                if (activeProtocol == RingProtocol.LUCK_RING && next.error) {
                    break
                }
                out.add(next)
                if (shouldStop(next)) break
            }
        } finally {
            unregister(cmd, channel)
            channel.close()
        }
        AroDbg.d("collectUntil 0x${cmd.toString(16)} collected ${out.size}")
        return out
    }

    private fun register(cmd: Int): Channel<ParsedFrame> {
        val channel = Channel<ParsedFrame>(Channel.UNLIMITED)
        synchronized(lock) {
            waiters.getOrPut(cmd) { mutableListOf() }.add(channel)
        }
        return channel
    }

    private fun unregister(cmd: Int, channel: Channel<ParsedFrame>) {
        synchronized(lock) { waiters[cmd]?.remove(channel) }
    }

    private fun cancelAllWaiters() {
        val toClose = synchronized(lock) {
            val all = waiters.values.flatten()
            waiters.clear()
            all
        }
        for (channel in toClose) {
            channel.close()
        }
    }

    private fun routeJRing(parsed: ParsedFrame) {
        when (parsed.cmd) {
            JRingProtocol.CMD_LIVE_PULSE -> {
                JRingProtocol.parseLivePulse(parsed.payload)?.let { bpm ->
                    _realTimeHeartRate.value = bpm
                    _liveMeasurements.tryEmit(
                        RingPayloads.LiveMeasurementPacket(
                            type = 0, // matches any active measurement collector
                            errCode = 0,
                            value = bpm,
                        ),
                    )
                }
            }

            JRingProtocol.CMD_TEMP_RESULT -> {
                JRingProtocol.parseTemperatureResult(parsed.payload)?.let { temp ->
                    _liveTemperatures.tryEmit(temp)
                }
            }
        }
        val list = synchronized(lock) { waiters[parsed.cmd]?.toList() } ?: return
        for (channel in list) channel.trySend(parsed)
    }

    private fun routeLuckRing(pkt: LuckRingProtocol.K6Packet) {
        if (pkt.cmd == LuckRingProtocol.CMD_TYPE_ACK) {
            val ackCode = pkt.payload.firstOrNull()?.toInt()?.and(0xFF) ?: 0
            val ackFrame = ParsedFrame(
                cmd = pkt.dataType,
                error = ackCode != LuckRingProtocol.ACK_TYPE_SUCCESS,
                payload = pkt.payload,
            )
            val ackWaiters = synchronized(lock) { waiters[pkt.dataType]?.toList() }.orEmpty()
            for (channel in ackWaiters) channel.trySend(ackFrame)
            return
        }

        if (pkt.dataType == LuckRingProtocol.DATA_TYPE_HR_CONTROL && pkt.payload.isNotEmpty()) {
            val controlState = pkt.payload[0].toInt() and 0x0F
            if (controlState == 0) {
                // Ring reported off-finger / hands-off abort during optical measurement
                _wearingState.value = false
                _liveMeasurements.tryEmit(
                    RingPayloads.LiveMeasurementPacket(
                        type = 0,
                        errCode = 1,
                        value = 0,
                    ),
                )
            }
            return
        }

        val nowMs = System.currentTimeMillis()
        val todayDay = nowMs / 86_400_000L
        val batch = LuckRingProtocol.parsePacket(
            profileId = 0L,
            todayEpochDay = todayDay,
            nowEpochMs = nowMs,
            dataType = pkt.dataType,
            payload = pkt.payload,
        )
        batch.battery?.let { bat ->
            _batteryLevel.value = bat.level
        }
        batch.livePulse?.takeIf { it in 30..240 }?.let { bpm ->
            _wearingState.value = true
            _realTimeHeartRate.value = bpm
            _liveMeasurements.tryEmit(
                RingPayloads.LiveMeasurementPacket(
                    type = 0, // matches both HR and calibrated PPG BP live measurements
                    errCode = 0,
                    value = bpm,
                ),
            )
        }
        if (batch.liveSbp != null && batch.liveDbp != null && batch.liveSbp > 0 && batch.liveDbp > 0) {
            _wearingState.value = true
            _liveMeasurements.tryEmit(
                RingPayloads.LiveMeasurementPacket(
                    type = RingPayloads.MEASURE_TYPE_BLOOD_PRESSURE,
                    errCode = 0,
                    value = batch.livePulse ?: _realTimeHeartRate.value,
                    sbp = batch.liveSbp,
                    dbp = batch.liveDbp,
                ),
            )
        }
        batch.liveSpo2?.takeIf { it in 50..100 }?.let { spo2 ->
            _wearingState.value = true
            _liveMeasurements.tryEmit(
                RingPayloads.LiveMeasurementPacket(
                    type = RingPayloads.MEASURE_TYPE_SPO2,
                    errCode = 0,
                    value = spo2,
                ),
            )
        }
        batch.liveTempCelsius?.let { celsius ->
            _liveTemperatures.tryEmit(
                JRingProtocol.TemperatureReading(
                    surfaceCelsius = celsius.toDouble(),
                    bodyCelsius = celsius.toDouble(),
                ),
            )
        }
        _luckHealthPackets.tryEmit(pkt)

        val outerParsed = ParsedFrame(cmd = pkt.dataType, error = false, payload = pkt.payload)
        val outerWaiters = synchronized(lock) { waiters[pkt.dataType]?.toList() }.orEmpty()
        for (channel in outerWaiters) channel.trySend(outerParsed)

        if (pkt.dataType == LuckRingProtocol.DATA_TYPE_DEV_SYNC ||
            pkt.dataType == LuckRingProtocol.DATA_TYPE_APP_SYNC
        ) {
            for ((innerType, innerData) in LuckRingProtocol.parseMixInfoProperties(pkt.payload)) {
                val innerParsed = ParsedFrame(cmd = innerType, error = false, payload = innerData)
                val innerWaiters = synchronized(lock) { waiters[innerType]?.toList() }.orEmpty()
                for (channel in innerWaiters) channel.trySend(innerParsed)
            }
        }
    }

    private fun routeSamsung(raw: ByteArray) {
        SamsungRingProtocol.parseBatteryInfo(raw)?.let { bat ->
            _batteryLevel.value = bat.level
        }
        SamsungRingProtocol.parseWearingState(raw)?.let { onFinger ->
            _wearingState.value = onFinger
            if (!onFinger) {
                _realTimeHeartRate.value = 0
                _liveMeasurements.tryEmit(
                    RingPayloads.LiveMeasurementPacket(
                        type = 0,
                        errCode = 1, // wearing error
                        value = 0,
                    ),
                )
            }
        }
        val pkt = SamsungRingProtocol.decodeSapPacket(raw) ?: return
        if (pkt.channel == SamsungRingProtocol.CHANNEL_SETTINGS &&
            pkt.msgId == SamsungRingProtocol.SETTINGS_MSG_RING_TEMPERATURE_INFO
        ) {
            val rawTemp = pkt.params[SamsungRingProtocol.PARAM_SKIN_TEMPERATURE]
                ?: pkt.params.values.firstOrNull()
            val celsius = rawTemp?.let { SamsungRingProtocol.normalizeTemperatureCelsius(it) }
            if (celsius != null) {
                _liveTemperatures.tryEmit(
                    JRingProtocol.TemperatureReading(surfaceCelsius = celsius, bodyCelsius = celsius),
                )
            }
        } else if (pkt.channel == SamsungRingProtocol.CHANNEL_HEALTH) {
            _samsungHealthPackets.tryEmit(raw)
            val hr = pkt.params[SamsungRingProtocol.PARAM_HR_ACTUAL]?.toInt()
                ?: pkt.params[SamsungRingProtocol.PARAM_SPO2_CONCURRENT_HR]?.toInt()
            if (hr != null && hr in 30..240) {
                _realTimeHeartRate.value = hr
                _liveMeasurements.tryEmit(
                    RingPayloads.LiveMeasurementPacket(
                        type = 0, // matches both HR and calibrated PPG BP live measurements
                        errCode = 0,
                        value = hr,
                    ),
                )
            }
            val spo2 = pkt.params[SamsungRingProtocol.PARAM_SPO2_PERCENT]?.toInt()
            if (spo2 != null && spo2 in 50..100) {
                _liveMeasurements.tryEmit(
                    RingPayloads.LiveMeasurementPacket(
                        type = RingPayloads.MEASURE_TYPE_SPO2,
                        errCode = 0,
                        value = spo2,
                    ),
                )
            }
            val rawTemp = pkt.params[SamsungRingProtocol.PARAM_SKIN_TEMPERATURE]
            val celsius = rawTemp?.let { SamsungRingProtocol.normalizeTemperatureCelsius(it) }
            if (celsius != null) {
                _liveTemperatures.tryEmit(
                    JRingProtocol.TemperatureReading(surfaceCelsius = celsius, bodyCelsius = celsius),
                )
            }
        }

        val key = SamsungRingProtocol.commandKey(pkt.channel, pkt.msgId)
        val parsed = ParsedFrame(cmd = key, error = false, payload = raw)
        val keysToNotify = if (
            pkt.channel == SamsungRingProtocol.CHANNEL_SETTINGS &&
            pkt.msgId == SamsungRingProtocol.SETTINGS_MSG_BATTERY_INFO
        ) {
            listOf(
                key,
                SamsungRingProtocol.commandKey(
                    SamsungRingProtocol.CHANNEL_SETTINGS,
                    SamsungRingProtocol.SETTINGS_MSG_SEND_BATTERY_SYNC,
                ),
            )
        } else {
            listOf(key)
        }
        for (k in keysToNotify) {
            val list = synchronized(lock) { waiters[k]?.toList() } ?: continue
            for (channel in list) channel.trySend(parsed)
        }
    }

    private fun route(parsed: ParsedFrame) {
        when (parsed.cmd) {
            Opcodes.SET_DEVICE_TIME -> {
                if (!parsed.error && parsed.payload.size >= 4) {
                    val support = RingFeatureSupport.fromOudmonSetTimePayload(parsed.payload)
                    _featureSupport.value = support
                    AroDbg.d(
                        "oudmon capabilities: temp=${support.temperature} spo2=${support.spo2} bp=${support.bloodPressure}",
                    )
                }
            }

            Opcodes.REAL_TIME_HEART_RATE ->
                _realTimeHeartRate.value = parsed.payload.getOrNull(0)?.toInt()?.and(0xFF) ?: 0

            Opcodes.GET_DEVICE_ELECTRICITY_VALUE ->
                _batteryLevel.value = parseBattery(parsed.payload)

            Opcodes.START_HEART_RATE -> {
                RingPayloads.parseLiveMeasurementPacket(parsed.payload)?.let { pkt ->
                    if (pkt.errCode == 0 && pkt.value > 0) {
                        _realTimeHeartRate.value = pkt.value
                    }
                    _liveMeasurements.tryEmit(pkt)
                }
            }

            Opcodes.DEVICE_NOTIFY -> {
                parsed.payload.getOrNull(0)?.toInt()?.and(0xFF)?.let { dataType ->
                    _deviceNotifications.tryEmit(dataType)
                }
            }
        }
        val list = synchronized(lock) { waiters[parsed.cmd]?.toList() } ?: return
        for (channel in list) channel.trySend(parsed)
    }

    /**
     * `0x03` (`BatteryRsp.smali` line 26): battery percentage is always `payload[0] & 0xFF` (`0..100`).
     */
    private fun parseBattery(payload: ByteArray): Int =
        if (payload.isNotEmpty()) (payload[0].toInt() and 0xFF).coerceIn(0, 100) else -1
}
