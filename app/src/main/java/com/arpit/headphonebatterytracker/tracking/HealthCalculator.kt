package com.arpit.headphonebatterytracker.tracking

import com.arpit.headphonebatterytracker.headphones.HeadphoneModel
import com.arpit.headphonebatterytracker.headphones.TRACKED_MODES
import com.arpit.headphonebatterytracker.headphones.TrackingMode
import kotlin.math.roundToInt

/** One stretch of use between two charges. */
data class DischargeCycle(
    val number: Int,
    val start: Long,
    val end: Long,
    val startBattery: Int,
    val endBattery: Int,
    val percentUsed: Int,
    val trackedHours: Double,
    val perMode: Map<TrackingMode, DrainStats>,
    /** How long 0–100% would last, expressed in hours of the reference mode. Null when the cycle is too short to judge. */
    val projectedNormalHours: Double?,
)

data class HealthReport(
    val cycles: List<DischargeCycle>,
    /** Total battery used / 100, e.g. 2.4 = the equivalent of 2.4 full charges. */
    val equivalentFullCycles: Double,
    /** Average runtime of the first 3 cycles with enough data (the baseline). Null until there are 3. */
    val baselineHours: Double?,
    /** Average runtime of the last (up to) 3 cycles with enough data, leaving out the baseline ones once there are more. */
    val recentHours: Double?,
    /** recentHours vs baselineHours, in %. Needs more than 3 usable cycles. */
    val healthVsBaseline: Int?,
    /** recentHours vs the company's claim for [referenceMode], in %. */
    val healthVsClaim: Int?,
    /** The company's claim for [referenceMode] (hours), or null when the model has no claim at all. */
    val claimNormalHours: Double?,
    /**
     * The mode all runtimes are expressed in: Normal when the company publishes a figure for it,
     * otherwise ANC (Bose and most earbuds publish only the ANC-on figure), otherwise Normal with no claim.
     */
    val referenceMode: TrackingMode,
    val usableCycles: Int,
    /** Battery a charge must use to be measured with the current battery source. */
    val minUsedPercent: Int,
    /** Assumptions the numbers rely on, shown to the user. */
    val notes: List<String>,
)

/**
 * Estimates battery health from logged samples. There is no real health reading from the headphones,
 * so this compares how long a full charge lasts now with how long it lasted at first.
 *
 * Time in different modes is converted to "Normal-mode equivalent" hours using the company claims
 * (e.g. Sony 40 h Normal / 30 h ANC: one ANC hour counts as 1.33 Normal hours), so cycles with
 * different mode mixes are comparable.
 */
object HealthCalculator {
    /** A cycle must use at least this much battery to be judged; less is too noisy. */
    const val MIN_USED_FOR_CYCLE = 30

    /** Same for Android's 10%-step readings, where rounding is a bigger share of the result. */
    const val MIN_USED_ANDROID = 50

    /** The first charges, averaged, are what later ones are compared with, so one odd day doesn't skew it. */
    const val BASELINE_CYCLES = 3

    /** A rise of at least this many % between samples means the headphones were charged. */
    private const val CHARGE_JUMP = 3

    /** Android reports in 10% steps, so only a jump of two steps is clearly a charge. */
    private const val CHARGE_JUMP_ANDROID = 15

    fun compute(samples: List<Sample>, model: HeadphoneModel?): HealthReport {
        val notes = mutableListOf<String>()
        val weights = modeWeights(model, notes)
        val withBattery = samples.filter { it.battery != null }

        // Split into cycles wherever the battery went up (= a charge happened between samples).
        val groups = mutableListOf<MutableList<Sample>>()
        for (s in withBattery) {
            val current = groups.lastOrNull()
            val prev = current?.lastOrNull()
            val jump = if (s.batterySource == Sample.SOURCE_ANDROID) CHARGE_JUMP_ANDROID else CHARGE_JUMP
            // Compare with the last reading from the same source, even if the other source reported in between.
            // Across sources, only a jump bigger than Android's 10% rounding is clearly a charge.
            val sameSource = current?.lastOrNull { it.batterySource == s.batterySource }
            val charged = (sameSource != null && s.battery!! >= sameSource.battery!! + jump) ||
                (prev != null && prev.batterySource != s.batterySource && s.battery!! >= prev.battery!! + CHARGE_JUMP_ANDROID)
            if (current == null || prev == null || charged) {
                groups += mutableListOf(s)
            } else {
                current += s
            }
        }

        val cycles = groups.filter { it.size >= 2 }.mapIndexed { i, group ->
            val perMode = DrainCalculator.compute(group)
            val used = perMode.values.sumOf { it.percentUsed }
            val hours = perMode.values.sumOf { it.hours }
            val normalHours = perMode.entries.sumOf { (mode, st) -> st.hours * (weights[mode] ?: 1.0) }
            DischargeCycle(
                number = i + 1,
                start = group.first().timestamp,
                end = group.last().timestamp,
                startBattery = group.first().battery!!,
                endBattery = group.last().battery!!,
                percentUsed = used,
                trackedHours = hours,
                perMode = perMode,
                projectedNormalHours = if (used >= minUsed(group)) normalHours * 100 / used else null,
            )
        }

        val usable = cycles.mapNotNull { it.projectedNormalHours }
        val baseline = if (usable.size >= BASELINE_CYCLES) usable.take(BASELINE_CYCLES).average() else null
        // Recent = the latest charges, not counting the baseline charges themselves (else wear looks smaller than it is).
        val recent = when {
            usable.isEmpty() -> null
            usable.size <= BASELINE_CYCLES -> usable.average()
            else -> usable.drop(BASELINE_CYCLES).takeLast(3).average()
        }
        val reference = referenceMode(model)
        val claim = model?.claimedHours?.get(reference)

        return HealthReport(
            cycles = cycles,
            equivalentFullCycles = cycles.sumOf { it.percentUsed } / 100.0,
            baselineHours = baseline,
            recentHours = recent,
            healthVsBaseline = if (usable.size > BASELINE_CYCLES && baseline != null && recent != null && baseline > 0) {
                (recent / baseline * 100).roundToInt()
            } else {
                null
            },
            healthVsClaim = if (claim != null && recent != null) (recent / claim * 100).roundToInt() else null,
            claimNormalHours = claim,
            referenceMode = reference,
            usableCycles = usable.size,
            minUsedPercent = minUsed(withBattery.takeLast(1)),
            notes = notes,
        )
    }

    private fun minUsed(samples: List<Sample>): Int =
        if (samples.any { it.batterySource == Sample.SOURCE_ANDROID }) MIN_USED_ANDROID else MIN_USED_FOR_CYCLE

    /** Normal if the company publishes a Normal figure, else ANC if it publishes that, else Normal (no claim). */
    fun referenceMode(model: HeadphoneModel?): TrackingMode {
        val claims = model?.claimedHours.orEmpty()
        return when {
            TrackingMode.NORMAL in claims -> TrackingMode.NORMAL
            TrackingMode.ANC in claims -> TrackingMode.ANC
            else -> TrackingMode.NORMAL
        }
    }

    /**
     * How many reference-mode hours one hour in each mode is worth, based on the company's claims.
     * With only one published figure every mode is weighted equally and the comparison is against that figure.
     */
    private fun modeWeights(model: HeadphoneModel?, notes: MutableList<String>): Map<TrackingMode, Double> {
        val claims = model?.claimedHours.orEmpty()
        val reference = referenceMode(model)
        val referenceClaim = claims[reference]
        if (referenceClaim == null) {
            notes += "There is no claimed battery life to compare with, so health is measured against your own first $BASELINE_CYCLES charges."
            return TRACKED_MODES.associateWith { 1.0 }
        }
        if (claims.size == 1) {
            notes += "There is one claimed figure (${reference.label}), so all modes are compared with it."
            return TRACKED_MODES.associateWith { 1.0 }
        }
        return TRACKED_MODES.associateWith { mode ->
            val claim = claims[mode] ?: claims[TrackingMode.ANC]?.also {
                if (mode == TrackingMode.AMBIENT) {
                    notes += "No official Ambient figure, so Ambient is assumed to use battery like ANC."
                }
            }
            if (claim != null && claim > 0) referenceClaim / claim else 1.0
        }
    }
}
