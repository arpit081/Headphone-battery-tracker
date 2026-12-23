package com.arpit.headphonebatterytracker.bose

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.arpit.headphonebatterytracker.link.DeviceLink
import com.arpit.headphonebatterytracker.link.LinkBattery
import com.arpit.headphonebatterytracker.link.LinkKind
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.link.NcMode
import com.arpit.headphonebatterytracker.sony.toHex
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * One connection to Bose headphones over their control channel (Bose's "BMAP" protocol over RFCOMM).
 *
 * Written from the publicly documented protocol (bosectl, MIT). Packets are
 * `[block, function, operator, length, payload…]`; the app only uses the read operator (GET = 1),
 * which the headphones answer without any authentication. Replies and pushed updates use STATUS (3).
 *
 * Mode detection tries, in order: AudioModes [31.3] (QC Ultra, QC45, NC 700 and other newer models),
 * ANR [1.6] (QC35 / QC35 II: off / high / wind / low), and the CNC slider [1.5] (0 = transparent).
 */
@SuppressLint("MissingPermission") // Only started after BLUETOOTH_CONNECT is granted.
internal class BoseLink(
    private val context: Context,
    override val address: String,
    private val updateState: ((LinkState) -> LinkState) -> Unit,
    private val log: (String) -> Unit,
    private val onFailed: () -> Unit,
) : Thread("bose-link-$address"), DeviceLink {

    override val kind: LinkKind get() = LinkKind.BOSE
    override val running: Boolean get() = isAlive
    override val canSetMode: Boolean get() = ready && (modeSource == 31 || modeSource == 1)

    @Volatile private var closed = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: OutputStream? = null
    private val writeLock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    @Volatile private var ready = false
    /** Which mode query this model answers: 0 = unknown yet, else the function block (31, 1 for ANR, or 5 for CNC). */
    @Volatile private var modeSource = 0
    @Volatile private var modeIndex: Int? = null
    @Volatile private var cnc: Pair<Int, Int>? = null // (steps, current)

    override fun run() {
        updateState {
            LinkState(address = address, kind = LinkKind.BOSE, status = LinkState.Status.CONNECTING, message = "Connecting to headphones…")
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
        val s = try {
            log("Opening Bose channel…")
            device.createRfcommSocketToServiceRecord(BMAP_UUID).also { it.connect() }
        } catch (e: IOException) {
            fail("Could not open the Bose channel (${e.message}). If the Bose app is open, close it and try again.")
            return
        }
        log("Bose channel open")
        socket = s
        try {
            output = s.outputStream
            updateState { it.copy(status = LinkState.Status.CONNECTED, message = "Connected, waiting for reply…") }
            // QC35 answers nothing until it has seen GET [0.1]; harmless on newer models.
            send(0, 1)
            send(0, 5) // firmware
            send(1, 2) // product name
            requestStatus(force = true)
            schedule(READY_TIMEOUT_MS) {
                if (!ready && !closed) fail("Headphones did not answer the Bose protocol").also { close() }
            }
            schedule(MODE_TIMEOUT_MS) {
                if (ready && modeSource == 0 && !closed) {
                    log("No reply to any mode query; mode must be set by hand")
                    updateState { it.copy(modeUnreadable = true, message = "Live battery; mode not readable on this model") }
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

    override fun close() {
        closed = true
        scheduler.shutdownNow()
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    override fun requestStatus() = requestStatus(force = false)

    /**
     * AudioModes models: START [31.3] with the mode index (0 Quiet, 1 Aware), no voice prompt.
     * QC35: SETGET [1.6] with the ANR level (0 off, 1 high); both work without Bose's cloud login.
     */
    override fun setNoiseControl(mode: NcMode, level: Int?) {
        if (!canSetMode) return
        when (modeSource) {
            31 -> {
                val index = when (mode) {
                    NcMode.NOISE_CANCELLING -> 0
                    NcMode.AMBIENT -> 1
                    NcMode.OFF -> {
                        log("This model has no 'off' mode; use Aware instead")
                        return
                    }
                }
                log("Set mode ${mode.name.lowercase()}")
                sendPacket(31, 3, OP_START, byteArrayOf(index.toByte(), 0))
            }
            1 -> {
                val anr = when (mode) {
                    NcMode.OFF -> 0
                    NcMode.NOISE_CANCELLING -> 1
                    NcMode.AMBIENT -> {
                        log("The QC35 has no ambient mode")
                        return
                    }
                }
                log("Set ANR $anr")
                sendPacket(1, 6, OP_SETGET, byteArrayOf(anr.toByte()))
            }
        }
        schedule(SET_CONFIRM_MS) { if (!closed) requestStatus() }
    }

    private fun requestStatus(force: Boolean) {
        if (!ready && !force) return
        send(2, 2) // battery
        when (modeSource) {
            0 -> {
                send(31, 3)
                send(1, 6)
                send(1, 5)
            }
            31 -> {
                send(31, 3)
                send(1, 5) // custom modes are judged by the NC slider
            }
            1 -> send(1, 6)
            5 -> send(1, 5)
        }
    }

    // ---- sending ----

    private fun send(block: Int, function: Int, payload: ByteArray = ByteArray(0)) =
        sendPacket(block, function, OP_GET, payload)

    private fun sendPacket(block: Int, function: Int, operator: Int, payload: ByteArray) {
        val packet = ByteArray(4 + payload.size)
        packet[0] = block.toByte()
        packet[1] = function.toByte()
        packet[2] = operator.toByte()
        packet[3] = payload.size.toByte()
        payload.copyInto(packet, 4)
        try {
            synchronized(writeLock) {
                output?.write(packet)
                output?.flush()
            }
            log("TX ${packet.toHex()}")
        } catch (e: IOException) {
            log("Write failed: ${e.message}")
        }
    }

    // ---- receiving ----

    private fun readLoop(input: InputStream) {
        val header = ByteArray(4)
        while (!closed) {
            readFully(input, header, 4)
            val block = header[0].toInt() and 0xFF
            val function = header[1].toInt() and 0xFF
            val op = header[2].toInt() and 0x0F
            val length = header[3].toInt() and 0xFF
            val payload = ByteArray(length)
            if (length > 0) readFully(input, payload, length)
            log("RX ${header.toHex()}${if (length > 0) " " + payload.toHex() else ""}")
            try {
                handle(block, function, op, payload)
            } catch (e: Exception) {
                log("Could not read message: ${e.message}")
            }
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, count: Int) {
        var got = 0
        while (got < count) {
            val n = input.read(buffer, got, count - got)
            if (n < 0) throw IOException("stream closed")
            got += n
        }
    }

    private fun handle(block: Int, function: Int, op: Int, p: ByteArray) {
        if (op == OP_ERROR) {
            // "Not supported" for a mode query: move on to the next candidate.
            if (modeSource == 0 && block == 31 && function == 3) log("No AudioModes block; trying ANR / NC slider")
            return
        }
        if (op != OP_STATUS && op != OP_RESULT) return
        if (!ready) {
            ready = true
            updateState { it.copy(message = "Live from headphones") }
        }
        when {
            block == 0 && function == 5 -> {
                val fw = String(p, Charsets.US_ASCII).trim()
                log("Firmware: $fw")
                updateState { it.copy(firmware = fw) }
            }
            block == 1 && function == 2 && p.size > 1 -> {
                val name = String(p, 1, p.size - 1, Charsets.UTF_8).trim()
                log("Name: $name")
                updateState { it.copy(modelName = name) }
            }
            block == 2 && function == 2 && p.isNotEmpty() -> {
                val level = p[0].toInt() and 0xFF
                if (level in 0..100) updateState { it.copy(single = LinkBattery(level, charging = false)) }
            }
            block == 31 && function == 3 && p.isNotEmpty() -> {
                if (modeSource == 0) log("Mode source: AudioModes")
                modeSource = 31
                modeIndex = p[0].toInt() and 0xFF
                publishMode()
            }
            block == 1 && function == 6 && p.isNotEmpty() && modeSource != 31 -> {
                if (modeSource == 0) log("Mode source: ANR (QC35 style)")
                modeSource = 1
                val anr = p[0].toInt() and 0xFF
                // 0 = off, 1 = high, 2 = wind, 3 = low. The QC35 has no ambient mode.
                val mode = if (anr == 0) NcMode.OFF else NcMode.NOISE_CANCELLING
                updateState { it.copy(ncMode = mode, hasNoiseControl = true, canSetMode = true) }
            }
            block == 1 && function == 5 && p.size >= 2 -> {
                val steps = p[0].toInt() and 0xFF
                val current = p[1].toInt() and 0xFF
                val enabled = p.size < 3 || (p[2].toInt() and 0x01) != 0
                cnc = steps to current
                if (modeSource == 0) {
                    log("Mode source: NC slider")
                    modeSource = 5
                }
                if (modeSource == 5) {
                    val mode = when {
                        !enabled -> NcMode.OFF
                        current == 0 -> NcMode.AMBIENT // 0 = full transparency on the NC 700 slider
                        else -> NcMode.NOISE_CANCELLING
                    }
                    updateState { it.copy(ncMode = mode, hasNoiseControl = true, ambientLevel = null) }
                } else if (modeSource == 31) {
                    publishMode()
                }
            }
        }
    }

    /** AudioModes: 0 = Quiet (ANC), 1 = Aware (ambient); other slots are judged by the NC slider. */
    private fun publishMode() {
        val index = modeIndex ?: return
        val mode = when (index) {
            0 -> NcMode.NOISE_CANCELLING
            1 -> NcMode.AMBIENT
            else -> cnc?.let { (steps, current) ->
                if (steps > 0 && current * 2 < steps) NcMode.AMBIENT else NcMode.NOISE_CANCELLING
            } ?: NcMode.NOISE_CANCELLING
        }
        updateState { it.copy(ncMode = mode, hasNoiseControl = true, canSetMode = true) }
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
        /** Bose's control-channel service id (the "BMAP" SDP record), advertised by every supported model. */
        val BMAP_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")

        private const val OP_GET = 1
        private const val OP_SETGET = 2
        private const val OP_START = 5
        private const val OP_STATUS = 3
        private const val OP_ERROR = 4
        private const val OP_RESULT = 6

        private const val READY_TIMEOUT_MS = 6_000L
        private const val MODE_TIMEOUT_MS = 8_000L
        private const val SET_CONFIRM_MS = 1_500L
        /** Safety poll only; the headphones push battery and mode changes on their own. */
        private const val POLL_MS = 5 * 60_000L
    }
}
