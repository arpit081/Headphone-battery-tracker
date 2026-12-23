package com.arpit.headphonebatterytracker.opo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.arpit.headphonebatterytracker.link.DeviceLink
import com.arpit.headphonebatterytracker.link.LinkBattery
import com.arpit.headphonebatterytracker.link.LinkKind
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.link.NcMode
import com.arpit.headphonebatterytracker.sony.toHex
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * One connection to realme / OPPO / OnePlus earbuds over the control protocol the three brands share
 * (written from the publicly documented protocol: earshot, MIT; Gadgetbridge used as a cross-check).
 *
 * Frame: `AA <length, LEB128> 00 00 <command LE16> <seq> <payload length LE16> <payload>`; replies set
 * bit 15 of the command; pushed updates arrive as command 0x0204 with a type byte first.
 * Battery: 0x0106 → [status, count, (slot, level | charging<<7)…], slot 1 = left, 2 = right, 3 = case.
 * Noise control: 0x010C [01 01] → [status, 01, (01), value]; the value codes depend on the model, see [OpoModeCodes].
 */
@SuppressLint("MissingPermission") // Only started after BLUETOOTH_CONNECT is granted.
internal class OpoLink(
    private val context: Context,
    override val address: String,
    private val updateState: ((LinkState) -> LinkState) -> Unit,
    private val log: (String) -> Unit,
    private val onFailed: () -> Unit,
) : Thread("opo-link-$address"), DeviceLink {

    override val kind: LinkKind get() = LinkKind.OPO
    override val running: Boolean get() = isAlive
    override val canSetMode: Boolean get() = ready && ncAnswered

    @Volatile private var closed = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: OutputStream? = null
    private val writeLock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var seq = 0
    @Volatile private var ready = false
    @Volatile private var ncAnswered = false
    @Volatile private var codes = OpoModeCodes.REALME

    override fun run() {
        updateState {
            LinkState(address = address, kind = LinkKind.OPO, status = LinkState.Status.CONNECTING, message = "Connecting to earbuds…")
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
        codes = OpoModeCodes.forName(device.name)
        log("Mode codes: ${codes.name.lowercase()}")
        val s = open(device)
        if (s == null) {
            fail("Could not open the control channel. If realme Link / HeyMelody is open, close it and try again.")
            return
        }
        log("Control channel open")
        socket = s
        try {
            output = s.outputStream
            updateState { it.copy(status = LinkState.Status.CONNECTED, message = "Connected, waiting for reply…") }
            send(CMD_SUBSCRIBE, byteArrayOf(0x09, 0x01, 0x02, 0x03, 0x05, 0x06)) // push battery, wear, ANC…
            send(CMD_FIRMWARE, ByteArray(0))
            requestStatus(force = true)
            schedule(READY_TIMEOUT_MS) {
                if (!ready && !closed) fail("Earbuds did not answer the control protocol").also { close() }
            }
            schedule(NC_TIMEOUT_MS) {
                if (ready && !ncAnswered && !closed) {
                    log("No noise-control reply; this model has none")
                    updateState { it.copy(hasNoiseControl = false, message = "Live battery (this model has no noise control)") }
                }
            }
            try {
                scheduler.scheduleWithFixedDelay(Runnable { requestStatus() }, POLL_MS, POLL_MS, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
            }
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

    /** Service lookup first; realme models sometimes lack the record, so fall back to their fixed channel. */
    private fun open(device: BluetoothDevice): BluetoothSocket? {
        try {
            log("Opening control channel (service lookup)…")
            return device.createRfcommSocketToServiceRecord(SERVICE_UUID).also { it.connect() }
        } catch (e: IOException) {
            log("Service lookup failed: ${e.message}")
        }
        if (closed) return null
        return try {
            log("Trying channel $FALLBACK_CHANNEL…")
            val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            (method.invoke(device, FALLBACK_CHANNEL) as BluetoothSocket).also { it.connect() }
        } catch (e: Exception) {
            log("Channel $FALLBACK_CHANNEL failed: ${e.message}")
            null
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

    override fun requestStatus() = requestStatus(force = false)

    /** 0x0404 [01 01 value]; [level] is one of [ANC_STRENGTHS]. */
    override fun setNoiseControl(mode: NcMode, level: Int?) {
        if (!canSetMode) return
        val strength = level?.takeIf { it in ANC_STRENGTHS } ?: lastAncStrength
        if (mode == NcMode.NOISE_CANCELLING) lastAncStrength = strength
        val value = codes.encode(mode, strength)
        log("Set mode ${mode.name.lowercase()} (${String.format("%02x", value)})")
        send(CMD_NC_SET, byteArrayOf(0x01, 0x01, value.toByte()))
        schedule(SET_CONFIRM_MS) { if (!closed) send(CMD_NC, byteArrayOf(0x01, 0x01)) }
    }

    @Volatile private var lastAncStrength: Int? = null

    private fun requestStatus(force: Boolean) {
        if (!ready && !force) return
        send(CMD_BATTERY, ByteArray(0))
        if (!ncAnswered || force) send(CMD_NC, byteArrayOf(0x01, 0x01))
    }

    // ---- sending ----

    private fun send(command: Int, payload: ByteArray) {
        val body = ByteArrayOutputStream()
        body.write(0x00)
        body.write(0x00)
        body.write(command and 0xFF)
        body.write((command shr 8) and 0xFF)
        body.write(seq and 0xFF)
        seq++
        body.write(payload.size and 0xFF)
        body.write((payload.size shr 8) and 0xFF)
        body.write(payload)
        val bodyBytes = body.toByteArray()
        val frame = ByteArrayOutputStream()
        frame.write(PREAMBLE)
        var n = bodyBytes.size
        do {
            var b = n and 0x7F
            n = n shr 7
            if (n != 0) b = b or 0x80
            frame.write(b)
        } while (n != 0)
        frame.write(bodyBytes)
        val bytes = frame.toByteArray()
        try {
            synchronized(writeLock) {
                output?.write(bytes)
                output?.flush()
            }
            log("TX ${bytes.toHex()}")
        } catch (e: IOException) {
            log("Write failed: ${e.message}")
        }
    }

    // ---- receiving ----

    private fun readLoop(input: InputStream) {
        while (!closed) {
            // Resync on the preamble.
            var b = input.read()
            if (b < 0) throw IOException("stream closed")
            if (b != PREAMBLE) continue
            // LEB128 length
            var length = 0
            var shift = 0
            do {
                b = input.read()
                if (b < 0) throw IOException("stream closed")
                length = length or ((b and 0x7F) shl shift)
                shift += 7
            } while ((b and 0x80) != 0 && shift <= 28)
            if (length < 7 || length > MAX_FRAME) {
                log("Bad frame length $length")
                continue
            }
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(body, got, length - got)
                if (n < 0) throw IOException("stream closed")
                got += n
            }
            val command = (body[2].toInt() and 0xFF) or ((body[3].toInt() and 0xFF) shl 8)
            val payload = body.copyOfRange(7, body.size) // frame length is authoritative, not the payload field
            // Push 0x06 lists the names and addresses of the owner's other devices; users share this log.
            val private = command == CMD_PUSH && payload.firstOrNull()?.toInt() == 0x06
            log("RX ${String.format("%04x", command)} ${if (private) "06 (other devices, hidden)" else payload.toHex()}")
            try {
                handle(command, payload)
            } catch (e: Exception) {
                log("Could not read message: ${e.message}")
            }
        }
    }

    private fun handle(command: Int, p: ByteArray) {
        when (command) {
            CMD_BATTERY or REPLY -> if (p.isNotEmpty() && p[0].toInt() == 0) parseBattery(p, 2)
            CMD_NC or REPLY -> if (p.isNotEmpty() && p[0].toInt() == 0) parseNoiseControl(p)
            CMD_NC_SET or REPLY -> log(if (p.firstOrNull()?.toInt() == 0) "Mode change accepted" else "Mode change refused (status ${p.firstOrNull()}); the buds may need to be in your ears")
            CMD_FIRMWARE or REPLY -> if (p.size > 2) parseFirmware(p)
            CMD_PUSH -> when (p.firstOrNull()?.toInt()) {
                0x01 -> parseBattery(p, 2)
                0x03 -> parseNoiseControl(p)
            }
        }
    }

    /** [status/type, count, (slot, level | charging<<7)…]; slot 0xFF or a case level of 0 means "unknown". */
    private fun parseBattery(p: ByteArray, from: Int) {
        var left: LinkBattery? = null
        var right: LinkBattery? = null
        var case: LinkBattery? = null
        var i = from
        while (i + 1 < p.size) {
            val slot = p[i].toInt() and 0xFF
            val raw = p[i + 1].toInt() and 0xFF
            val battery = LinkBattery(level = minOf(raw and 0x7F, 100), charging = (raw and 0x80) != 0)
            when (slot) {
                1 -> left = battery
                2 -> right = battery
                3 -> if (battery.level > 0 || battery.charging) case = battery
            }
            i += 2
        }
        if (left == null && right == null && case == null) return
        markReady()
        updateState { it.copy(left = left ?: it.left, right = right ?: it.right, case = case ?: it.case) }
    }

    /** [status/type, 0x01, (0x01), value], where the value is one byte or, on newer models, two (little-endian). */
    private fun parseNoiseControl(p: ByteArray) {
        if (p.size < 3 || p[1].toInt() != 0x01) return
        markReady()
        ncAnswered = true
        val value = if (p.size == 5) {
            (p[3].toInt() and 0xFF) or ((p[4].toInt() and 0xFF) shl 8)
        } else {
            p.last().toInt() and 0xFF
        }
        val decoded = codes.decode(value)
        if (decoded == null) {
            log("Unknown noise mode code ${String.format("%02x", value)}")
            updateState { it.copy(ncMode = null, ancStrength = null, modeUnreadable = true, hasNoiseControl = true, canSetMode = true) }
            return
        }
        val (mode, strength) = decoded
        if (strength != null) lastAncStrength = strength
        updateState {
            it.copy(
                ncMode = mode,
                ancStrength = strength,
                modeUnreadable = false,
                hasNoiseControl = true,
                canSetMode = true,
                message = "Live from earbuds",
            )
        }
    }

    /** ASCII "part,kind,value,…"; kind 2 is a firmware version. */
    private fun parseFirmware(p: ByteArray) {
        val text = String(p, 2, p.size - 2, Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
        val fields = text.split(",")
        var version: String? = null
        var i = 0
        while (i + 2 < fields.size) {
            if (fields[i + 1] == "2" && fields[i + 2].contains('.')) {
                version = fields[i + 2]
                break
            }
            i += 3
        }
        val fw = version ?: fields.firstOrNull { it.contains('.') } ?: return
        log("Firmware: $fw")
        updateState { it.copy(firmware = fw) }
    }

    private fun markReady() {
        if (ready) return
        ready = true
        updateState { it.copy(message = "Live from earbuds") }
    }

    // ---- helpers ----

    private fun fail(message: String) {
        log(message)
        updateState { it.copy(address = address, status = LinkState.Status.FAILED, message = message) }
        onFailed()
    }

    private fun schedule(delayMs: Long, block: () -> Unit) {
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
        }
    }

    companion object {
        /** Control-channel service shared by realme, OPPO and OnePlus earbuds. */
        val SERVICE_UUID: UUID = UUID.fromString("0000079a-d102-11e1-9b23-00025b00a5a5")
        private const val FALLBACK_CHANNEL = 15

        private const val PREAMBLE = 0xAA
        private const val REPLY = 0x8000
        private const val CMD_FIRMWARE = 0x0105
        private const val CMD_BATTERY = 0x0106
        private const val CMD_NC = 0x010C
        private const val CMD_NC_SET = 0x0404
        const val ANC_MILD = 0x04
        const val ANC_MODERATE = 0x10
        const val ANC_DEEP = 0x08
        const val ANC_ADAPTIVE = 0x20
        val ANC_STRENGTHS = listOf(ANC_MILD, ANC_MODERATE, ANC_DEEP, ANC_ADAPTIVE)
        private const val SET_CONFIRM_MS = 1_500L
        private const val CMD_PUSH = 0x0204
        private const val CMD_SUBSCRIBE = 0x0205
        private const val MAX_FRAME = 4096

        private const val READY_TIMEOUT_MS = 6_000L
        private const val NC_TIMEOUT_MS = 8_000L
        /** Safety poll only; the earbuds push battery and mode changes after the subscription. */
        private const val POLL_MS = 5 * 60_000L
    }
}
