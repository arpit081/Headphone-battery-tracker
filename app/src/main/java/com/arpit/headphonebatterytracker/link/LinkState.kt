package com.arpit.headphonebatterytracker.link

enum class NcMode { NOISE_CANCELLING, AMBIENT, OFF }


/** One battery as reported by the headphones. */
data class LinkBattery(val level: Int, val charging: Boolean)

/** Live data read from one pair of headphones over the manufacturer's control channel. */
data class LinkState(
    val address: String? = null,
    val kind: LinkKind? = null,
    val status: Status = Status.IDLE,
    val message: String = "",
    /** "v1" (XM4 and older) or "v2" (XM5 and newer), once the headphones have answered. */
    val protocol: String? = null,
    /** Model name as the headphones report it, e.g. "WH-1000XM5". */
    val modelName: String? = null,
    val firmware: String? = null,
    /** Sony: function codes the headphones advertise (see SonyCapabilities). Bose: unused. */
    val functions: Set<Int> = emptySet(),
    /** Bose: product id from the headphones, when read. */
    val productId: Int? = null,
    /** Null until the capability list is known; false for models without any noise control (open earbuds). */
    val hasNoiseControl: Boolean? = null,
    /** True when the model has (or may have) noise control but answered none of the known mode queries. */
    val modeUnreadable: Boolean = false,
    /** Single battery (over-ear, neckband). */
    val single: LinkBattery? = null,
    val left: LinkBattery? = null,
    val right: LinkBattery? = null,
    val case: LinkBattery? = null,
    val ncMode: NcMode? = null,
    /** Ambient sound level (Sony's 0–20 scale), when reported. */
    val ambientLevel: Int? = null,
    /** realme / OPPO / OnePlus: ANC strength code while in ANC (0x04 mild, 0x10 moderate, 0x08 deep, 0x20 adaptive). */
    val ancStrength: Int? = null,
    /** True once the link can change the mode (so the UI shows controls). */
    val canSetMode: Boolean = false,
) {
    enum class Status { IDLE, CONNECTING, CONNECTED, FAILED }

    /** The value used for tracking: the single battery, or the lower of left and right for earbuds. */
    val battery: Int?
        get() = single?.level ?: listOfNotNull(left?.level, right?.level).minOrNull()

    /** True while the part that matters for tracking is on the charger. */
    val charging: Boolean
        get() = single?.charging ?: (left?.charging == true || right?.charging == true)

    val isEarbuds: Boolean get() = left != null || right != null
}
