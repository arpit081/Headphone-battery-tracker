package com.arpit.headphonebatterytracker.headphones

import com.arpit.headphonebatterytracker.link.LinkKind

/**
 * A product photo in app/src/main/assets. Cup positions are fractions of the image size, measured on
 * the photo (kept for future per-cup effects).
 */
data class PhotoSpec(
    val assetPath: String,
    val leftCup: Pair<Float, Float>,
    /** Half the left cup's width as a fraction of the image width. */
    val leftCupRadius: Float,
    val rightCup: Pair<Float, Float>,
    val rightCupRadius: Float,
)

/** Which drawing the home screen uses for a model. */
enum class Illustration { GENERIC, OVER_EAR, EARBUDS }

/** How much the automatic (protocol) support for a model has been verified. */
enum class SupportStatus(val label: String) {
    TESTED("Tested"),
    EXPECTED("Expected to work"),
    UNKNOWN("Untested"),
}

/**
 * A headphone model the app knows about.
 * [claimedHours] holds the manufacturer's battery claim per mode; a missing mode means
 * there is no official figure (see missingdata.md). For earbuds the figures are for the buds alone.
 */
data class HeadphoneModel(
    val id: String,
    val displayName: String,
    val brand: String,
    val nameMatches: List<String>,
    val claimedHours: Map<TrackingMode, Double>,
    val claimSource: String,
    /** Manufacturer's total with the charging case (earbuds only), when published. */
    val claimedHoursWithCase: Double? = null,
    /** Which manufacturer control channel gives live battery and ANC/Ambient mode, if any. */
    val liveLink: LinkKind? = null,
    val support: SupportStatus = SupportStatus.UNKNOWN,
    val illustration: Illustration = Illustration.GENERIC,
    /** Real photo shown on the home screen when the file exists; otherwise [illustration] is drawn. */
    val photo: PhotoSpec? = null,
    /** True when [claimedHours] was typed in by the user. */
    val userClaim: Boolean = false,
    /** True only when the company's own page was checked and gives no battery figure. */
    val noClaimPublished: Boolean = false,
) {
    /** Puts the hours the user typed in (if any) in place of the listed ones. */
    fun withUserClaim(hours: Map<TrackingMode, Double>): HeadphoneModel =
        if (hours.isEmpty()) this else copy(claimedHours = hours, userClaim = true, noClaimPublished = false)
}

object HeadphoneCatalog {
    private const val UNKNOWN_BRAND = "the company"
    private const val SONY = "Sony"
    private const val BOSE = "Bose"

    private fun sony(
        id: String,
        name: String,
        matches: List<String>,
        anc: Double?,
        normal: Double?,
        source: String,
        withCase: Double? = null,
        illustration: Illustration,
        support: SupportStatus = SupportStatus.EXPECTED,
        photo: PhotoSpec? = null,
    ) = HeadphoneModel(
        id = id,
        displayName = "$SONY $name",
        brand = SONY,
        nameMatches = matches,
        claimedHours = buildMap {
            if (anc != null) put(TrackingMode.ANC, anc)
            if (normal != null) put(TrackingMode.NORMAL, normal)
        },
        claimSource = source,
        claimedHoursWithCase = withCase,
        liveLink = LinkKind.SONY,
        support = support,
        illustration = illustration,
        photo = photo,
    )

    private fun bose(
        id: String,
        name: String,
        matches: List<String>,
        anc: Double?,
        normal: Double?,
        source: String,
        withCase: Double? = null,
        illustration: Illustration,
        support: SupportStatus = SupportStatus.EXPECTED,
    ) = HeadphoneModel(
        id = id,
        displayName = "$BOSE $name",
        brand = BOSE,
        nameMatches = matches,
        claimedHours = buildMap {
            if (anc != null) put(TrackingMode.ANC, anc)
            if (normal != null) put(TrackingMode.NORMAL, normal)
        },
        claimSource = source,
        claimedHoursWithCase = withCase,
        liveLink = LinkKind.BOSE,
        support = support,
        illustration = illustration,
    )

    val models: List<HeadphoneModel> = listOf(
        // ======== Bose (figures are with noise cancelling on unless noted) ========
        bose(
            "bose_qc_ultra_2", "QuietComfort Ultra Headphones (2nd Gen)", listOf("QC Ultra 2 HP", "QC Ultra Headphones 2", "QuietComfort Ultra Headphones 2"),
            anc = 30.0, normal = null,
            source = "https://betanews.com/article/bose-releases-second-gen-quietcomfort-ultra-headphones-with-lossless-audio-and-longer-battery-life",
            illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_qc_ultra", "QuietComfort Ultra Headphones", listOf("QC Ultra Headphones", "QuietComfort Ultra Headphones"),
            anc = null, normal = 24.0, source = "https://www.bose.com/pressroom/bose-announces-new-quietcomfort-ultra-headphones-and-earbuds", illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_qc_headphones", "QuietComfort Headphones", listOf("QuietComfort Headphones", "Bose QC Headphones"),
            anc = 24.0, normal = null,
            source = "https://www.tomsguide.com/face-off/bose-quietcomfort-headphones-vs-bose-700", illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_qc45", "QuietComfort 45", listOf("QC45", "QuietComfort 45"), anc = 24.0, normal = null,
            source = "https://www.whathifi.com/news/bose-quietcomfort-45-headphones-promise-24-hour-battery-and-better-anc",
            illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_nc700", "Noise Cancelling Headphones 700", listOf("NC 700", "NC700", "Headphones 700"), anc = 20.0, normal = null,
            source = "https://tomsguide.com/face-off/bose-700-vs-qc-35-II", illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_qc35", "QuietComfort 35 / 35 II", listOf("QC35", "QuietComfort 35", "QC35 II", "QuietComfort 35 II"), anc = 20.0, normal = 40.0,
            source = "https://tomsguide.com/face-off/bose-700-vs-qc-35-II", illustration = Illustration.OVER_EAR,
        ),
        bose(
            "bose_qc_ultra_earbuds_2", "QuietComfort Ultra Earbuds (2nd Gen)", listOf("QC Ultra Earbuds 2", "QuietComfort Ultra Earbuds 2"),
            anc = 6.0, normal = null, withCase = 24.0,
            source = "https://www.theshortcut.com/p/bose-quietcomfort-ultra-2nd-gen-review", illustration = Illustration.EARBUDS,
        ),
        bose(
            "bose_qc_ultra_earbuds", "QuietComfort Ultra Earbuds", listOf("QC Ultra Earbuds", "QuietComfort Ultra Earbuds"),
            anc = null, normal = 6.0, withCase = 24.0, source = "https://www.bose.com/pressroom/bose-announces-new-quietcomfort-ultra-headphones-and-earbuds", illustration = Illustration.EARBUDS,
        ),
        bose(
            "bose_qc_earbuds_2", "QuietComfort Earbuds II", listOf("QC Earbuds II", "QuietComfort Earbuds II"),
            anc = null, normal = 6.0, withCase = 24.0, source = "https://www.bose.com/p/accessories/charging-case--quietcomfort-earbuds-ii/CMWB-QCEARBII-CASEPWR.html", illustration = Illustration.EARBUDS,
        ),
        bose(
            "bose_qc_earbuds", "QuietComfort Earbuds", listOf("QC Earbuds", "QuietComfort Earbuds"),
            anc = null, normal = null, source = "", illustration = Illustration.EARBUDS,
        ),
        bose(
            "bose_ultra_open", "Ultra Open Earbuds", listOf("Ultra Open"), anc = null, normal = null, source = "",
            illustration = Illustration.EARBUDS,
        ),

        // ======== Sony ========
        // ---- Over-ear ----
        sony(
            "sony_wh1000xm6", "WH-1000XM6", listOf("WH-1000XM6"), anc = 30.0, normal = 40.0,
            source = "https://www.sony.com.au/headphones/products/wh-1000xm6/spec", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_wh1000xm5", "WH-1000XM5", listOf("WH-1000XM5"), anc = 30.0, normal = 40.0,
            source = "https://www.androidcentral.com/audio/sony-wh-1000xm5-launch", illustration = Illustration.OVER_EAR,
            support = SupportStatus.TESTED,
            // Three-quarter view; positions measured on photos/xm5.png after trimming to 194×298.
            photo = PhotoSpec(
                assetPath = "headphones/wh1000xm5.png",
                leftCup = 0.19f to 0.72f,
                leftCupRadius = 0.23f,
                rightCup = 0.63f to 0.79f,
                rightCupRadius = 0.36f,
            ),
        ),
        sony(
            "sony_wh1000xm4", "WH-1000XM4", listOf("WH-1000XM4"), anc = 30.0, normal = 38.0,
            source = "https://www.sony.co.in/electronics/headband-headphones/wh-1000xm4/specifications", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_wh1000xm3", "WH-1000XM3", listOf("WH-1000XM3"), anc = 30.0, normal = 38.0,
            source = "https://www.sony.ie/electronics/headband-headphones/wh-1000xm3/specifications", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_wh1000xm2", "WH-1000XM2", listOf("WH-1000XM2"), anc = 30.0, normal = 38.0,
            source = "https://www.sony.com/electronics/support/wireless-headphones-bluetooth-headphones/wh-1000xm2/specifications", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_ult_wear", "ULT WEAR", listOf("ULT WEAR", "WH-ULT900N"), anc = 30.0, normal = 50.0,
            source = "https://www.sony.com.au/headphones/products/ult-wear/spec", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_whch720n", "WH-CH720N", listOf("WH-CH720N"), anc = 35.0, normal = 50.0,
            source = "https://www.sony-asia.com/headphones/products/wh-ch720n/spec", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_whch710n", "WH-CH710N", listOf("WH-CH710N"), anc = 35.0, normal = 45.0,
            source = "https://www.manualowl.com/m/Sony/WH-CH710N/Manual/540223?page=1", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_whxb910n", "WH-XB910N", listOf("WH-XB910N"), anc = 30.0, normal = 50.0,
            source = "https://www.sony.com/electronics/support/wireless-headphones-bluetooth-headphones/wh-xb910n/specifications", illustration = Illustration.OVER_EAR,
        ),
        sony(
            "sony_whch520", "WH-CH520", listOf("WH-CH520"), anc = null, normal = 50.0,
            source = "https://electronics.sony.com/audio/headphones/headband/p/whch520-b", illustration = Illustration.OVER_EAR,
        ),

        // ---- Earbuds (figures are for the buds alone) ----
        sony(
            "sony_wf1000xm6", "WF-1000XM6", listOf("WF-1000XM6"), anc = 8.0, normal = 12.0,
            source = "https://www.sony-asia.com/headphones/products/wf-1000xm6/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wf1000xm5", "WF-1000XM5", listOf("WF-1000XM5"), anc = 8.0, normal = 12.0,
            source = "https://www.sony.ie/headphones/products/wf-1000xm5/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wf1000xm4", "WF-1000XM4", listOf("WF-1000XM4"), anc = 8.0, normal = 12.0, withCase = 36.0,
            source = "https://www.sony.com/electronics/support/wireless-headphones-bluetooth-headphones/wf-1000xm4/specifications", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wf1000xm3", "WF-1000XM3", listOf("WF-1000XM3"), anc = 6.0, normal = 8.0, withCase = 24.0,
            source = "https://manualmachine.com/sony/wf1000xm3/16693552-specification-sheet", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_linkbuds_s", "LinkBuds S", listOf("LinkBuds S", "WF-LS900N"), anc = 6.0, normal = 9.0, withCase = 20.0,
            source = "https://fullspecs.net/wireless-headphone/sony/linkbuds-s-wf-ls900n-specifications/", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_linkbuds_fit", "LinkBuds Fit", listOf("LinkBuds Fit", "WF-LS910N"), anc = 5.5, normal = 8.0,
            source = "https://sony.com.tw/en/headphones/products/linkbuds-fit/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_linkbuds_open", "LinkBuds Open", listOf("LinkBuds Open", "WF-L910"), anc = null, normal = 8.0,
            source = "https://www.sony-asia.com/headphones/products/wf-l910/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_linkbuds", "LinkBuds", listOf("LinkBuds", "WF-L900"), anc = null, normal = 5.5, withCase = 17.5,
            source = "https://www.sony.co.uk/electronics/truly-wireless/wf-l900?cid=sco-eu-38570", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wfc710n", "WF-C710N", listOf("WF-C710N"), anc = 8.5, normal = 12.0,
            source = "https://www.sony.com.au/headphones/products/wf-c710n/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wfc700n", "WF-C700N", listOf("WF-C700N"), anc = 7.5, normal = 10.0,
            source = "https://www.sony-asia.com/headphones/products/wf-c700n/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wfc510", "WF-C510", listOf("WF-C510"), anc = null, normal = 11.0,
            source = "https://www.sony-asia.com/headphones/products/wf-c510/spec", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wfc500", "WF-C500", listOf("WF-C500"), anc = null, normal = 10.0, withCase = 20.0,
            source = "https://www.sony-asia.com/electronics/truly-wireless/wf-c500/specifications", illustration = Illustration.EARBUDS,
        ),
        sony(
            "sony_wfsp800n", "WF-SP800N", listOf("WF-SP800N"), anc = 9.0, normal = 13.0, withCase = 26.0,
            source = "https://www.sony.com/electronics/support/wireless-headphones-bluetooth-headphones/wf-sp800n/specifications", illustration = Illustration.EARBUDS,
        ),

        // ---- Neckband ----
        sony(
            "sony_wic100", "WI-C100", listOf("WI-C100"), anc = null, normal = 25.0,
            source = "https://www.sony-asia.com/electronics/support/wireless-headphones-bluetooth-headphones/wi-c100/specifications", illustration = Illustration.GENERIC,
        ),
        sony(
            "sony_wisp600n", "WI-SP600N", listOf("WI-SP600N"), anc = 6.0, normal = 7.5,
            source = "https://helpguide.sony.net/mdr/wisp600n/v1/en/contents/TP0001613495.html", illustration = Illustration.GENERIC,
        ),
    ) + OTHER_BRAND_MODELS

    /** Longest match wins, so "LinkBuds S" beats "LinkBuds". */
    fun match(deviceName: String): HeadphoneModel? {
        val name = simplify(deviceName.trim().replace(ADDRESS_SUFFIX, ""))
        return models
            .mapNotNull { model ->
                model.nameMatches.map(::simplify).filter { isSameModel(name, it) }.maxOfOrNull { it.length }?.let { model to it }
            }
            .maxByOrNull { it.second }
            ?.first
    }

    /** "Galaxy Buds2 Pro (1A2B)" or "XM5 (EE:02)": part of the address, not of the model name. */
    private val ADDRESS_SUFFIX = Regex("\\s*\\([0-9A-Fa-f]{2}:?[0-9A-Fa-f]{2}\\)$")

    /** What follows the name when it is really a different model: "Buds 3" + "Pro", "Airdopes 141" + "ANC". */
    private val OTHER_VARIANT =
        Regex("^(pro|plus|\\+|max|ultra|lite|anc|nc|se|fe|neo|mini|ii|gen|elite|prime|active|air|clip|open|fit|stick|core|sport|v?\\d|[a-z]$)")

    private fun simplify(s: String) = s.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() || it == '+' }

    private fun isSameModel(name: String, match: String): Boolean {
        val at = name.indexOf(match)
        return at >= 0 && !OTHER_VARIANT.containsMatchIn(name.substring(at + match.length))
    }

    /** Placeholder for any other headphones, so they still get health from the user's own charges. */
    fun unknown(name: String): HeadphoneModel = HeadphoneModel(
        id = "unknown",
        displayName = name,
        brand = UNKNOWN_BRAND,
        nameMatches = emptyList(),
        claimedHours = emptyMap(),
        claimSource = "",
    )

    /**
     * A placeholder for Sony headphones that speak the protocol but aren't in the list, so they still get
     * live battery and mode. [name] is what the headphones call themselves.
     */
    fun unknownSony(name: String): HeadphoneModel = HeadphoneModel(
        id = "sony_unknown",
        displayName = "Sony $name",
        brand = SONY,
        nameMatches = emptyList(),
        claimedHours = emptyMap(),
        claimSource = "",
        liveLink = LinkKind.SONY,
        support = SupportStatus.UNKNOWN,
    )

    /** Same for realme / OPPO / OnePlus earbuds (one shared protocol) that aren't listed. */
    fun unknownOpo(name: String): HeadphoneModel = HeadphoneModel(
        id = "opo_unknown",
        displayName = name,
        brand = when {
            name.startsWith("OPPO", ignoreCase = true) -> "OPPO"
            name.startsWith("OnePlus", ignoreCase = true) || name.startsWith("Nord", ignoreCase = true) -> "OnePlus"
            else -> "realme"
        },
        nameMatches = emptyList(),
        claimedHours = emptyMap(),
        claimSource = "",
        liveLink = LinkKind.OPO,
        support = SupportStatus.UNKNOWN,
        illustration = Illustration.EARBUDS,
    )

    /** Same for Bose headphones that advertise the BMAP service but aren't listed. */
    fun unknownBose(name: String): HeadphoneModel = HeadphoneModel(
        id = "bose_unknown",
        displayName = name,
        brand = BOSE,
        nameMatches = emptyList(),
        claimedHours = emptyMap(),
        claimSource = "",
        liveLink = LinkKind.BOSE,
        support = SupportStatus.UNKNOWN,
    )
}
