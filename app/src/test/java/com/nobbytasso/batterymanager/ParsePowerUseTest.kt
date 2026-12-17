package com.nobbytasso.batterymanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsePowerUseTest {

    private fun parse(text: String) = BatteryRepo.parsePowerUse(text.lineSequence())

    @Test
    fun singleLineFormat() {
        val dump = """
            |Statistics since last charge:
            |  System starts: 0
            |
            |  Estimated power use (mAh):
            |    Capacity: 4614, Computed drain: 812, actual drain: 784-830
            |    Global
            |      screen: 310 apps: 0.00 duration: 2h 3m 4s 5ms
            |      cpu: 120 apps: 118 duration: 5h 0m 0s 0ms
            |    UID u0a215: 30.2 fg: 15.1 bg: 2.30 ( screen=10.3 cpu=12.0 wifi=7.90 )
            |    UID 1000: 44.5 ( cpu=40.1 sensors=4.40 )
            |    UID 0: 12.0 ( cpu=12.0 )
            |    UID u10a33: 1.50 ( cpu=1.50 )
            |    UID u0i12: 0.5 ( cpu=0.5 )
            |
            |  All kernel wake locks:
            |    UID u0a999: 99.9 ( should=not be read )
        """.trimMargin()
        val r = parse(dump)

        assertEquals(30.2, r.getValue(10215).mah, 1e-9)
        assertTrue(r.getValue(10215).detail.contains("screen=10.3"))
        assertEquals(44.5, r.getValue(1000).mah, 1e-9)
        assertEquals(12.0, r.getValue(0).mah, 1e-9)
        // user 10 の app 33
        assertEquals(1.5, r.getValue(1010033).mah, 1e-9)
        // isolated UID と、セクション外の行は読まない
        assertEquals(4, r.size)
        assertFalse(r.containsKey(10999))
    }

    @Test
    fun legacyFormat() {
        val dump = """
            |  Estimated power use (mAh):
            |    Capacity: 3000, Computed drain: 500, actual drain: 480-510
            |    Screen: 200 Excluded from smearing
            |    Uid u0a120: 55.5 ( cpu=40.0 wake=15.5 ) Including smearing: 70.1 ( screen=14.6 )
            |    Uid 1000: 20.0 ( cpu=20.0 )
            |    Idle: 10.0 Excluded from smearing
            |
        """.trimMargin()
        val r = parse(dump)

        assertEquals(2, r.size)
        assertEquals(55.5, r.getValue(10120).mah, 1e-9)
        assertTrue(r.getValue(10120).detail.contains("Including smearing"))
        assertEquals(20.0, r.getValue(1000).mah, 1e-9)
    }

    @Test
    fun multiLineBreakdown() {
        val dump = """
            |  Estimated power use (mAh):
            |    Capacity: 5000, Computed drain: 900, actual drain: 850-900
            |    Global
            |      screen: 400
            |    UID u0a77: 12.5 fg: 10.0 bg: 2.50
            |      screen=6.00 cpu=4.00
            |      wifi=2.50
            |    UID u0a78: 3.25
            |      cpu=3.25
            |
        """.trimMargin()
        val r = parse(dump)

        assertEquals(2, r.size)
        assertEquals(12.5, r.getValue(10077).mah, 1e-9)
        val detail = r.getValue(10077).detail
        assertTrue(detail.contains("fg: 10.0"))
        assertTrue(detail.contains("screen=6.00 cpu=4.00"))
        assertTrue(detail.contains("wifi=2.50"))
        assertFalse(detail.contains("cpu=3.25"))
        assertEquals("cpu=3.25", r.getValue(10078).detail)
    }

    /** Pixel 11 Pro (Android 17) の実出力に基づく。UID 行が見出しと同じインデントになる */
    @Test
    fun uidAtHeaderIndent() {
        val dump = """
            |  Estimated power use (mAh):
            |    Capacity: 4822, Computed drain: 3213, actual drain: 3213
            |    Global
            |    screen: 470 apps: 470
            |    cpu: 867 apps: 891 duration: 17h 2m 31s 305ms 
            |      (on battery, screen on)
            |      screen: 192 apps: 192
            |  UID u0a303: 538 fg: 0.0123 (2s 901ms) bg: 187 (2h 8m 55s 162ms)
            |      screen=0.0692 cpu=4.08 mobile_radio=512
            |      (on battery, screen on) screen=0.0692 cpu=1.84
            |  UID 1000: 129 bg: 129
            |      cpu=129
            |  UID -5: 3.00
            |      cpu=3.00
            |  UID 0: 70.4 bg: 70.4
            |
            |  Per-app mobile ms per packet:
            |    Uid 1001: 560 (66 packets over 36s 959ms) 22x
        """.trimMargin()
        val r = parse(dump)

        assertEquals(setOf(10303, 1000, 0), r.keys)
        assertEquals(538.0, r.getValue(10303).mah, 1e-9)
        assertTrue(r.getValue(10303).detail.contains("mobile_radio=512"))
        assertEquals("bg: 129\ncpu=129", r.getValue(1000).detail)
        assertEquals(70.4, r.getValue(0).mah, 1e-9)
    }

    /** 電源状態別の行から、電池駆動中の分だけを合計する */
    @Test
    fun onBatteryPower() {
        val dump = """
            |  Estimated power use (mAh):
            |    Global
            |      (on battery, screen on)
            |      cpu: 238 apps: 239 duration: 2h 56m 32s 737ms 
            |  UID 1000: 129 bg: 129
            |      cpu=99.6 cpu:bg=99.6 camera=24.2 (39s 881ms) camera:bg=24.2 (39s 881ms)
            |      (on battery, screen on) cpu=27.1 cpu:bg=27.1 camera=3.91 (13s 681ms) camera:bg=3.91 (13s 681ms)
            |      (on battery, screen off/doze) cpu=43.2 cpu:bg=43.2 camera=15.0 (22s 493ms) camera:bg=15.0 (22s 493ms)
            |      (not on battery, screen on) cpu=29.3 cpu:bg=29.3 camera=5.29 (3s 707ms) camera:bg=5.29 (3s 707ms)
            |  UID u0a10: 2.00 bg: 2.00
            |      wifi=2.00 wifi:bg=2.00
            |      (not on battery, screen on) wifi=2.00 wifi:bg=2.00
            |  UID u0a11: 1.00 fg: 1.00
            |      cpu=0.504 wifi=0.504
            |      (on battery, screen on) cpu=0.504 wifi=0.504
            |  UID u0a12: 4.00
            |      cpu=4.00
            |
        """.trimMargin()
        val r = parse(dump)

        assertEquals(27.1 + 3.91 + 43.2 + 15.0, r.getValue(1000).onBatteryMah!!, 1e-9)
        // 電源接続中の記録しかない場合は 0
        assertEquals(0.0, r.getValue(10010).onBatteryMah!!, 1e-9)
        // 丸め誤差で合計を超えない
        assertEquals(1.0, r.getValue(10011).onBatteryMah!!, 1e-9)
        // 電源状態別の行が無い場合は不明
        assertNull(r.getValue(10012).onBatteryMah)
    }

    @Test
    fun noSection() {
        assertTrue(parse("Battery History:\n  nothing here\n").isEmpty())
        assertTrue(parse("").isEmpty())
    }

    @Test
    fun durationFormatting() {
        assertEquals("0分", formatDuration(0))
        assertEquals("1分未満", formatDuration(30_000))
        assertEquals("5分", formatDuration(5 * 60_000))
        assertEquals("2時間3分", formatDuration(123 * 60_000))
    }
}
