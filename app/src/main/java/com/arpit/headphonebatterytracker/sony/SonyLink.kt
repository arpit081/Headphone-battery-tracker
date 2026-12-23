package com.arpit.headphonebatterytracker.sony

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.arpit.headphonebatterytracker.link.DeviceLink
import com.arpit.headphonebatterytracker.link.LinkBattery
import com.arpit.headphonebatterytracker.link.LinkKind
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.link.NcMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * One connection to a pair of Sony headphones over their Bluetooth Classic (RFCOMM) control channel.
 *
 * Runs on its own thread. After the handshake it asks the headphones which functions they support
 * and picks the battery and noise-control queries from that list, so any Sony model that speaks the
 * protocol (v1: WH-1000XM4 and older; v2: WH-1000XM5 and newer) works without per-model code.
 * The headphones also push updates when battery or mode change.
 */
@SuppressLint("MissingPermission") // Only started after BLUETOOTH_CONNECT is granted.
internal class SonyLink(
    private val context: Context,
    override val address: String,
    private val updateState: ((LinkState) -> LinkState) -> Unit,
    private val log: (String) -> Unit,
    private val onFailed: () -> Unit,
    /** The noise-control query that worked last time for this address, to skip probing. */
    private val rememberedNcQuery: Int?,
    private val rememberNcQuery: (Int) -> Unit,
) : Thread("sony-link-$address"), DeviceLink {

    override val kind: LinkKind get() = LinkKind.SONY
    override val running: Boolean get() = isAlive
    override val canSetMode: Boolean get() = ncReplied && if (protocol == 2) ncQuery in V2_NC_SETTABLE else ncQuery == V1_NC_QUERY_NC_ASM

    @Volatile private var closed = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: OutputStream? = null
    private val writeLock = Any()
    private val lock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    // Guarded by [lock]
    private val queue = ArrayDeque<ByteArray>()
    private var waitingForAck = false
    private var ackTimeout: ScheduledFuture<*>? = null
    private var sequence = 0

    @Volatile private var protocol: Int = 0 // 0 = unknown, 1 or 2
    private var initTries = 0
    @Volatile private var functions: Set<Int> = emptySet()
    @Volatile private var functionsKnown = false
    @Volatile private var batteryQueries: List<Int> = emptyList()
    @Volatile private var ncQuery: Int? = null
    @Volatile private var ncReplied = false
    @Volatile private var probing = false
    @Volatile private var polling = false

    override fun run() {
        updateState {
            LinkState(address = address, kind = LinkKind.SONY, status = LinkState.Status.CONNECTING, message = "Connecting to headphones…")
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            null
        }
        if (device == null) {
            fail("Bluetooth device not found")
            return
        }

        val known = device.uuids?.map { it.uuid }.orEmpty()
        val candidates = mutableListOf<UUID>()
        if (UUID_V2 in known) candidates += UUID_V2
        if (UUID_V1 in known) candidates += UUID_V1
        if (candidates.isEmpty()) candidates += listOf(UUID_V2, UUID_V1)

        var opened: BluetoothSocket? = null
        for (uuid in candidates) {
            if (closed) return
            try {
                log("Opening Sony channel ${label(uuid)}…")
                val s = device.createRfcommSocketToServiceRecord(uuid)
                s.connect()
                opened = s
                log("Sony channel ${label(uuid)} open")
                break
            } catch (e: IOException) {
                log("Sony channel ${label(uuid)} failed: ${e.message}")
            }
        }

        val s = opened
        if (s == null) {
            fail("Could not open the Sony channel. If Sony's app is open, close it and try again.")
            return
        }
        socket = s
        try {
            output = s.outputStream
            updateState { it.copy(status = LinkState.Status.CONNECTED, message = "Connected, waiting for reply…") }
            sendInit()
            readLoop(s.inputStream)
        } catch (e: IOException) {
            if (!closed) fail("Connection lost (${e.message})")
        } finally {
            scheduler.shutdownNow()
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }

    override fun close() {
        closed = true
        scheduler.shutdownNow()
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    /** Ask for battery and noise-control state (no-op until the handshake is done). */
    override fun requestStatus() {
        if (protocol == 0) return
        val batteryCmd = if (protocol == 2) V2_BATTERY_GET else V1_BATTERY_GET
        for (type in batteryQueries) enqueue(byteArrayOf(batteryCmd.toByte(), type.toByte()))
        ncQuery?.let { enqueue(byteArrayOf(CMD_NC_GET.toByte(), it.toByte())) }
    }

    /**
     * Writes the noise-control setting with the same layout the headphones used in their reply
     * (command 0x68 mirrors the 0x67 reply without the "change status" byte). The headphones then push
     * a 0x69 update, which refreshes the state. Ambient level is Sony's 1–20 scale.
     */
    override fun setNoiseControl(mode: NcMode, level: Int?) {
        val q = ncQuery ?: return
        if (!canSetMode) return
        val on = if (mode == NcMode.OFF) 0 else 1
        val ambient = if (mode == NcMode.AMBIENT) 1 else 0
        val lvl = (level ?: lastAmbientLevel ?: 20).coerceIn(1, 20)
        val voice = 0 // "focus on voice" off
        val payload: ByteArray? = if (protocol == 2) {
            when (q) {
                0x15, 0x17, 0x18 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, ambient.b, voice.b, lvl.b)
                0x16 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, ambient.b, 2, voice.b, lvl.b) // 2 = dual NC
                0x19 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, ambient.b, voice.b, lvl.b, 0, 0)
                0x13 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, (1 - ambient).b, voice.b, lvl.b)
                0x14 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, (if (ambient == 1) 0 else 2).b, voice.b, lvl.b)
                0x22 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, voice.b, lvl.b)
                0x21 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, voice.b, on.b)
                0x11 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, voice.b, ambient.b)
                0x01 -> byteArrayOf(CMD_NC_SET.b, q.b, 1, on.b, on.b)
                else -> null
            }
        } else {
            // v1: [68, 02, effect, nc type (2 = dual/single/off), nc value, asm type (1 = level), voice, level]
            val ncValue = if (ambient == 1) 0 else 2
            byteArrayOf(CMD_NC_SET.b, V1_NC_QUERY_NC_ASM.b, on.b, 2, ncValue.b, 1, voice.b, lvl.b)
        }
        if (payload == null) {
            log("Setting the mode isn't supported for query ${String.format("%02x", q)}")
            return
        }
        lastAmbientLevel = lvl
        log("Set mode ${mode.name.lowercase()}" + if (mode == NcMode.AMBIENT) " level $lvl" else "")
        enqueue(payload)
        // Ask for the state afterwards in case the headphones don't push it.
        schedule(SET_CONFIRM_MS) { if (!closed) enqueue(byteArrayOf(CMD_NC_GET.toByte(), q.toByte())) }
    }

    private val Int.b: Byte get() = toByte()
    @Volatile private var lastAmbientLevel: Int? = null

    // ---- sending ----

    private fun sendInit() {
        initTries++
        enqueue(byteArrayOf(CMD_INIT.toByte(), 0x00))
        schedule(INIT_RETRY_MS) {
            if (protocol == 0 && !closed) {
                if (initTries < 3) {
                    log("No init reply, retrying")
                    sendInit()
                } else {
                    fail("Headphones did not answer the Sony protocol")
                    close()
                }
            }
        }
    }

    private fun enqueue(payload: ByteArray) {
        synchronized(lock) {
            queue.addLast(payload)
            pump()
        }
    }

    /** Sends the next queued command if we're not waiting for an ACK. Call with [lock] held. */
    private fun pump() {
        if (waitingForAck) return
        val next = queue.removeFirstOrNull() ?: return
        waitingForAck = true
        send(SonyFrame.TYPE_COMMAND_1, sequence, next)
        ackTimeout = schedule(ACK_TIMEOUT_MS) {
            synchronized(lock) {
                if (waitingForAck) {
                    log("No ACK, moving on")
                    waitingForAck = false
                    pump()
                }
            }
        }
    }

    private fun onAck(ackSequence: Int) {
        synchronized(lock) {
            sequence = ackSequence
            waitingForAck = false
            ackTimeout?.cancel(false)
            pump()
        }
    }

    private fun send(type: Int, seq: Int, payload: ByteArray, quiet: Boolean = false) {
        val bytes = SonyFrame.encode(type, seq, payload)
        try {
            synchronized(writeLock) {
                output?.write(bytes)
                output?.flush()
            }
            if (!quiet) log("TX ${payload.toHex()}")
        } catch (e: IOException) {
            log("Write failed: ${e.message}")
        }
    }

    // ---- receiving ----

    private fun readLoop(input: InputStream) {
        val frame = ByteArrayOutputStream()
        var inFrame = false
        while (!closed) {
            val v = input.read()
            if (v < 0) throw IOException("stream closed")
            when {
                v == SonyFrame.START -> {
                    frame.reset()
                    inFrame = true
                }
                v == SonyFrame.END && inFrame -> {
                    inFrame = false
                    val raw = frame.toByteArray()
                    val message = SonyFrame.decode(raw)
                    if (message == null) log("RX bad frame ${raw.toHex()}") else onMessage(message)
                }
                inFrame -> frame.write(v)
            }
        }
    }

    private fun onMessage(message: SonyFrame.Message) {
        when (message.type) {
            SonyFrame.TYPE_ACK -> onAck(message.sequence)
            SonyFrame.TYPE_COMMAND_1, SonyFrame.TYPE_COMMAND_2 -> {
                log("RX ${message.payload.toHex()}")
                send(SonyFrame.TYPE_ACK, 1 - message.sequence, ByteArray(0), quiet = true)
                if (message.payload.isNotEmpty() && message.type == SonyFrame.TYPE_COMMAND_1) {
                    try {
                        handlePayload(message.payload)
                    } catch (e: Exception) {
                        log("Could not read message: ${e.message}")
                    }
                }
            }
            else -> log("RX unknown message type ${message.type}")
        }
    }

    private fun handlePayload(p: ByteArray) {
        val cmd = p[0].toInt() and 0xFF
        when {
            cmd == CMD_INIT_REPLY -> onInitReply(p)
            cmd == CMD_DEVICE_INFO_REPLY -> parseDeviceInfo(p)
            cmd == CMD_SUPPORT_REPLY -> parseSupportFunctions(p)
            protocol == 2 && (cmd == V2_BATTERY_REPLY || cmd == V2_BATTERY_NOTIFY) -> parseBattery(p)
            protocol == 1 && (cmd == V1_BATTERY_REPLY || cmd == V1_BATTERY_NOTIFY) -> parseBattery(p)
            cmd == CMD_NC_REPLY || cmd == CMD_NC_NOTIFY ->
                if (protocol == 2) parseNoiseControlV2(p) else parseNoiseControlV1(p)
        }
    }

    private fun onInitReply(p: ByteArray) {
        if (protocol != 0) return
        protocol = if (p.size >= 8) 2 else 1
        val name = if (protocol == 2) "v2" else "v1"
        updateState { it.copy(protocol = name, message = "Handshake done, reading capabilities…") }
        log("Protocol $name ready")
        // Who are you, and what can you do?
        enqueue(byteArrayOf(CMD_DEVICE_INFO_GET.toByte(), DEVICE_INFO_MODEL.toByte()))
        enqueue(byteArrayOf(CMD_DEVICE_INFO_GET.toByte(), DEVICE_INFO_FIRMWARE.toByte()))
        enqueue(byteArrayOf(CMD_SUPPORT_GET.toByte(), 0x00))
        // If the capability list never comes, fall back to the most common queries.
        schedule(CAPABILITY_TIMEOUT_MS) {
            if (!functionsKnown && !closed) {
                log("No capability list; using default queries")
                applyFunctions(emptySet())
            }
        }
    }

    /** [cmd, info type, length, bytes…] */
    private fun parseDeviceInfo(p: ByteArray) {
        if (p.size < 3) return
        val len = p[2].toInt() and 0xFF
        if (p.size < 3 + len) return
        val text = String(p, 3, len, Charsets.UTF_8).trim()
        when (p[1].toInt() and 0xFF) {
            DEVICE_INFO_MODEL -> {
                log("Model: $text")
                updateState { it.copy(modelName = text) }
            }
            DEVICE_INFO_FIRMWARE -> {
                log("Firmware: $text")
                updateState { it.copy(firmware = text) }
            }
        }
    }

    /** v2: [07, 00, count, (function, priority)×count]; v1: [07, 00, count, function×count] */
    private fun parseSupportFunctions(p: ByteArray) {
        if (functionsKnown || p.size < 3) return
        val count = p[2].toInt() and 0xFF
        val stride = if (protocol == 2) 2 else 1
        val set = mutableSetOf<Int>()
        var i = 3
        repeat(count) {
            if (i < p.size) set += p[i].toInt() and 0xFF
            i += stride
        }
        log("Functions (${set.size}): " + set.sorted().joinToString(" ") { String.format("%02x", it) })
        applyFunctions(set)
    }

    /** Picks the battery and noise-control queries from the advertised functions and starts polling. */
    private fun applyFunctions(set: Set<Int>) {
        if (functionsKnown) return
        functionsKnown = true
        functions = set
        updateState { it.copy(functions = set) }

        val battery = mutableListOf<Int>()
        val nc: Int?
        if (protocol == 2) {
            when {
                SonyCapabilities.V2_BATTERY in set -> battery += BATT_SINGLE
                SonyCapabilities.V2_BATTERY_THRESHOLD in set -> battery += BATT_SINGLE_THRESHOLD
            }
            when {
                SonyCapabilities.V2_BATTERY_LR in set -> battery += BATT_LR
                SonyCapabilities.V2_BATTERY_LR_THRESHOLD in set -> battery += BATT_LR_THRESHOLD
            }
            when {
                SonyCapabilities.V2_BATTERY_CASE in set -> battery += BATT_CASE
                SonyCapabilities.V2_BATTERY_CASE_THRESHOLD in set -> battery += BATT_CASE_THRESHOLD
            }
            val ncFunction = SonyCapabilities.V2_NC_PREFERENCE.firstOrNull { it in set }
            nc = ncFunction?.let { SonyCapabilities.V2_NC_FUNCTION_TO_QUERY[it] }
            if (battery.isEmpty() && set.isEmpty()) {
                // No list at all: try everything, the headphones ignore what they don't have.
                battery += listOf(BATT_SINGLE, BATT_LR, BATT_CASE)
            }
        } else {
            if (SonyCapabilities.V1_BATTERY in set) battery += BATT_SINGLE
            if (SonyCapabilities.V1_BATTERY_LR in set) battery += BATT_LR
            if (SonyCapabilities.V1_BATTERY_CASE in set) battery += BATT_CASE
            nc = when {
                SonyCapabilities.V1_NC_AND_ASM in set -> V1_NC_QUERY_NC_ASM
                SonyCapabilities.V1_ASM in set -> V1_NC_QUERY_ASM
                SonyCapabilities.V1_NC in set -> V1_NC_QUERY_NC
                else -> null
            }
            if (battery.isEmpty() && set.isEmpty()) battery += listOf(BATT_SINGLE, BATT_LR, BATT_CASE)
        }
        batteryQueries = battery
        ncQuery = rememberedNcQuery ?: nc ?: if (set.isEmpty()) (if (protocol == 2) 0x17 else V1_NC_QUERY_NC_ASM) else null
        if (rememberedNcQuery != null) log("Using remembered noise-control query ${String.format("%02x", rememberedNcQuery)}")

        log(
            "Queries: battery " + battery.joinToString { String.format("%02x", it) } +
                ", noise control " + (ncQuery?.let { String.format("%02x", it) } ?: "none"),
        )
        updateState {
            it.copy(
                hasNoiseControl = ncQuery != null,
                message = if (ncQuery == null) "Live battery (this model has no noise control)" else "Live from headphones",
            )
        }
        requestStatus()
        startPolling()
        // If the chosen noise-control query gets no answer (or none was chosen), try the known queries one by one.
        schedule(NC_REPLY_TIMEOUT_MS) { if (!ncReplied && !closed) probeNoiseControl(0) }
    }

    /** Sends the [index]-th fallback noise-control query and schedules the next if still unanswered. */
    private fun probeNoiseControl(index: Int) {
        val candidates = if (protocol == 2) V2_NC_FALLBACKS else V1_NC_FALLBACKS
        if (ncReplied || index >= candidates.size) {
            if (!ncReplied) {
                log("No noise-control reply to any known query; mode must be set by hand")
                ncQuery = null
                // Only a capability list without any noise-control function proves the model has none.
                val ncFunctions = if (protocol == 2) SonyCapabilities.V2_NC_FUNCTION_TO_QUERY.keys else SonyCapabilities.V1_NC_FUNCTIONS
                val mayHaveNc = functions.isEmpty() || functions.any { it in ncFunctions }
                updateState {
                    it.copy(
                        hasNoiseControl = mayHaveNc,
                        modeUnreadable = mayHaveNc,
                        message = if (mayHaveNc) "Live battery; mode not readable on this model" else "Live battery (this model has no noise control)",
                    )
                }
            }
            probing = false
            return
        }
        probing = true
        val q = candidates[index]
        if (index == 0) log("Probing noise-control queries" + (ncQuery?.let { " (${String.format("%02x", it)} unanswered)" } ?: ""))
        enqueue(byteArrayOf(CMD_NC_GET.toByte(), q.toByte()))
        schedule(NC_PROBE_STEP_MS) { if (!closed) probeNoiseControl(index + 1) }
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        try {
            scheduler.scheduleWithFixedDelay(Runnable { requestStatus() }, POLL_MS, POLL_MS, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
        }
    }

    /**
     * Battery reply. Single/case: [cmd, type, level, charging, …]. Left/right: [cmd, type, L, Lchg, R, Rchg, …].
     * Charging status 1 = charging, 3 = charged (still on the charger). Level 0 on an earbud means "not present".
     */
    private fun parseBattery(p: ByteArray) {
        if (p.size < 4) return
        val type = p[1].toInt() and 0xFF
        fun battery(levelAt: Int, chargingAt: Int): LinkBattery? {
            if (p.size <= chargingAt) return null
            val level = p[levelAt].toInt() and 0xFF
            val status = p[chargingAt].toInt() and 0xFF
            return if (level in 0..100) LinkBattery(level, status == 1 || status == 3) else null
        }
        when (type) {
            BATT_SINGLE, BATT_SINGLE_THRESHOLD -> battery(2, 3)?.let { b -> updateState { it.copy(single = b) } }
            BATT_LR, BATT_LR_THRESHOLD -> {
                val left = battery(2, 3)?.takeIf { it.level > 0 }
                val right = battery(4, 5)?.takeIf { it.level > 0 }
                updateState { it.copy(left = left ?: it.left, right = right ?: it.right) }
            }
            BATT_CASE, BATT_CASE_THRESHOLD -> battery(2, 3)?.let { b -> updateState { it.copy(case = b) } }
            else -> log("Battery type $type not used")
        }
    }

    /**
     * v2 noise-control reply: [cmd, query type, change status, total on/off, …]. The rest depends on the
     * query type (see SonyCapabilities). Total off = everything off (Normal).
     */
    private fun parseNoiseControlV2(p: ByteArray) {
        if (p.size < 4) return
        val type = p[1].toInt() and 0xFF
        if (!ncReplied || probing) {
            // First answer wins: from now on only this query type is used.
            ncReplied = true
            probing = false
            if (type != ncQuery) log("Noise control answered with type ${String.format("%02x", type)}; using it")
            ncQuery = type
            rememberNcQuery(type)
            updateState { it.copy(hasNoiseControl = true, message = "Live from headphones") }
        } else if (type != ncQuery) {
            log("Noise-control type ${String.format("%02x", type)} ignored (using ${String.format("%02x", ncQuery)})")
            return
        }
        fun at(i: Int): Int? = if (p.size > i) p[i].toInt() and 0xFF else null
        val total = at(3) ?: return
        val mode = when {
            total == 0 -> NcMode.OFF
            type == 0x01 -> NcMode.NOISE_CANCELLING
            type == 0x21 || type == 0x22 -> NcMode.AMBIENT
            type == 0x11 -> if (at(5) == 1) NcMode.AMBIENT else NcMode.NOISE_CANCELLING
            type == 0x12 || type == 0x14 -> if ((at(4) ?: 0) != 0) NcMode.NOISE_CANCELLING else NcMode.AMBIENT
            type == 0x13 -> if (at(4) == 1) NcMode.NOISE_CANCELLING else NcMode.AMBIENT
            // 0x15–0x19: byte 4 is the NC/ambient mode selector.
            else -> when (at(4)) {
                0 -> NcMode.NOISE_CANCELLING
                1 -> NcMode.AMBIENT
                else -> null
            }
        }
        if (mode == null) {
            log("Noise-control mode not understood")
            return
        }
        val level = when (type) {
            0x13, 0x14, 0x17, 0x18, 0x19 -> at(6)
            0x15 -> at(p.size - 1) // always the last byte
            0x16 -> at(7)
            0x22 -> at(5)
            else -> null
        }?.takeIf { it in 0..20 }
        if (level != null && level > 0) lastAmbientLevel = level
        updateState { it.copy(ncMode = mode, ambientLevel = level, canSetMode = canSetMode) }
    }

    /**
     * v1 noise-control reply for query 02: [cmd, 02, effect, nc setting type, nc value, asm type, asm id, asm level].
     * nc setting type 2 = dual/single/off (value 0 = off → ambient, 1 single, 2 dual); type 0 = on/off.
     */
    private fun parseNoiseControlV1(p: ByteArray) {
        if (p.size < 3) return
        val type = p[1].toInt() and 0xFF
        if (!ncReplied || probing) {
            ncReplied = true
            probing = false
            ncQuery = type
            rememberNcQuery(type)
            updateState { it.copy(hasNoiseControl = true, message = "Live from headphones") }
        }
        val effect = p[2].toInt() and 0xFF
        val mode = when {
            effect == 0 -> NcMode.OFF
            type == V1_NC_QUERY_ASM -> NcMode.AMBIENT
            type == V1_NC_QUERY_NC -> NcMode.NOISE_CANCELLING
            type == V1_NC_QUERY_NC_ASM && p.size >= 5 ->
                if ((p[4].toInt() and 0xFF) != 0) NcMode.NOISE_CANCELLING else NcMode.AMBIENT
            else -> null
        }
        if (mode == null) {
            log("Noise-control mode not understood")
            return
        }
        val level = when (type) {
            V1_NC_QUERY_NC_ASM -> if (p.size >= 8) p[7].toInt() and 0xFF else null
            V1_NC_QUERY_ASM -> if (p.size >= 6) p[5].toInt() and 0xFF else null
            else -> null
        }?.takeIf { it in 0..20 }
        if (level != null && level > 0) lastAmbientLevel = level
        updateState { it.copy(ncMode = mode, ambientLevel = level, canSetMode = canSetMode) }
    }

    // ---- helpers ----

    private fun fail(message: String) {
        log(message)
        updateState { it.copy(address = address, status = LinkState.Status.FAILED, message = message) }
        onFailed()
    }

    private fun schedule(delayMs: Long, block: () -> Unit): ScheduledFuture<*>? =
        try {
            scheduler.schedule(
                Runnable {
                    try {
                        block()
                    } catch (e: Exception) {
                        log("Error: ${e.message}")
                    }
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
            null
        }

    private fun label(uuid: UUID) = if (uuid == UUID_V2) "v2" else "v1"

    companion object {
        val UUID_V2: UUID = UUID.fromString("956C7B26-D49A-4BA8-B03F-B17D393CB6E2")
        val UUID_V1: UUID = UUID.fromString("96CC203E-5068-46AD-B32D-E316F5E069BA")

        // Shared by v1 and v2
        private const val CMD_INIT = 0x00
        private const val CMD_INIT_REPLY = 0x01
        private const val CMD_DEVICE_INFO_GET = 0x04
        private const val CMD_DEVICE_INFO_REPLY = 0x05
        private const val CMD_SUPPORT_GET = 0x06
        private const val CMD_SUPPORT_REPLY = 0x07
        private const val CMD_NC_GET = 0x66
        private const val CMD_NC_REPLY = 0x67
        private const val CMD_NC_SET = 0x68
        private const val CMD_NC_NOTIFY = 0x69
        private const val DEVICE_INFO_MODEL = 0x01
        private const val DEVICE_INFO_FIRMWARE = 0x02

        // Battery commands differ between versions; the type bytes are the same
        private const val V2_BATTERY_GET = 0x22
        private const val V2_BATTERY_REPLY = 0x23
        private const val V2_BATTERY_NOTIFY = 0x25
        private const val V1_BATTERY_GET = 0x10
        private const val V1_BATTERY_REPLY = 0x11
        private const val V1_BATTERY_NOTIFY = 0x13
        private const val BATT_SINGLE = 0x00
        private const val BATT_LR = 0x01
        private const val BATT_CASE = 0x02
        private const val BATT_SINGLE_THRESHOLD = 0x08
        private const val BATT_LR_THRESHOLD = 0x09
        private const val BATT_CASE_THRESHOLD = 0x0A

        private const val V1_NC_QUERY_NC = 0x01
        private const val V1_NC_QUERY_NC_ASM = 0x02
        private const val V1_NC_QUERY_ASM = 0x03

        /** Tried in order when the capability-chosen query gets no reply (richest layouts first). */
        private val V2_NC_FALLBACKS = listOf(0x17, 0x19, 0x16, 0x15, 0x18, 0x13, 0x14, 0x12, 0x11, 0x01, 0x22, 0x21)
        /** Query types whose write layout is known (0x12 is read-only: its layout isn't documented). */
        private val V2_NC_SETTABLE = setOf(0x01, 0x11, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x21, 0x22)
        private val V1_NC_FALLBACKS = listOf(0x02, 0x03, 0x01)

        private const val NC_REPLY_TIMEOUT_MS = 5_000L
        private const val SET_CONFIRM_MS = 1_500L
        private const val NC_PROBE_STEP_MS = 3_000L
        private const val INIT_RETRY_MS = 2_000L
        private const val ACK_TIMEOUT_MS = 2_000L
        private const val CAPABILITY_TIMEOUT_MS = 6_000L
        /** Safety poll only; the headphones push battery and mode changes on their own. */
        private const val POLL_MS = 5 * 60_000L
    }
}
