package com.arpit.headphonebatterytracker.link

import android.content.Context
import com.arpit.headphonebatterytracker.bose.BoseLink
import com.arpit.headphonebatterytracker.opo.OpoLink
import com.arpit.headphonebatterytracker.sony.SonyLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * App-wide owner of the live links (one per pair of headphones, Sony or Bose), shared by the home
 * screen and the tracking service.
 */
object LinkManager {
    private const val MAX_LOG_LINES = 300
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** Retry delays after failed connections: quick at first, then rarely, so a busy audio link isn't hammered. */
    private val RETRY_BACKOFF_MS = listOf(30_000L, 60_000L, 120_000L, 300_000L, 600_000L)

    /** Live state per headphone address. */
    private val _states = MutableStateFlow<Map<String, LinkState>>(emptyMap())
    val states: StateFlow<Map<String, LinkState>> = _states.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val links = mutableMapOf<String, DeviceLink>()
    private val lastFailureAt = mutableMapOf<String, Long>()
    private val failures = mutableMapOf<String, Int>()
    private val generations = mutableMapOf<String, Int>()

    /** Opens the control channel to the headphones at [address] unless already open (with back-off after failures). */
    @Synchronized
    fun ensureConnected(context: Context, address: String, kind: LinkKind) {
        val current = links[address]
        if (current != null && current.running) return
        val failedAt = lastFailureAt[address] ?: 0L
        val backoff = RETRY_BACKOFF_MS[(failures[address] ?: 0).coerceIn(0, RETRY_BACKOFF_MS.size - 1)]
        if (current != null && System.currentTimeMillis() - failedAt < backoff) return
        current?.close()

        val appContext = context.applicationContext
        val generation = (generations[address] ?: 0) + 1
        generations[address] = generation
        val updateState: ((LinkState) -> LinkState) -> Unit = { transform ->
            // Only the newest link for this address may update its state (an old one may still be winding down).
            if (generations[address] == generation) {
                _states.update { map ->
                    val next = transform(map[address] ?: LinkState(address = address, kind = kind))
                    if (next.status == LinkState.Status.CONNECTED && next.battery != null) markHealthy(address)
                    map + (address to next)
                }
            }
        }
        val log: (String) -> Unit = { line -> appendLog("[${address.takeLast(5)}] $line") }
        val onFailed: () -> Unit = {
            lastFailureAt[address] = System.currentTimeMillis()
            failures[address] = (failures[address] ?: 0) + 1
        }
        val prefs = appContext.getSharedPreferences("links", Context.MODE_PRIVATE)
        val link: DeviceLink = when (kind) {
            LinkKind.SONY -> SonyLink(
                context = appContext,
                address = address,
                updateState = updateState,
                log = log,
                onFailed = onFailed,
                rememberedNcQuery = prefs.getInt("sony_nc_query_$address", -1).takeIf { it >= 0 },
                rememberNcQuery = { q -> prefs.edit().putInt("sony_nc_query_$address", q).apply() },
            )
            LinkKind.BOSE -> BoseLink(
                context = appContext,
                address = address,
                updateState = updateState,
                log = log,
                onFailed = onFailed,
            )
            LinkKind.OPO -> OpoLink(
                context = appContext,
                address = address,
                updateState = updateState,
                log = log,
                onFailed = onFailed,
            )
        }
        links[address] = link
        link.start()
    }

    /** Call when a link got real data: resets the failure back-off for that address. */
    @Synchronized
    fun markHealthy(address: String) {
        failures.remove(address)
    }

    /** Closes links to headphones that are no longer connected, so their state doesn't linger. */
    @Synchronized
    fun keepOnly(connectedAddresses: Set<String>) {
        val gone = links.keys.filter { it !in connectedAddresses }
        for (address in gone) {
            close(address)
            lastFailureAt.remove(address)
            failures.remove(address)
        }
        if (gone.isNotEmpty()) _states.update { map -> map - gone.toSet() }
    }

    private fun close(address: String) {
        links.remove(address)?.close()
        generations[address] = (generations[address] ?: 0) + 1 // ignore updates from a link that is still connecting
    }

    /** Closes every link (used when neither the screen nor background tracking needs them). */
    @Synchronized
    fun closeAll() {
        if (links.isEmpty()) return
        appendLog("Closing links: nothing is using them")
        links.keys.toList().forEach(::close)
        _states.value = emptyMap()
    }

    /** Changes the noise-control mode on the headphones at [address]; see DeviceLink.setNoiseControl. */
    @Synchronized
    fun setNoiseControl(address: String, mode: NcMode, level: Int?) {
        links[address]?.takeIf { it.running && it.canSetMode }?.setNoiseControl(mode, level)
    }

    /** Asks every connected pair for fresh battery and mode values. */
    @Synchronized
    fun refresh() {
        links.values.forEach { it.requestStatus() }
    }

    private fun appendLog(line: String) {
        val stamped = "${LocalTime.now().format(timeFormat)} $line"
        _log.update { (it + stamped).takeLast(MAX_LOG_LINES) }
    }
}
