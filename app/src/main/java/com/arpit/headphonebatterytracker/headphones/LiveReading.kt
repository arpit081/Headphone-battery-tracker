package com.arpit.headphonebatterytracker.headphones

import com.arpit.headphonebatterytracker.link.LinkBattery
import com.arpit.headphonebatterytracker.link.NcMode
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.tracking.Sample

/** Everything the UI and the tracker need about one connected headphone right now. */
data class LiveReading(
    /** The battery used for tracking: single battery, or the lower of left and right for earbuds. */
    val battery: Int?,
    /** Human-readable source for the UI. */
    val batterySource: String,
    /** Source key stored with samples (Sample.SOURCE_*). */
    val batterySourceKey: String,
    val charging: Boolean,
    val left: LinkBattery?,
    val right: LinkBattery?,
    val case: LinkBattery?,
    /** Mode read from the headphones, if available. */
    val detectedMode: TrackingMode?,
    /** Mode to track: OFF = not tracking, null = auto-detect on but no reading yet. */
    val effectiveMode: TrackingMode?,
    val supportsAuto: Boolean,
    val autoDetect: Boolean,
    /** Live link state for this headphone, or null if it has no Sony/Bose control channel. */
    val sony: LinkState?,
) {
    val isEarbuds: Boolean get() = left != null || right != null

    /** True when the headphones answered and have no noise-control function (e.g. open earbuds). */
    val noNoiseControl: Boolean get() = sony?.hasNoiseControl == false

    /** True when the headphones answered but their mode can't be read, so the hand-picked mode is used. */
    val modeUnreadable: Boolean get() = sony?.modeUnreadable == true
}

object LiveReadings {
    /** Mode to track in Auto when none was detected. Null = still waiting for the headphones to answer. */
    internal fun fallbackMode(live: LinkState?, manual: TrackingMode): TrackingMode? = when {
        live?.hasNoiseControl == false -> TrackingMode.NORMAL
        live?.modeUnreadable == true -> manual
        else -> null
    }

    fun resolve(hp: Headphone, prefs: TrackingPreferences, sonyStates: Map<String, LinkState>): LiveReading {
        val supportsAuto = hp.supportsLiveLink
        val sonyForThis = if (supportsAuto) sonyStates[hp.primaryAddress] else null
        val live = sonyForThis?.takeIf { it.status == LinkState.Status.CONNECTED }

        val liveBattery = live?.battery
        val battery = liveBattery ?: hp.batteryPercent
        val source = when {
            liveBattery != null -> "from headphones, 1% steps"
            hp.batteryPercent != null -> "from Android, 10% steps"
            else -> "not reported"
        }
        val sourceKey = when {
            liveBattery != null -> Sample.SOURCE_HEADPHONES
            hp.batteryPercent != null -> Sample.SOURCE_ANDROID
            else -> Sample.SOURCE_NONE
        }
        val detected = when (live?.ncMode) {
            NcMode.NOISE_CANCELLING -> TrackingMode.ANC
            NcMode.AMBIENT -> TrackingMode.AMBIENT
            NcMode.OFF -> TrackingMode.NORMAL
            null -> null
        }
        val manual = prefs.get(hp.name)
        val auto = supportsAuto && manual != TrackingMode.OFF && prefs.getAutoDetect(hp.name)
        val effective = when {
            manual == TrackingMode.OFF -> TrackingMode.OFF
            auto -> detected ?: fallbackMode(live, manual)
            else -> manual
        }
        return LiveReading(
            battery = battery,
            batterySource = source,
            batterySourceKey = sourceKey,
            charging = live?.charging == true,
            left = live?.left,
            right = live?.right,
            case = live?.case,
            detectedMode = detected,
            effectiveMode = effective,
            supportsAuto = supportsAuto,
            autoDetect = auto,
            sony = sonyForThis,
        )
    }
}
