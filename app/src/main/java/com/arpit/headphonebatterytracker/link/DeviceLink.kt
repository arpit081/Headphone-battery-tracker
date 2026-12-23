package com.arpit.headphonebatterytracker.link

/** Which manufacturer protocol a live link speaks. */
/** OPO = the protocol realme, OPPO and OnePlus earbuds share. */
enum class LinkKind(val brand: String) { SONY("Sony"), BOSE("Bose"), OPO("realme / OPPO / OnePlus") }

/** A live control-channel connection to one pair of headphones (Sony or Bose). */
interface DeviceLink {
    val address: String
    val kind: LinkKind
    /** True while the link's thread is running. */
    val running: Boolean
    fun start()
    fun close()
    /** Ask the headphones for fresh battery and mode values (no-op before the handshake). */
    fun requestStatus()

    /** True once the link knows how to change the noise-control mode on this model. */
    val canSetMode: Boolean

    /**
     * Change the noise-control mode. [level] is brand-specific: Sony ambient level 1–20 (used when
     * [mode] is AMBIENT); realme/OPPO/OnePlus ANC strength code (used when [mode] is NOISE_CANCELLING).
     * The headphones confirm with a pushed update, which refreshes the state.
     */
    fun setNoiseControl(mode: NcMode, level: Int?)
}
