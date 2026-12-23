package com.arpit.headphonebatterytracker.headphones

import android.bluetooth.BluetoothClass
import android.content.Context
import com.arpit.headphonebatterytracker.diagnostics.BluetoothDiagnostics
import com.arpit.headphonebatterytracker.diagnostics.DeviceInfo
import com.arpit.headphonebatterytracker.diagnostics.VolumeInfo
import com.arpit.headphonebatterytracker.bose.BoseLink
import com.arpit.headphonebatterytracker.link.LinkKind
import com.arpit.headphonebatterytracker.opo.OpoLink
import com.arpit.headphonebatterytracker.sony.SonyLink

/** One physical pair of headphones (a Classic audio entry plus any LE entries of the same name). */
data class Headphone(
    val name: String,
    val addresses: List<String>,
    /** The Classic audio address (the one connected over A2DP), used for the Sony control channel. */
    val primaryAddress: String,
    val connected: Boolean,
    val profiles: List<String>,
    val batteryPercent: Int?,
    /** The control channel the device advertises (Sony or Bose), whatever its name. */
    val advertisedLink: LinkKind?,
    val model: HeadphoneModel?,
) {
    /** Which live link to open: from the advertised service, else from the catalog entry. */
    val linkKind: LinkKind? get() = advertisedLink ?: model?.liveLink
    val supportsLiveLink: Boolean get() = linkKind != null
}

/** Reads paired/connected headphones and the phone's media volume. Call only with BLUETOOTH_CONNECT granted. */
class HeadphoneMonitor(context: Context) {
    private val diag = BluetoothDiagnostics(context)
    private val prefs = TrackingPreferences(context)

    /** Address → the name its settings and history are stored under. */
    private val names = context.getSharedPreferences("headphone_names", Context.MODE_PRIVATE)

    fun load(onResult: (List<Headphone>) -> Unit) {
        diag.loadConnectedProfiles { connected ->
            onResult(
                merge(diag.bondedDevices(connected)).map { hp ->
                    val unique = uniqueName(hp.name, hp.primaryAddress, names.all)
                    if (names.getString(hp.primaryAddress, null) != unique) names.edit().putString(hp.primaryAddress, unique).apply()
                    hp.copy(name = unique, model = hp.model?.withUserClaim(prefs.getClaim(unique)))
                },
            )
        }
    }

    fun readVolume(): VolumeInfo = diag.readVolume()

    /** Volume without the audio-device list; for frequent UI updates. */
    fun readMediaVolume(): VolumeInfo = diag.readMediaVolume()

    companion object {
        private val OPO_NAME_PREFIXES = listOf("realme Buds", "OPPO Enco", "OnePlus Buds", "OnePlus Nord Buds", "Nord Buds")

        private val EXCLUDED_MAJOR = setOf(
            BluetoothClass.Device.Major.COMPUTER,
            BluetoothClass.Device.Major.PHONE,
        )

        /**
         * Settings and samples are stored by name, so a second pair with the same name gets part of its
         * address added. The first pair seen keeps the plain name (and any history already saved under it).
         */
        internal fun uniqueName(name: String, address: String, saved: Map<String, *>): String {
            val withAddress = "$name (${address.takeLast(5)})"
            val own = saved[address]
            return when {
                own == name || own == withAddress -> own as String
                name in saved.filterKeys { it != address }.values -> withAddress
                else -> name
            }
        }

        private fun isAudio(d: DeviceInfo) =
            d.majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO || "A2DP" in d.connectedProfiles

        /**
         * Builds one [Headphone] per audio device. Entries with the same name that are not audio devices
         * (e.g. the XM5's uncategorised LE entry) are attached to the audio device of that name. Two audio
         * devices with the same name (two XM5s) stay separate. Computers and phones are dropped.
         */
        fun merge(devices: List<DeviceInfo>): List<Headphone> {
            val usable = devices.filter { it.majorClass !in EXCLUDED_MAJOR }
            val byName = usable.groupBy { it.name }
            val result = mutableListOf<Headphone>()
            for ((name, group) in byName) {
                val audio = group.filter(::isAudio)
                val extras = group.filterNot(::isAudio)
                if (audio.isEmpty()) continue
                audio.forEachIndexed { index, primary ->
                    // Extras (LE twins) go with the first audio device of this name.
                    val members = if (index == 0) listOf(primary) + extras else listOf(primary)
                    val advertised = when {
                        members.any { d -> d.serviceUuids.any { it == SonyLink.UUID_V1 || it == SonyLink.UUID_V2 } } -> LinkKind.SONY
                        members.any { d -> d.serviceUuids.any { it == BoseLink.BMAP_UUID } } -> LinkKind.BOSE
                        members.any { d -> d.serviceUuids.any { it == OpoLink.SERVICE_UUID } } -> LinkKind.OPO
                        // Some realme models don't advertise the service record but still answer on it.
                        OPO_NAME_PREFIXES.any { name.startsWith(it, ignoreCase = true) } -> LinkKind.OPO
                        else -> null
                    }
                    val model = HeadphoneCatalog.match(name) ?: when (advertised) {
                        LinkKind.SONY -> HeadphoneCatalog.unknownSony(name)
                        LinkKind.BOSE -> HeadphoneCatalog.unknownBose(name)
                        LinkKind.OPO -> HeadphoneCatalog.unknownOpo(name)
                        null -> HeadphoneCatalog.unknown(name)
                    }
                    result += Headphone(
                        name = name,
                        addresses = members.map { it.address },
                        primaryAddress = primary.address,
                        connected = members.any { it.connectedProfiles.isNotEmpty() },
                        profiles = members.flatMap { it.connectedProfiles }.distinct(),
                        batteryPercent = members.firstNotNullOfOrNull { it.hiddenBatteryPercent },
                        advertisedLink = advertised,
                        model = model,
                    )
                }
            }
            return result.sortedWith(compareByDescending<Headphone> { it.connected }.thenBy { it.name })
        }
    }
}
