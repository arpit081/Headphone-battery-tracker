package com.arpit.headphonebatterytracker

import com.arpit.headphonebatterytracker.headphones.HeadphoneCatalog
import com.arpit.headphonebatterytracker.headphones.HeadphoneMonitor
import com.arpit.headphonebatterytracker.headphones.LiveReadings
import com.arpit.headphonebatterytracker.headphones.TrackingMode
import com.arpit.headphonebatterytracker.link.LinkState
import com.arpit.headphonebatterytracker.link.NcMode
import com.arpit.headphonebatterytracker.opo.OpoLink
import com.arpit.headphonebatterytracker.opo.OpoModeCodes
import com.arpit.headphonebatterytracker.sony.SonyFrame
import com.arpit.headphonebatterytracker.tracking.HealthCalculator
import com.arpit.headphonebatterytracker.tracking.Sample
import com.arpit.headphonebatterytracker.ui.AppVisibility
import com.arpit.headphonebatterytracker.ui.home.parseHours
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackingLogicTest {
    private val android = Sample.SOURCE_ANDROID

    private fun sample(minute: Int, battery: Int, source: String = Sample.SOURCE_HEADPHONES) = Sample(
        timestamp = minute * 60_000L, device = "x", battery = battery, batterySource = source,
        mode = TrackingMode.ANC, volume = 5, volumeMax = 15, volumeSource = "stream",
    )

    private fun cycles(vararg samples: Sample) = HealthCalculator.compute(samples.toList(), null).cycles.size

    @Test
    fun chargeIsFoundWhenTheBatterySourceSwitches() {
        // Big charge, seen first by Android.
        assertEquals(2, cycles(sample(0, 21), sample(5, 20), sample(100, 100, android), sample(102, 98), sample(107, 97)))
        // Small charge, hidden behind one Android reading.
        assertEquals(2, cycles(sample(0, 61), sample(5, 60), sample(100, 70, android), sample(102, 70), sample(107, 69)))
    }

    @Test
    fun androidRoundingIsNotACharge() {
        assertEquals(1, cycles(sample(0, 62), sample(5, 61), sample(10, 70, android), sample(12, 61), sample(17, 60)))
    }

    @Test
    fun autoModeFallsBackOnlyOnceTheHeadphonesAnswered() {
        val anc = TrackingMode.ANC
        assertNull(LiveReadings.fallbackMode(null, anc))
        assertNull(LiveReadings.fallbackMode(LinkState(hasNoiseControl = true), anc))
        assertEquals(TrackingMode.NORMAL, LiveReadings.fallbackMode(LinkState(hasNoiseControl = false), anc))
        assertEquals(anc, LiveReadings.fallbackMode(LinkState(hasNoiseControl = true, modeUnreadable = true), anc))
    }

    @Test
    fun secondPairWithTheSameNameGetsItsOwnStableName() {
        val a = "AA:BB:CC:DD:EE:01"
        val b = "AA:BB:CC:DD:EE:02"
        assertEquals("XM5", HeadphoneMonitor.uniqueName("XM5", a, emptyMap<String, String>()))
        assertEquals("XM5 (EE:02)", HeadphoneMonitor.uniqueName("XM5", b, mapOf(a to "XM5")))
        val saved = mapOf(a to "XM5", b to "XM5 (EE:02)")
        assertEquals("XM5", HeadphoneMonitor.uniqueName("XM5", a, saved))
        assertEquals("XM5 (EE:02)", HeadphoneMonitor.uniqueName("XM5", b, saved))
        assertEquals("Mine", HeadphoneMonitor.uniqueName("Mine", a, saved)) // renamed
    }

    @Test
    fun sonyFrameSurvivesEscaping() {
        val payload = byteArrayOf(0x3C, 0x3D, 0x3E, 0x11, -1)
        val frame = SonyFrame.encode(SonyFrame.TYPE_COMMAND_1, 1, payload)
        assertArrayEquals(payload, SonyFrame.decode(frame.copyOfRange(1, frame.size - 1))!!.payload)
    }

    /** Charges that each go from 100% down by [used]% at the given full-charge runtime, one per 2 days. */
    private fun charges(runtimes: List<Int>, used: Int = 40, source: String = Sample.SOURCE_HEADPHONES) =
        runtimes.flatMapIndexed { i, hours ->
            // One reading per 10 minutes; whole percents, like the headphones send.
            val minutes = hours * 60 * used / 100
            (0..minutes step 10).map { m -> sample(i * 2880 + m, 100 - m * 100 / (hours * 60), source) }
        }

    @Test
    fun healthComparesWithTheAverageOfTheFirstThreeCharges() {
        val learning = HealthCalculator.compute(charges(listOf(30, 20, 40)).dropLast(200), null)
        assertNull(learning.healthVsBaseline)
        val three = HealthCalculator.compute(charges(listOf(20, 30, 40)), null)
        assertEquals(3, three.usableCycles)
        assertEquals(30.0, three.baselineHours!!, 1.0)
        assertNull(three.healthVsBaseline)
        val five = HealthCalculator.compute(charges(listOf(20, 30, 40, 15, 15)), null)
        assertEquals(50.0, five.healthVsBaseline!!.toDouble(), 3.0)
    }

    @Test
    fun coarseAndroidReadingsNeedMoreBatteryUsed() {
        assertEquals(1, HealthCalculator.compute(charges(listOf(20), used = 40), null).usableCycles)
        val android = HealthCalculator.compute(charges(listOf(20), used = 40, source = android), null)
        assertEquals(0, android.usableCycles)
        assertEquals(HealthCalculator.MIN_USED_ANDROID, android.minUsedPercent)
    }

    @Test
    fun namesMatchTheRightModelOnly() {
        fun id(name: String) = HeadphoneCatalog.match(name)?.id
        assertEquals("sony_wh1000xm5", id("LE_WH-1000XM5"))
        assertEquals("sony_wh1000xm5", id("WH-1000XM5 (EE:02)"))
        assertEquals("sony_linkbuds_s", id("LinkBuds S"))
        assertEquals("sony_linkbuds", id("LinkBuds"))
        assertEquals("bose_qc35", id("Bose QuietComfort 35 II"))
        assertEquals("bose_qc_ultra_2", id("Bose QC Ultra Headphones 2"))
        assertNull(id("ULT WEAR 2"))
        assertNull(id("Some Other Buds"))
        assertEquals("samsung_galaxy_buds2_pro", id("Galaxy Buds2 Pro (1A2B)"))
        assertEquals("samsung_galaxy_buds2", id("Galaxy Buds2 (1A2B)"))
        assertEquals("realme_buds_air_3s", id("realme Buds Air 3S"))
        assertEquals("nothing_ear_(a)", id("Nothing ear (a)"))
        assertEquals("boat_airdopes_141", id("boAt Airdopes 141"))
        assertEquals("marshall_monitor_iii_a.n.c.", id("MONITOR III A.N.C."))
        assertNull(id("Nothing Ear (stick)"))
        assertNull(id("Sam's AirPods Pro")) // every generation shares this name
    }

    @Test
    fun everyListedModelMatchesItsOwnNames() {
        assertEquals(HeadphoneCatalog.models.size, HeadphoneCatalog.models.map { it.id }.toSet().size)
        for (model in HeadphoneCatalog.models) for (hours in model.claimedHours.values) assert(hours in 1.0..150.0)
        for (model in HeadphoneCatalog.models) for (name in model.nameMatches) {
            assertEquals(name, model.id, HeadphoneCatalog.match(name)?.id)
        }
    }

    @Test
    fun typedHoursReplaceTheListAndAreChecked() {
        assertEquals(7.5, parseHours(" 7,5 ")!!, 0.0)
        for (bad in listOf("", "abc", "0", "-3", "900", "NaN")) assertNull(bad, parseHours(bad))
        val mine = HeadphoneCatalog.unknown("X").withUserClaim(mapOf(TrackingMode.ANC to 6.0))
        assertEquals(TrackingMode.ANC, HealthCalculator.referenceMode(mine))
        assertEquals(mapOf(TrackingMode.ANC to 6.0), mine.claimedHours)
    }

    @Test
    fun noiseModeCodesDependOnTheModel() {
        val nord = OpoModeCodes.forName("OnePlus Nord Buds 3 Pro") // replies seen on the real buds
        assertEquals(NcMode.AMBIENT to null, nord.decode(0x04))
        assertEquals(NcMode.NOISE_CANCELLING to OpoLink.ANC_DEEP, nord.decode(0x10))
        assertNull(nord.decode(0x00))
        val realme = OpoModeCodes.forName("realme Buds Air 3S")
        assertEquals(NcMode.AMBIENT to null, realme.decode(0x02))
        assertEquals(NcMode.NOISE_CANCELLING to OpoLink.ANC_MILD, realme.decode(0x04))
        assertEquals(OpoModeCodes.SIMPLE, OpoModeCodes.forName("OnePlus Nord Buds 3"))
        for (codes in OpoModeCodes.entries) {
            assertEquals(NcMode.OFF, codes.decode(codes.encode(NcMode.OFF, null))?.first)
            assertEquals(NcMode.AMBIENT, codes.decode(codes.encode(NcMode.AMBIENT, null))?.first)
            assertEquals(NcMode.NOISE_CANCELLING, codes.decode(codes.encode(NcMode.NOISE_CANCELLING, null))?.first)
        }
    }

    @Test
    fun appStaysVisibleWhenItsActivityIsReplaced() {
        AppVisibility.onStart()
        AppVisibility.onStart() // the new activity
        AppVisibility.onStop() // the old one
        assertEquals(true, AppVisibility.visible.value)
        AppVisibility.onStop()
        assertEquals(false, AppVisibility.visible.value)
    }
}
