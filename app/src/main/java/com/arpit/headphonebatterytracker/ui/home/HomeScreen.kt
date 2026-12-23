package com.arpit.headphonebatterytracker.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.arpit.headphonebatterytracker.diagnostics.VolumeInfo
import com.arpit.headphonebatterytracker.headphones.Headphone
import com.arpit.headphonebatterytracker.headphones.HeadphoneModel
import com.arpit.headphonebatterytracker.headphones.HeadphoneMonitor
import com.arpit.headphonebatterytracker.headphones.Illustration
import com.arpit.headphonebatterytracker.headphones.LiveReading
import com.arpit.headphonebatterytracker.headphones.LiveReadings
import com.arpit.headphonebatterytracker.headphones.TRACKED_MODES
import com.arpit.headphonebatterytracker.headphones.TrackingMode
import com.arpit.headphonebatterytracker.headphones.TrackingPreferences
import com.arpit.headphonebatterytracker.link.LinkManager
import com.arpit.headphonebatterytracker.link.LinkKind
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.link.NcMode
import com.arpit.headphonebatterytracker.tracking.DischargeCycle
import com.arpit.headphonebatterytracker.tracking.DrainCalculator
import com.arpit.headphonebatterytracker.tracking.DrainStats
import com.arpit.headphonebatterytracker.tracking.HealthCalculator
import com.arpit.headphonebatterytracker.tracking.HealthReport
import com.arpit.headphonebatterytracker.tracking.SampleStore
import com.arpit.headphonebatterytracker.tracking.TrackingService
import com.arpit.headphonebatterytracker.ui.AppVisibility
import com.arpit.headphonebatterytracker.ui.stats.modeColor
import com.arpit.headphonebatterytracker.ui.SystemEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val FALLBACK_REFRESH_MS = 20_000L
private const val STATS_REFRESH_MS = 30_000L
private const val HOME_HISTORY_MS = 30L * 24 * 60 * 60 * 1000

/** Logged-data summary for one headphone, used on the home screen. */
private data class HomeStats(
    val perMode: Map<TrackingMode, DrainStats>,
    val sinceCharge: DischargeCycle?,
    val health: HealthReport,
    val sampleCount: Int,
)

@Composable
fun HomeScreen(
    onOpenDiagnostics: () -> Unit,
    onOpenStats: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val monitor = remember { HeadphoneMonitor(appContext) }
    val prefs = remember { TrackingPreferences(appContext) }
    val store = remember { SampleStore.get(appContext) }
    var headphones by remember { mutableStateOf<List<Headphone>?>(null) }
    var volume by remember { mutableStateOf(monitor.readMediaVolume()) }
    var stats by remember { mutableStateOf<Map<String, HomeStats>>(emptyMap()) }
    // Last calculated stats per headphone, with the data fingerprint they were calculated from.
    val statsCache = remember { mutableMapOf<String, Pair<Any, HomeStats>>() }
    var trackingOn by remember { mutableStateOf(prefs.trackingEnabled) }
    var keepAlive by remember { mutableStateOf(prefs.keepAlive) }
    var unrestricted by remember { mutableStateOf(isBatteryUnrestricted(appContext)) }
    val sonyStates by LinkManager.states.collectAsState()

    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Tracking works either way; without the permission the notification is just hidden.
        TrackingService.start(appContext)
    }

    fun setTracking(on: Boolean) {
        trackingOn = on
        prefs.trackingEnabled = on
        if (!on) {
            TrackingService.stop(appContext)
        } else if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TrackingService.start(appContext)
        }
    }

    // Restart the service if tracking was on but the service was killed (e.g. after a reboot).
    LaunchedEffect(Unit) { if (prefs.trackingEnabled) TrackingService.start(appContext) }

    // Refreshes are driven by events (volume, Bluetooth, live-link changes) plus a slow fallback, and
    // pause while the app isn't on screen. Nothing runs on a 1-second timer any more.
    val refreshRequests = remember { Channel<Unit>(Channel.CONFLATED) }

    fun refreshDevices() {
        monitor.load { list ->
            headphones = list
            // A refresh can finish after the app was hidden; don't reopen links that onStop just closed.
            if (!AppVisibility.visible.value) return@load
            val connectedNow = list.filter { it.connected }
            connectedNow.forEach { hp -> hp.linkKind?.let { LinkManager.ensureConnected(appContext, hp.primaryAddress, it) } }
            LinkManager.keepOnly(connectedNow.map { it.primaryAddress }.toSet())
        }
        trackingOn = prefs.trackingEnabled // picks up "Stop" pressed in the notification
        unrestricted = isBatteryUnrestricted(appContext) // picks up changes made in system settings
    }

    // Event sources → refresh requests
    LaunchedEffect(Unit) {
        SystemEvents.flow(appContext).collect { event ->
            if (!AppVisibility.visible.value) return@collect
            when (event) {
                SystemEvents.Event.VOLUME -> volume = monitor.readMediaVolume()
                SystemEvents.Event.BLUETOOTH -> refreshRequests.trySend(Unit)
            }
        }
    }
    LaunchedEffect(Unit) { AppVisibility.visible.collect { if (it) refreshRequests.trySend(Unit) } }
    LaunchedEffect(Unit) {
        // Slow fallback while visible (Android's 10%-step battery has no reliable broadcast on every phone).
        while (true) {
            AppVisibility.awaitVisible()
            delay(FALLBACK_REFRESH_MS)
            refreshRequests.trySend(Unit)
        }
    }

    // Handle refresh requests, at most one every half second.
    LaunchedEffect(Unit) {
        for (request in refreshRequests) {
            volume = monitor.readMediaVolume()
            refreshDevices()
            delay(500)
        }
    }

    // Logged stats: recalculated only when a new sample was logged (the fingerprint changed). Drain uses the last 30 days.
    LaunchedEffect(headphones) {
        val connectedNow = headphones.orEmpty().filter { it.connected }
        if (connectedNow.isEmpty()) return@LaunchedEffect
        while (true) {
            stats = withContext(Dispatchers.IO) {
                connectedNow.associate { hp ->
                    // Also recalculate when the user changes the claimed hours.
                    val fingerprint = store.fingerprint(hp.name) to hp.model?.claimedHours
                    val cached = statsCache[hp.name]
                    val fresh = if (cached != null && cached.first == fingerprint) {
                        cached.second
                    } else {
                        // Health compares with the very first charge, so it needs the whole history.
                        val samples = store.samples(hp.name)
                        val recentStart = System.currentTimeMillis() - HOME_HISTORY_MS
                        val health = HealthCalculator.compute(samples, hp.model)
                        HomeStats(
                            perMode = DrainCalculator.compute(samples.filter { it.timestamp >= recentStart }),
                            sinceCharge = health.cycles.lastOrNull(),
                            health = health,
                            sampleCount = samples.size,
                        ).also { statsCache[hp.name] = fingerprint to it }
                    }
                    hp.name to fresh
                }
            }
            AppVisibility.awaitVisible()
            delay(STATS_REFRESH_MS)
        }
    }

    val connected = headphones.orEmpty().filter { it.connected }
    val paired = headphones.orEmpty().filter { !it.connected }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Text(
                "Headphone Tracker",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 16.dp),
            )
        }

        when {
            headphones == null -> item { Text("Looking for your headphones…") }
            connected.isEmpty() -> item { NoHeadphones() }
            else -> items(connected) { hp ->
                HeadphoneHome(hp, volume, prefs, sonyStates, stats[hp.name], onOpenStats = { onOpenStats(hp.name) }, onClaimChanged = { refreshRequests.trySend(Unit) })
            }
        }

        item {
            SettingsSection(
                backgroundOn = trackingOn,
                onBackgroundChange = ::setTracking,
                keepAlive = keepAlive,
                onKeepAliveChange = { on ->
                    keepAlive = on
                    prefs.keepAlive = on
                    if (on && !trackingOn) setTracking(true)
                    if (on && !unrestricted) openBatteryOptimisationRequest(context)
                },
                unrestricted = unrestricted,
                onFixBattery = { openBatteryOptimisationRequest(context) },
                onOpenAppSettings = { openAppSettings(context) },
                onOpenDiagnostics = onOpenDiagnostics,
            )
        }

        if (paired.isNotEmpty()) {
            item {
                Panel {
                    Text("Other headphones", style = MaterialTheme.typography.titleSmall)
                    for (hp in paired) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(hp.name)
                                Text("Not connected", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { onOpenStats(hp.name) }) { Text("Stats") }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun NoHeadphones() {
    Panel {
        Text("No headphones connected", style = MaterialTheme.typography.titleMedium)
        Text(
            "Turn on your headphones and connect them in Bluetooth settings. They'll show up here on their own.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HeadphoneHome(
    hp: Headphone,
    volume: VolumeInfo,
    prefs: TrackingPreferences,
    sonyStates: Map<String, LinkState>,
    stats: HomeStats?,
    onOpenStats: () -> Unit,
    onClaimChanged: () -> Unit,
) {
    // Bumped after a change so the reading is recomputed from the saved preferences.
    var prefsVersion by remember(hp.name) { mutableIntStateOf(0) }
    val reading = remember(hp, sonyStates, prefsVersion) { LiveReadings.resolve(hp, prefs, sonyStates) }
    val manual = remember(hp.name, prefsVersion) { prefs.get(hp.name) }
    val tracked = reading.effectiveMode != TrackingMode.OFF
    val shownMode = reading.effectiveMode?.takeIf { it != TrackingMode.OFF }
        ?: reading.detectedMode
        ?: manual.takeIf { it != TrackingMode.OFF }
    val accent = shownMode?.let { modeColor(it) } ?: MaterialTheme.colorScheme.outline
    val timeLeft = remember(reading, stats, shownMode) { estimateTimeLeft(hp, reading, shownMode, stats) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // --- Hero: the headphones (or a plain gauge for models without a drawing) ---
        val battery = reading.battery
        val description = battery?.let { "Battery $it percent" } ?: "Battery not reported"
        val percentText: @Composable () -> Unit = {
            Text(
                battery?.let { "$it%" } ?: "–",
                fontSize = 56.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = (-1).sp,
            )
        }
        val photoSpec = hp.model?.photo
        val photo = rememberHeadphonePhoto(photoSpec)
        if (photo != null && photoSpec != null) {
            HeadphonePhoto(
                photo = photo,
                spec = photoSpec,
                glowColor = accent,
                description = "${hp.name}, $description",
                modifier = Modifier.padding(top = 8.dp),
            )
            // With a photo, battery is a large number and a slim bar in the mode colour.
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                percentText()
                BatteryBar(battery, accent, reading.charging)
            }
        } else if (reading.isEarbuds || hp.model?.illustration == Illustration.EARBUDS) {
            EarbudsGauge(reading, accent, description, Modifier.padding(top = 8.dp)) { percentText() }
        } else if (hp.model?.illustration == Illustration.OVER_EAR) {
            HeadphoneIllustration(
                level = battery,
                color = accent,
                waves = WaveStyle.NONE,
                charging = reading.charging,
                description = description,
                modifier = Modifier.padding(top = 8.dp),
            ) { percentText() }
        } else {
            HeadbandGauge(
                level = battery,
                color = accent,
                description = description,
                modifier = Modifier.padding(top = 8.dp),
            ) { percentText() }
        }

        // --- Time left ---
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    reading.charging -> "Charging"
                    timeLeft != null -> "About ${hoursText(timeLeft.hours)} left"
                    battery == null -> "Battery not reported"
                    else -> "Time left appears after some listening"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            timeLeft?.takeIf { !reading.charging }?.let {
                Text(it.basis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // --- Name + mode line ---
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(hp.name, style = MaterialTheme.typography.titleLarge)
            supportLine(hp, reading)?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (shownMode != null && tracked) {
                    Box(Modifier.size(8.dp).background(accent, CircleShape))
                    Spacer(Modifier.width(6.dp))
                }
                Text(modeLine(reading, manual), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            linkProblem(reading)?.let {
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }

        // --- Mode switch ---
        if (tracked) {
            val options = buildList {
                if (reading.supportsAuto) add("Auto" to reading.autoDetect)
                for (m in TRACKED_MODES) add(m.label to (!reading.autoDetect && manual == m))
            }
            ModeSwitch(options) { index ->
                val autoOffset = if (reading.supportsAuto) 1 else 0
                if (reading.supportsAuto && index == 0) {
                    prefs.setAutoDetect(hp.name, true)
                } else {
                    prefs.setAutoDetect(hp.name, false)
                    prefs.set(hp.name, TRACKED_MODES[index - autoOffset])
                }
                prefsVersion++
            }
        }

        // --- Headphone controls (only when the live link can change the mode) ---
        reading.sony?.takeIf { it.status == LinkState.Status.CONNECTED && it.canSetMode }?.let { link ->
            ControlsPanel(hp, link)
        }

        // --- Since last charge ---
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Since last charge", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onOpenStats) { Text("Graphs and health") }
            }
            val cycle = stats?.sinceCharge
            if (reading.charging) {
                Text("Charging. A new count starts when you unplug.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(Modifier.fillMaxWidth()) {
                    Stat(cycle?.let { hoursText(it.trackedHours) } ?: "0 min", "listened", Modifier.weight(1f))
                    Stat(cycle?.let { "${it.percentUsed}%" } ?: "0%", "battery used", Modifier.weight(1f))
                    Stat("${volume.percent}%", "volume now", Modifier.weight(1f))
                }
            }
            ClaimLine(hp, shownMode, stats)
            HealthLine(hp, stats, reading.battery != null)
            var editingClaim by remember(hp.name) { mutableStateOf(false) }
            TextButton(onClick = { editingClaim = true }) {
                Text(if (hp.model?.claimedHours.isNullOrEmpty()) "Enter claimed battery life" else "Change claimed battery life")
            }
            if (editingClaim) {
                val current = hp.model?.claimedHours.orEmpty()
                ClaimDialog(
                    current = current,
                    onDismiss = { editingClaim = false },
                    onSave = { hours ->
                        editingClaim = false
                        if (hours != current) {
                            prefs.setClaim(hp.name, hours)
                            onClaimChanged()
                        }
                    },
                )
            }
        }

        // --- Per-headphone tracking switch ---
        Panel {
            SwitchRow(
                title = "Track these headphones",
                subtitle = if (tracked) "Battery, mode and volume are recorded" else "Nothing is recorded for these headphones",
                checked = tracked,
            ) { on ->
                if (on) {
                    if (prefs.get(hp.name) == TrackingMode.OFF) prefs.set(hp.name, TrackingMode.NORMAL)
                } else {
                    prefs.setAutoDetect(hp.name, false)
                    prefs.set(hp.name, TrackingMode.OFF)
                }
                if (on && reading.supportsAuto) prefs.setAutoDetect(hp.name, true)
                prefsVersion++
            }
        }
    }
}

/** Earbuds: left and right as two small gauges with the case between them; the % is the lower bud. */
@Composable
private fun EarbudsGauge(
    reading: LiveReading,
    color: androidx.compose.ui.graphics.Color,
    description: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier.fillMaxWidth().semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        content()
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BudStat("Left", reading.left, color)
            BudStat("Case", reading.case, MaterialTheme.colorScheme.outline)
            BudStat("Right", reading.right, color)
        }
    }
}

@Composable
private fun BudStat(label: String, battery: com.arpit.headphonebatterytracker.link.LinkBattery?, color: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            battery?.let { "${it.level}%" } ?: "–",
            fontSize = 22.sp,
            fontWeight = FontWeight.Medium,
        )
        BatteryBar(battery?.level, color, battery?.charging == true, width = 72.dp)
        Text(
            if (battery?.charging == true) "$label · charging" else label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One line under the name saying how well this model is supported, only when it isn't fully verified. */
private fun supportLine(hp: Headphone, reading: LiveReading): String? {
    val model = hp.model ?: return null
    if (!hp.supportsLiveLink) return null
    val reported = reading.sony?.modelName?.takeIf { it.isNotBlank() && !hp.name.contains(it, ignoreCase = true) }
    return when (model.support) {
        com.arpit.headphonebatterytracker.headphones.SupportStatus.TESTED -> reported?.let { "Reports itself as $it" }
        com.arpit.headphonebatterytracker.headphones.SupportStatus.EXPECTED ->
            "Expected to work; not yet verified on this model" + (reported?.let { " (reports as $it)" } ?: "")
        com.arpit.headphonebatterytracker.headphones.SupportStatus.UNKNOWN ->
            "${model.brand} model not in the list; detected automatically" + (reported?.let { " ($it)" } ?: "")
    }
}

/** Slim battery bar under the photo; fills in the mode colour and animates when the level changes. */
@Composable
private fun BatteryBar(
    level: Int?,
    color: androidx.compose.ui.graphics.Color,
    charging: Boolean,
    width: androidx.compose.ui.unit.Dp = 200.dp,
) {
    val progress by androidx.compose.animation.core.animateFloatAsState((level ?: 0) / 100f, label = "bar")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    androidx.compose.foundation.Canvas(Modifier.width(width).height(8.dp)) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        if (level != null && level > 0) {
            drawRoundRect(
                color.copy(alpha = if (charging) 0.7f else 1f),
                size = androidx.compose.ui.geometry.Size(size.width * progress, size.height),
                cornerRadius = r,
            )
        }
    }
}

/** Noise-control buttons and the level slider the model supports, sent straight to the headphones. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ControlsPanel(hp: Headphone, link: LinkState) {
    val address = hp.primaryAddress
    val current = link.ncMode
    val kind = link.kind
    // Ambient level (Sony, 1–20): local while dragging, then sent once released.
    var ambient by remember(link.ambientLevel) { mutableStateOf((link.ambientLevel ?: 20).coerceIn(1, 20).toFloat()) }

    Panel {
        Text("Headphone controls", style = MaterialTheme.typography.titleSmall)
        val options = buildList {
            if (kind != LinkKind.BOSE || hp.model?.id == "bose_qc35") add(NcMode.OFF to "Off")
            add(NcMode.NOISE_CANCELLING to "ANC")
            if (hp.model?.id != "bose_qc35") add(NcMode.AMBIENT to "Ambient")
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(4.dp)
                .selectableGroup(),
        ) {
            for ((mode, label) in options) {
                val selected = mode == current
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .selectable(selected = selected, role = Role.RadioButton) {
                            LinkManager.setNoiseControl(
                                address,
                                mode,
                                when {
                                    mode == NcMode.AMBIENT && kind == LinkKind.SONY -> ambient.roundToInt()
                                    mode == NcMode.NOISE_CANCELLING && kind == LinkKind.OPO -> link.ancStrength
                                    else -> null
                                },
                            )
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (kind == LinkKind.OPO) {
            Text(
                "Put the earbuds in your ears first; they may ignore mode changes otherwise.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        when {
            kind == LinkKind.SONY && current == NcMode.AMBIENT -> {
                Text("Ambient sound level: ${ambient.roundToInt()} / 20", fontSize = 13.sp)
                androidx.compose.material3.Slider(
                    value = ambient,
                    onValueChange = { ambient = it },
                    onValueChangeFinished = { LinkManager.setNoiseControl(address, NcMode.AMBIENT, ambient.roundToInt()) },
                    valueRange = 1f..20f,
                    steps = 18,
                )
            }
            kind == LinkKind.SONY && current == NcMode.NOISE_CANCELLING -> Text(
                "Sony's protocol has no ANC strength setting on this model; noise cancelling is on or off.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            kind == LinkKind.OPO && link.ancStrength != null -> {
                Text("ANC strength", fontSize = 13.sp)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val strengths = listOf(
                        com.arpit.headphonebatterytracker.opo.OpoLink.ANC_MILD to "Mild",
                        com.arpit.headphonebatterytracker.opo.OpoLink.ANC_MODERATE to "Moderate",
                        com.arpit.headphonebatterytracker.opo.OpoLink.ANC_DEEP to "Deep",
                        com.arpit.headphonebatterytracker.opo.OpoLink.ANC_ADAPTIVE to "Adaptive",
                    )
                    for ((code, label) in strengths) {
                        androidx.compose.material3.FilterChip(
                            selected = link.ancStrength == code,
                            onClick = { LinkManager.setNoiseControl(address, NcMode.NOISE_CANCELLING, code) },
                            label = { Text(label) },
                        )
                    }
                }
            }
            kind == LinkKind.BOSE -> Text(
                "Bose's noise-cancelling slider needs the Bose app's login; the app can switch modes only.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Segmented control: one row, the selected segment raised. */
@Composable
private fun ModeSwitch(options: List<Pair<String, Boolean>>, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        options.forEachIndexed { index, (label, selected) ->
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(index) })
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Medium)
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Battery health in a sentence or two: against the claim when there is one, and against the first 3 charges. */
@Composable
private fun HealthLine(hp: Headphone, stats: HomeStats?, hasBattery: Boolean) {
    val model = hp.model ?: return
    val health = stats?.health ?: return
    val claim = health.claimNormalHours
    val needed = HealthCalculator.BASELINE_CYCLES
    val runtime = health.recentHours?.let { "a full charge lasts about ${hoursText(it)}" }
    val text = when {
        !hasBattery && runtime == null -> "Battery health can't be measured: these headphones aren't reporting their battery."
        claim != null && runtime != null ->
            "Battery health: $runtime, ${health.healthVsClaim}% of the ${hoursText(claim)} ${health.referenceMode.label} claim" +
                (health.healthVsBaseline?.let { " and $it% of your first $needed charges" } ?: "") + "."
        claim != null ->
            "Battery health vs the ${hoursText(claim)} claim appears after one charge with at least ${health.minUsedPercent}% used."
        else -> missingClaimText(model) + " " + when {
            health.healthVsBaseline != null -> "Battery health: $runtime, ${health.healthVsBaseline}% of your first $needed charges."
            health.usableCycles == needed -> "Learned from your first $needed charges: $runtime. Later charges will be compared with this."
            else -> "Learning from your first $needed charges: ${health.usableCycles} of $needed done. " +
                "A charge counts once it has used at least ${health.minUsedPercent}%."
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Why there is no claim to compare with. Only says "doesn't publish" when that was checked. */
internal fun missingClaimText(model: HeadphoneModel): String = when {
    model.claimedHoursWithCase != null ->
        "The company's ${hoursText(model.claimedHoursWithCase)} figure includes the charging case, so it can't be compared with the earbuds alone."
    model.noClaimPublished -> "The company doesn't publish a battery claim for this model."
    else -> "We don't have the claimed battery life for this model. You can enter it from the box."
}

/** One sentence comparing real usage with the company's claim for the current mode. */
@Composable
private fun ClaimLine(hp: Headphone, mode: TrackingMode?, stats: HomeStats?) {
    val model = hp.model ?: return
    if (mode == null) return
    val claim = model.claimedHours[mode]
    val who = if (model.userClaim) "You entered" else "${model.brand} claims"
    val st = stats?.perMode?.get(mode)
    val full = st?.takeIf { !it.isEarlyEstimate }?.projectedFullChargeHours
    val text = when {
        claim == null && full != null -> "At your rate a full charge lasts about ${hoursText(full)} in ${mode.label}."
        model.claimedHours.isEmpty() -> return // HealthLine explains the missing claim
        claim == null -> "There is no claimed figure for ${mode.label} mode."
        full != null -> "$who ${hoursText(claim)} in ${mode.label}. At your rate a full charge lasts about ${hoursText(full)} (${(full / claim * 100).roundToInt()}% of the claim)."
        else -> "$who ${hoursText(claim)} in ${mode.label}. Your own figure appears after about 2 hours of listening in this mode."
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    model.claimedHoursWithCase?.let {
        Text(
            "${model.brand} quotes ${hoursText(it)} in total with the charging case.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingsSection(
    backgroundOn: Boolean,
    onBackgroundChange: (Boolean) -> Unit,
    keepAlive: Boolean,
    onKeepAliveChange: (Boolean) -> Unit,
    unrestricted: Boolean,
    onFixBattery: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    Panel {
        SwitchRow(
            title = "Record in the background",
            subtitle = if (backgroundOn) "Keeps recording with the app closed. A notification shows while it runs." else "Turn on to collect your real battery data.",
            checked = backgroundOn,
            onChange = onBackgroundChange,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SwitchRow(
            title = "Keep running after closing the app",
            subtitle = "Restarts recording if the app is swiped away from recent apps, after a phone restart, and when headphones connect.",
            checked = keepAlive,
            onChange = onKeepAliveChange,
        )
        if (keepAlive) {
            if (unrestricted) {
                Text(
                    "Battery optimisation is off for this app, so Android lets it restart.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Battery optimisation is still on for this app. Android may stop it and block the restart.",
                    fontSize = 12.sp,
                )
                TextButton(onClick = onFixBattery) { Text("Turn off battery optimisation") }
            }
            Text(
                "Some phones (Xiaomi, OnePlus, Samsung, Oppo, Vivo) close apps more aggressively. In the app's system settings, allow Autostart and set Battery to \"No restrictions\". You can also lock the app in the recent apps screen.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onOpenAppSettings) { Text("Open app settings") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Diagnostics")
                Text("Bluetooth details and the headphone link log", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onOpenDiagnostics) { Text("Open") }
        }
    }
}

private fun isBatteryUnrestricted(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

/** Shows Android's "Let app always run in background?" prompt; falls back to the battery settings list. */
private fun openBatteryOptimisationRequest(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
        )
    } catch (e: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
        }
    }
}

private fun openAppSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
    } catch (_: Exception) {
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A quiet raised area. Only used to group related controls, not around every item. */
@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

// ---- text helpers ----

private fun modeLine(reading: LiveReading, manual: TrackingMode): String {
    val detected = reading.detectedMode
    return when {
        reading.effectiveMode == TrackingMode.OFF -> "Not being tracked"
        reading.autoDetect && reading.noNoiseControl -> "No noise control on this model; tracked as Normal"
        reading.autoDetect && detected == null && reading.modeUnreadable -> "Mode can't be read on this model; tracked as ${manual.label}"
        reading.autoDetect && detected != null -> "${detected.label}, read from the headphones"
        reading.autoDetect -> "Reading the mode from the headphones…"
        else -> "${manual.label}, set by you"
    }
}

/** Only says something when the live link isn't working, so a healthy screen stays quiet. */
private fun linkProblem(reading: LiveReading): String? {
    if (!reading.supportsAuto) return null
    val sony = reading.sony ?: return "Connecting to the headphones…"
    return when (sony.status) {
        LinkState.Status.CONNECTED -> null
        LinkState.Status.CONNECTING, LinkState.Status.IDLE -> "Connecting to the headphones…"
        LinkState.Status.FAILED -> sony.message
    }
}

private class TimeLeft(val hours: Double, val basis: String)

/** Time left from your own drain rate in this mode when there's enough data, otherwise from the claim. */
private fun estimateTimeLeft(hp: Headphone, reading: LiveReading, mode: TrackingMode?, stats: HomeStats?): TimeLeft? {
    val battery = reading.battery ?: return null
    if (mode == null) return null
    val own = stats?.perMode?.get(mode)?.takeIf { !it.isEarlyEstimate && it.percentPerHour > 0 }
    if (own != null) return TimeLeft(battery / own.percentPerHour, "at your usual ${mode.label} rate")
    val model = hp.model ?: return null
    val claim = model.claimedHours[mode] ?: return null
    return TimeLeft(claim * battery / 100, "based on the claimed ${mode.label} battery life")
}

private fun hoursText(hours: Double): String {
    val totalMinutes = (hours * 60).roundToInt()
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return when {
        h == 0 -> "$m min"
        h >= 10 || m == 0 -> "$h h"
        else -> "$h h $m min"
    }
}
