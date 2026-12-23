package com.arpit.headphonebatterytracker.sony

/**
 * Function codes Sony headphones advertise in their "support functions" reply, and which query each
 * one maps to. Written from the publicly documented protocol; only the codes this app uses are listed.
 */
object SonyCapabilities {
    // ---- v2 (WH-1000XM5 and newer, WF-1000XM4 and newer, LinkBuds…) ----
    const val V2_BATTERY = 0x20
    const val V2_BATTERY_LR = 0x21
    const val V2_BATTERY_CASE = 0x22
    const val V2_BATTERY_THRESHOLD = 0x28
    const val V2_BATTERY_LR_THRESHOLD = 0x29
    const val V2_BATTERY_CASE_THRESHOLD = 0x2A

    /** Noise-control function code → the "inquired type" byte to send with the 0x66 query. */
    val V2_NC_FUNCTION_TO_QUERY: Map<Int, Int> = mapOf(
        0x61 to 0x01, // NC on/off
        0x62 to 0x11, // NC on/off + ambient on/off
        0x63 to 0x12, // NC dual/single/off + ambient on/off
        0x64 to 0x13, // NC on/off + ambient level
        0x65 to 0x14, // NC dual/single/off + ambient level
        0x66 to 0x21, // ambient on/off only
        0x67 to 0x22, // ambient level only
        0x68 to 0x15, // mode NC/ASM, auto NC, ambient level
        0x6A to 0x16, // mode NC/ASM, dual/single NC, ambient level
        0x6B to 0x17, // mode NC/ASM, dual NC, ambient level (WH-1000XM5)
        0x6C to 0x18, // as 0x6B with NC test mode
        0x6D to 0x19, // as 0x6B with noise adaptation (WH-1000XM6)
    )

    /** Preferred order when a device advertises several (the richest first). */
    val V2_NC_PREFERENCE = listOf(0x6D, 0x6C, 0x6B, 0x6A, 0x68, 0x65, 0x64, 0x63, 0x62, 0x61, 0x67, 0x66)

    // ---- v1 (WH-1000XM4 and older, WF-1000XM3, WF-SP800N, WI-…) ----
    const val V1_BATTERY = 0x11
    const val V1_BATTERY_LR = 0x15
    const val V1_BATTERY_CASE = 0x18
    const val V1_NC = 0x61
    const val V1_NC_AND_ASM = 0x62
    const val V1_ASM = 0x63
    val V1_NC_FUNCTIONS = setOf(V1_NC, V1_NC_AND_ASM, V1_ASM)
}
