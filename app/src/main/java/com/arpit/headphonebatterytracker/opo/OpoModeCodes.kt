package com.arpit.headphonebatterytracker.opo

import com.arpit.headphonebatterytracker.link.NcMode

/**
 * The noise-mode codes differ between models: 0x04 is mild ANC on realme but transparency on most OnePlus / OPPO buds.
 * Strengths are always the `OpoLink.ANC_*` constants outside this file; the tables translate them to the model's codes.
 * Tables from red352/web-buds and chirag3082/nordbuds; OPLUS confirmed on a Nord Buds 3 Pro.
 */
internal enum class OpoModeCodes(
    private val off: Int,
    private val transparency: Int,
    private val anc: Int,
    private val strengths: Map<Int, Int>,
    /** Codes the buds can report besides the ones above. */
    private val alsoReported: Map<Int, NcMode> = emptyMap(),
) {
    /** realme, and the first OnePlus / OPPO flagships. */
    REALME(
        off = 0x01, transparency = 0x02, anc = 0x08,
        strengths = listOf(OpoLink.ANC_MILD, OpoLink.ANC_MODERATE, OpoLink.ANC_DEEP, OpoLink.ANC_ADAPTIVE).associateWith { it },
    ),

    /** Most OnePlus / OPPO earbuds. 0x02 means "ANC at the last strength" and is never reported back. */
    OPLUS(
        off = 0x01, transparency = 0x04, anc = 0x02,
        strengths = mapOf(
            OpoLink.ANC_DEEP to 0x10, OpoLink.ANC_MODERATE to 0x20, OpoLink.ANC_MILD to 0x40, OpoLink.ANC_ADAPTIVE to 0x80,
        ),
        alsoReported = mapOf(0x08 to NcMode.OFF, 0x100 to NcMode.AMBIENT, 0x200 to NcMode.AMBIENT, 0x800 to NcMode.NOISE_CANCELLING),
    ),

    /** Simpler models: ANC is on or off, without strengths. */
    SIMPLE(
        off = 0x02, transparency = 0x04, anc = 0x01,
        strengths = emptyMap(),
        alsoReported = mapOf(0x08 to NcMode.AMBIENT),
    );

    fun encode(mode: NcMode, strength: Int?): Int = when (mode) {
        NcMode.OFF -> off
        NcMode.AMBIENT -> transparency
        NcMode.NOISE_CANCELLING -> strengths[strength] ?: anc
    }

    /** Mode and strength for a reported code; null when this table doesn't know it. */
    fun decode(code: Int): Pair<NcMode, Int?>? {
        val strength = strengths.entries.firstOrNull { it.value == code }?.key
        return when {
            code == off -> NcMode.OFF to null
            code == transparency -> NcMode.AMBIENT to null
            strength != null || code == anc -> NcMode.NOISE_CANCELLING to strength
            else -> alsoReported[code]?.let { it to null }
        }
    }

    companion object {
        private val REALME_CODED = setOf("oneplusbudspro", "oneplusbudsz2", "oppoencox")
        private val SIMPLE_CODED = setOf(
            "oneplusnordbuds2", "oneplusnordbuds3", "oneplusbudsace", "oneplusbudsace2", "oneplusbulletswirelessz2anc",
            "oppoencofree2", "oppoencofree2i", "oppoencoair2pro", "oppoencorpro", "oppoencoair4", "oppoencoair4s",
            "oppoencobuds3pro+", "oppoencom33",
        )

        fun forName(name: String?): OpoModeCodes {
            val key = name.orEmpty().lowercase().filterNot { it.isWhitespace() }
            return when {
                key in REALME_CODED -> REALME
                key in SIMPLE_CODED -> SIMPLE
                key.startsWith("oneplus") || key.startsWith("oppo") -> OPLUS
                else -> REALME
            }
        }
    }
}
