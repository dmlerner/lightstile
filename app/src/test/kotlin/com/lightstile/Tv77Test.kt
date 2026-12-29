package com.lightstile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Tv77Test {
    private fun sensor(state: String, b: Any? = 80, c: Any? = 25, mode: String = "daytime", until: String = "sunset", tv: String = "on") =
        """{"state":"$state","attributes":{"backlight":$b,"color_temp":$c,"mode":"$mode","until":"$until","tv":"$tv"}}"""

    private val auto = TvState(true, 80, null, "daytime", "sunset")

    @Test fun parsesAutoAndManual() {
        assertEquals(auto, Tv77.parse(sensor("auto")))
        val m = Tv77.parse(sensor("manual", 40, -50, "manual", "sunrise", "off"))!!
        assertFalse(m.auto); assertEquals(40, m.backlight); assertEquals(-50, m.colorTemp)
        assertEquals("sunrise", m.until); assertFalse(m.tvOn)
        val briOnly = Tv77.parse(sensor("manual", "\"50\"", "\"\""))!!
        assertFalse(briOnly.auto); assertEquals(50, briOnly.backlight); assertNull(briOnly.colorTemp)
    }

    @Test fun unknownStatesAndMissingNumbersAreNull() {
        assertNull(Tv77.parse("""{"state":"unknown","attributes":null}"""))
        assertNull(Tv77.parse("""{"state":"unavailable","attributes":{}}"""))
        assertNull(Tv77.parse(sensor("auto", b = "null")))
    }

    @Test fun clampsOutOfRangeNumbers() {
        val s = Tv77.parse(sensor("manual", 140, -80))!!
        assertEquals(100, s.backlight); assertEquals(-50, s.colorTemp)
    }

    @Test fun stepsByTenAndClamps() {
        assertEquals(90, Tv77.stepped(auto, 10).backlight)
        assertEquals(70, Tv77.stepped(auto, -10).backlight)
        assertEquals(100, Tv77.stepped(auto.copy(backlight = 95), 10).backlight)
        assertEquals(0, Tv77.stepped(auto.copy(backlight = 4), -10).backlight)
    }

    @Test fun steppingFromAutoLeavesColorUnset() {
        val s = Tv77.stepped(auto, 10)
        assertFalse(s.auto); assertEquals(90, s.backlight); assertNull(s.colorTemp); assertEquals("manual", s.mode)
        val withColor = Tv77.stepped(TvState(false, 80, -25, "manual", "sunset"), 10)
        assertEquals(90, withColor.backlight); assertEquals(-25, withColor.colorTemp)
    }

    @Test fun parsesStringNumbersIncludingZero() {
        // AppDaemon now publishes the numbers as strings, since it drops int 0 (todo 0t3f).
        val s = Tv77.parse(sensor("manual", "\"0\"", "\"0\""))!!
        assertEquals(0, s.backlight); assertEquals(0, s.colorTemp)
    }

    @Test fun warmDotSendsNegative() {
        assertEquals(-50, Tv77.PRESETS.first().colorTemp); assertEquals("warm", Tv77.PRESETS.first().id)
        assertEquals(50, Tv77.PRESETS.last().colorTemp); assertEquals("cool", Tv77.PRESETS.last().id)
    }

    @Test fun nearestPreset() {
        assertEquals("warm", Tv77.nearest(-50).id)
        assertEquals("warm", Tv77.nearest(-40).id)
        assertEquals("soft", Tv77.nearest(-30).id)
        assertEquals("neutral", Tv77.nearest(5).id)
        assertEquals("crisp", Tv77.nearest(20).id)
        assertEquals("cool", Tv77.nearest(50).id)
        assertEquals("soft", Tv77.nearest(-37).id) // between warm and soft: closer to soft
    }

    @Test fun eventJson() {
        val set = JSONObject(Tv77.eventJson(TvTap(1, 70, -25, 0)))
        assertEquals(70, set.getInt("backlight")); assertEquals(-25, set.getInt("color_temp")); assertFalse(set.has("auto"))
        val briOnly = JSONObject(Tv77.eventJson(TvTap(2, 70, null, 0)))
        assertEquals(70, briOnly.getInt("backlight")); assertFalse(briOnly.has("color_temp")); assertFalse(briOnly.has("auto"))
        val a = JSONObject(Tv77.eventJson(TvTap(3, null, null, 0)))
        assertTrue(a.getBoolean("auto")); assertFalse(a.has("backlight"))
        val off = JSONObject(Tv77.eventJson(TvTap(4, null, null, 0, Tv77.ACTION_OFF)))
        assertTrue(off.getBoolean("off")); assertFalse(off.has("auto"))
        val nf = JSONObject(Tv77.eventJson(TvTap(5, null, null, 0, Tv77.ACTION_NETFLIX)))
        assertTrue(nf.getBoolean("netflix")); assertFalse(nf.has("auto"))
    }

    @Test fun applyingTaps() {
        val s = Tv77.applyAll(auto, listOf(TvTap(1, 90, null, 0), TvTap(2, 90, 0, 0)))
        assertEquals(TvState(false, 90, 0, "manual", "sunset"), s)
        val backAuto = Tv77.apply(s, TvTap(3, null, null, 0))
        assertTrue(backAuto.auto); assertNull(backAuto.colorTemp)
        val off = Tv77.apply(backAuto, TvTap(4, null, null, 0, Tv77.ACTION_OFF))
        assertFalse(off.tvOn)
        val nf = Tv77.apply(off, TvTap(5, null, null, 0, Tv77.ACTION_NETFLIX))
        assertTrue(nf.tvOn)
    }

    @Test fun statusText() {
        assertEquals("Auto · daytime", Tv77.statusText(auto))
        assertEquals("Manual · till sunrise", Tv77.statusText(auto.copy(auto = false, until = "sunrise")))
        assertEquals("Auto", Tv77.statusText(auto.copy(mode = "")))
    }

    @Test fun queueRoundTripAndOrderedDrain() {
        val (q1, t1) = TvTapQueue.append(emptyList(), 0, 70, null, 100)
        val (q2, t2) = TvTapQueue.append(q1, t1.seq, 70, 0, 150)
        val (q3, t3) = TvTapQueue.append(q2, t2.seq, null, null, 200)
        val (q4, t4) = TvTapQueue.append(q3, t3.seq, null, null, 250, Tv77.ACTION_OFF)
        val (q5, _) = TvTapQueue.append(q4, t4.seq, null, null, 300, Tv77.ACTION_NETFLIX)
        assertEquals(q5, TvTapQueue.decode(TvTapQueue.encode(q5)))
        assertFalse(q5[0].auto); assertFalse(q5[1].auto); assertTrue(q5[2].auto)
        assertFalse(q5[3].auto); assertEquals(Tv77.ACTION_OFF, q5[3].action)
        assertFalse(q5[4].auto); assertEquals(Tv77.ACTION_NETFLIX, q5[4].action)
        val seen = mutableListOf<Long>()
        val d = TvTapQueue.drain(q5) { if (it.seq == 2L) throw IOException("x") else seen += it.seq }
        assertEquals(listOf(1L), seen); assertEquals(2L, d.failed!!.seq)
    }

    @Test fun clickIds() {
        assertEquals(Tv77TileService.Click.Up, Tv77TileService.Click.parse(Tv77TileService.Click.UP))
        assertEquals(Tv77TileService.Click.Off, Tv77TileService.Click.parse(Tv77TileService.Click.OFF))
        assertEquals(Tv77TileService.Click.Netflix, Tv77TileService.Click.parse(Tv77TileService.Click.NETFLIX))
        assertEquals(Tv77TileService.Click.Color(25), Tv77TileService.Click.parse(Tv77TileService.Click.color(Tv77.PRESETS[3])))
        assertNull(Tv77TileService.Click.parse("refresh"))
        assertNull(Tv77TileService.Click.parse(""))
    }

    @Test fun wantsTheSensorAttributes() {
        assertEquals("sensor.lg_77_picture_adjust", Tv77.want().entity)
        assertTrue("color_temp" in Tv77.want().attributes)
    }
}
