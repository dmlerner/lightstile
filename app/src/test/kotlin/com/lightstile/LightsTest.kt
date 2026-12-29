package com.lightstile

import com.wearcommon.*
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class LightsTest {
    private val n = Lights.ROOMS.size

    private fun entry(state: String, b: Int?, onlyNight: Boolean? = null) =
        """{"state":"$state","attributes":{"brightness":${b ?: "null"}}${onlyNight?.let { ",\"only_on\":$it" } ?: ""}}"""

    /** Just the night bulb on, at 1. */
    private val night = Level(true, 1, nightOnly = true)

    private fun tap(seq: Long, room: String = "bedroom", button: Int = 2, hold: Boolean = false) = Tap(seq, room, button, hold, 1000L + seq)

    // --- rooms ---

    @Test fun thirteenRoomsInTheAgreedOrder() {
        assertEquals(13, n)
        assertEquals(
            listOf("bedroom", "bedroom bathroom", "living", "kitchen", "bedroom closet", "office", "hallway bathroom",
                "laundry", "office bathroom", "piano", "gym", "office closet", "hallway"),
            Lights.ROOMS.map { it.id },
        )
        assertEquals("light.bedroom_bathroom", Lights.ROOMS[1].entity)
        assertEquals("Hallway", Lights.ROOMS.last().name)
    }

    @Test fun ringsHaveEveryRoomOnceAndAllOffOnTheOuterRing() {
        val rim = Lights.RING_OUTER + Lights.RING_LEFT + Lights.RING_RIGHT
        assertEquals(Lights.ROOMS.map { it.id }.sorted(), rim.filter { it != Lights.ALL_OFF_SLOT }.sorted())
        assertEquals(rim.size, rim.toSet().size)
        assertTrue(Lights.ALL_OFF_SLOT in Lights.RING_OUTER)
        Lights.ROOMS.forEach { assertTrue(it.short, it.short.length <= 10) }
    }

    @Test fun spansFillTheArcInProportion() {
        assertEquals(listOf(30f, 60f, 90f), Lights.spans(listOf(1f, 2f, 3f), 180f))
        assertEquals(listOf(60f, 60f, 60f), Lights.spans(listOf(0f, 0f, 0f), 180f))
        assertEquals(4, Lights.roomIndex("bedroom closet"))
        assertEquals(-1, Lights.roomIndex(Lights.ALL_OFF_SLOT))
    }

    @Test fun validIndexFallsBackToTheFirstRoom() {
        assertEquals(0, Lights.validIndex(99))
        assertEquals(0, Lights.validIndex(-1))
        assertEquals(4, Lights.validIndex(4))
    }

    // --- parsing ---

    @Test fun parsesOnOffAndNight() {
        val e = List(n) { entry("off", null) }.toMutableList()
        e[0] = entry("on", 158)
        e[1] = entry("on", 1, onlyNight = true)
        e[2] = entry("unavailable", null)
        e[4] = entry("on", 1, onlyNight = false) // every bulb dimmed to 1
        e[5] = entry("on", 1) // no only_on: not taken for the night light
        val l = Lights.parse(e)
        assertEquals(Level(true, 158), l[0])
        assertEquals(night, l[1])
        assertTrue(l[1].isNight)
        assertFalse(l[2].available)
        assertEquals(Level.OFF, l[3])
        assertEquals(Level(true, 1), l[4])
        assertFalse(l[4].isNight)
        assertFalse(l[5].isNight)
    }

    @Test fun onWithoutBrightnessCountsAsFull() {
        val l = Lights.parse(List(n) { entry("on", null) })
        assertEquals(Level(true, 255), l[0])
    }

    @Test(expected = org.json.JSONException::class)
    fun wrongRoomCountIsAnError() {
        Lights.parse(listOf(entry("on", 3)))
    }

    @Test fun readListAsksForBrightnessOfEveryGroup() {
        val w = Lights.wanted()
        assertEquals(n + 1, w.size)
        assertEquals(Want("sensor.light_tile_color", listOf("pins")), w.last())
        assertEquals(Want("light.living", listOf("brightness"), "light.living_2"), w[2])
        // AppDaemon's NIGHT_LIGHT_BY_ROOM: every room has one, and each is a bulb of that room
        Lights.ROOMS.forEach { assertTrue(it.id, it.night!!.startsWith(it.entity + "_")) }
        assertEquals("light.office_3", Lights.ROOMS[Lights.roomIndex("office")].night)
        assertEquals("light.kitchen_7", Lights.ROOMS[Lights.roomIndex("kitchen")].night)
        assertEquals("light.hallway_bathroom_2", Lights.ROOMS[Lights.roomIndex("hallway bathroom")].night)
    }

    // --- text ---

    @Test fun texts() {
        assertEquals("62%", Lights.text(Level(true, 158)))
        assertEquals("100%", Lights.text(Level(true, 255)))
        assertEquals("1%", Lights.text(Level(true, 3)))
        assertEquals("Off", Lights.text(Level.OFF))
        assertEquals("Night light", Lights.text(night))
        // bulbs − took to the floor are lit, not the night light
        assertEquals("1%", Lights.text(Level(true, 1)))
        // the night bulb alone but turned up is a percent too
        assertEquals("39%", Lights.text(Level(true, 100, nightOnly = true)))
        assertEquals("Unavailable", Lights.text(Level.UNKNOWN))
    }

    @Test fun offButtonSaysNightOnlyOnADarkRoom() {
        assertEquals("Night", Lights.offLabel(Level.OFF))
        assertEquals("Off", Lights.offLabel(Level(true, 100)))
        assertEquals("Off", Lights.offLabel(Level(true, 1)))
        assertEquals("Off", Lights.offLabel(night))
    }

    // --- predictions ---

    @Test fun maxGoesToFull() {
        assertEquals(Level(true, 255), Lights.predict(Level.OFF, Button.MAX, false))
        assertEquals(Level(true, 255), Lights.predict(Level(true, 10), Button.MAX, true))
    }

    @Test fun scaleMatchesAppDaemon() {
        // LightController._scale(b, 1.8 or 1/1.8, 1, 255), int()'d, run on 2026-11-26
        val up = mapOf(100 to 179, 200 to 255, 50 to 89, 89 to 159, 4 to 16, 20 to 35, 2 to 14, 255 to 255)
        val down = mapOf(100 to 56, 200 to 111, 180 to 100, 50 to 28, 20 to 7, 14 to 1, 4 to 1, 2 to 1, 255 to 142)
        up.forEach { (b, want) -> assertEquals("+ $b", want, Lights.scale(b, Lights.STEP)) }
        down.forEach { (b, want) -> assertEquals("− $b", want, Lights.scale(b, 1 / Lights.STEP)) }
        assertEquals(0, Lights.scale(0, Lights.STEP))
    }

    @Test fun brighterScalesByOnePointEightOrGoesMediumFromOff() {
        assertEquals(Level(true, 179), Lights.predict(Level(true, 100), Button.BRIGHTER, false))
        assertEquals(Level(true, 255), Lights.predict(Level(true, 200), Button.BRIGHTER, false))
        assertEquals(Level(true, 150), Lights.predict(Level.OFF, Button.BRIGHTER, false))
        assertEquals(Level(true, 75), Lights.predict(Level.OFF, Button.BRIGHTER, true))
        // anything at <= 1 is "off" for +'s ladder: the night light, or bulbs − took to the floor
        assertEquals(Level(true, 150), Lights.predict(night, Button.BRIGHTER, false))
        assertEquals(Level(true, 150), Lights.predict(Level(true, 1), Button.BRIGHTER, false))
        assertEquals(Level(true, 75), Lights.predict(Level(true, 1), Button.BRIGHTER, true))
    }

    @Test fun dimmerScalesDownToOneOrGoesDimFromOff() {
        assertEquals(Level(true, 100), Lights.predict(Level(true, 180), Button.DIMMER, false))
        val floor = Lights.predict(Level(true, 4), Button.DIMMER, false)
        assertEquals(Level(true, 1), floor)
        assertEquals("1%", Lights.text(floor))
        assertEquals(Level(true, 25), Lights.predict(Level.OFF, Button.DIMMER, false))
        assertEquals(Level(true, 1), Lights.predict(Level.OFF, Button.DIMMER, true))
    }

    @Test fun dimmerAtTheFloorStaysUnlessItIsJustTheNightLight() {
        // AppDaemon ms17 (2026-11-26): − on lit bulbs at 1 sends nothing; they no longer jump back up to dim
        val atFloor = Level(true, 1)
        assertEquals(atFloor, Lights.predict(atFloor, Button.DIMMER, false))
        assertEquals(atFloor, Lights.predict(atFloor, Button.DIMMER, true))
        assertFalse(atFloor.ladderOff(Button.DIMMER))
        assertTrue(atFloor.ladderOff(Button.BRIGHTER))
        // just the night light: − lights the room at dim (every bulb, so no longer night-only)
        assertTrue(night.ladderOff(Button.DIMMER))
        assertEquals(Level(true, 25), Lights.predict(night, Button.DIMMER, false))
        assertEquals(Level(true, 1), Lights.predict(night, Button.DIMMER, true))
        assertFalse(Lights.predict(night, Button.DIMMER, true).isNight)
        // a dozen quick − taps from bright settle at 1 and stay there
        val taps = List(12) { tap(it + 1L, "office", Button.DIMMER.n) }
        val start = List(n) { Level.OFF }.toMutableList().also { it[Lights.roomIndex("office")] = Level(true, 200) }
        assertEquals(atFloor, Lights.applyAll(start, taps, false)[Lights.roomIndex("office")])
        // the night bulb alone but above 1 scales like any lit room
        assertEquals(Level(true, 56), Lights.predict(Level(true, 100, nightOnly = true), Button.DIMMER, false))
    }

    @Test fun offTurnsOffOrNightLightsADarkRoom() {
        assertEquals(Level.OFF, Lights.predict(Level(true, 200), Button.OFF, false))
        assertEquals(Level.OFF, Lights.predict(night, Button.OFF, false)) // night light -> off
        assertEquals(Level.OFF, Lights.predict(Level(true, 1), Button.OFF, false)) // bulbs at 1 -> off
        assertEquals(night, Lights.predict(Level.OFF, Button.OFF, false)) // dark -> night light
        assertEquals("Night light", Lights.text(Lights.predict(Level.OFF, Button.OFF, false)))
    }

    @Test fun lateWindowIs23To6() {
        assertTrue(Lights.isLate(23)); assertTrue(Lights.isLate(0)); assertTrue(Lights.isLate(5))
        assertFalse(Lights.isLate(6)); assertFalse(Lights.isLate(22)); assertFalse(Lights.isLate(12))
    }

    @Test fun unavailableRoomsAreLeftAlone() {
        assertEquals(Level.UNKNOWN, Lights.predict(Level.UNKNOWN, Button.MAX, false))
    }

    @Test fun applyChangesOnlyTheTappedRoom() {
        val start = List(n) { Level(true, 100) }
        val r = Lights.apply(start, tap(1, "kitchen", 4), false)
        assertEquals(Level.OFF, r[3])
        assertEquals(Level(true, 100), r[0])
        assertEquals(start.size, r.size)
    }

    @Test fun allOffTurnsEveryRoomOff() {
        val start = List(n) { Level(true, 100) }.toMutableList()
        start[5] = Level.UNKNOWN
        val r = Lights.apply(start, tap(1, "bedroom", 4, hold = true), false)
        assertTrue(r.filterIndexed { i, _ -> i != 5 }.all { it == Level.OFF })
        assertEquals(Level.UNKNOWN, r[5])
    }

    @Test fun twoPlusTapsAreTwoSteps() {
        val start = List(n) { Level(true, 50) }
        val r = Lights.applyAll(start, listOf(tap(1, "bedroom", 2), tap(2, "bedroom", 2)), false)
        assertEquals(Level(true, 159), r[0]) // 50 -> 89 -> 159
    }

    @Test fun pendingTapsApplyInOrder() {
        // Max then Off: ends off. Off then Max: ends max.
        val start = List(n) { Level(true, 80) }
        assertEquals(Level.OFF, Lights.applyAll(start, listOf(tap(1, "gym", 1), tap(2, "gym", 4)), false)[10])
        assertEquals(Level(true, 255), Lights.applyAll(start, listOf(tap(1, "gym", 4), tap(2, "gym", 1)), false)[10])
    }

    // --- event JSON ---

    @Test fun eventJsonMatchesTheHaContract() {
        val o = JSONObject(Lights.eventJson("bedroom bathroom", 3, false))
        assertEquals("bedroom bathroom", o.getString("room"))
        assertEquals(3, o.getInt("button"))
        assertFalse(o.getBoolean("hold"))
        val all = JSONObject(Lights.eventJson(tap(1, "bedroom", 4, hold = true)))
        assertEquals(4, all.getInt("button"))
        assertTrue(all.getBoolean("hold"))
        assertEquals(3, all.length())
    }

    @Test fun buttonNumbersAreTheWallSwitchOnes() {
        assertEquals(listOf(1, 2, 3, 4), Button.entries.map { it.n })
        assertEquals(Button.MAX, Button.entries.first { it.n == 1 })
        assertEquals(Button.BRIGHTER, Button.entries.first { it.n == 2 })
        assertEquals(Button.DIMMER, Button.entries.first { it.n == 3 })
    }

    @Test fun clicksParse() {
        assertEquals(LightsTileService.Click.Select(0), LightsTileService.Click.parse("room:0"))
        assertEquals(LightsTileService.Click.Select(12), LightsTileService.Click.parse(LightsTileService.Click.room(12)))
        assertNull(LightsTileService.Click.parse("room:13"))
        assertNull(LightsTileService.Click.parse("room:x"))
        assertNull(LightsTileService.Click.parse("prev"))
        assertEquals(LightsTileService.Click.Press(Button.MAX), LightsTileService.Click.parse("b1"))
        assertEquals(LightsTileService.Click.Press(Button.BRIGHTER), LightsTileService.Click.parse("b2"))
        assertEquals(LightsTileService.Click.Press(Button.DIMMER), LightsTileService.Click.parse("b3"))
        assertEquals(LightsTileService.Click.Press(Button.OFF), LightsTileService.Click.parse("b4"))
        assertEquals(LightsTileService.Click.Color(ColorTemp.SOFT), LightsTileService.Click.parse("ct:soft"))
        ColorTemp.PRESETS.forEach { assertEquals(LightsTileService.Click.Color(it), LightsTileService.Click.parse(LightsTileService.Click.color(it))) }
        assertNull(LightsTileService.Click.parse("ct")) // 0.4's stepping button
        assertNull(LightsTileService.Click.parse("ct:auto")) // no Auto button: tap the lit colour instead
        assertNull(LightsTileService.Click.parse("ct:pink"))
        assertEquals(LightsTileService.Click.AllOff, LightsTileService.Click.parse("all_off"))
        assertNull(LightsTileService.Click.parse("refresh"))
        assertNull(LightsTileService.Click.parse(""))
    }

    // --- queue / ordering ---

    @Test fun queueRoundTripsThroughItsStoredForm() {
        val q = listOf(tap(1), tap(2, "bedroom bathroom", 4, true))
        assertEquals(q, TapQueue.decode(TapQueue.encode(q)))
        assertEquals(emptyList<Tap>(), TapQueue.decode(null))
        assertEquals(emptyList<Tap>(), TapQueue.decode("garbage\nmore"))
    }

    @Test fun everyTapIsItsOwnEntryInOrder() {
        var q = emptyList<Tap>()
        var last = 0L
        repeat(2) {
            val (next, t) = TapQueue.append(q, last, "bedroom", 2, false, 5L)
            q = next; last = t.seq
        }
        assertEquals(2, q.size) // two + taps = two presses, not merged
        assertEquals(listOf(1L, 2L), q.map { it.seq })
    }

    @Test fun drainSendsInTapOrderAndStopsAtTheFirstFailure() {
        val sent = mutableListOf<Long>()
        val q = listOf(tap(3), tap(1), tap(2), tap(4))
        val r = TapQueue.drain(q) { t ->
            if (t.seq == 3L) throw IOException("down")
            sent += t.seq
        }
        assertEquals(listOf(1L, 2L), sent)
        assertEquals(listOf(1L, 2L), r.sent.map { it.seq })
        assertEquals(3L, r.failed?.seq) // 4 was not tried
    }

    @Test fun drainSendsEverythingWhenAllGoThrough() {
        val sent = mutableListOf<String>()
        val r = TapQueue.drain(listOf(tap(1, "gym", 1), tap(2, "gym", 4))) { sent += Lights.eventJson(it) }
        assertNull(r.failed)
        assertEquals(2, sent.size)
        assertTrue(sent[0].contains("\"button\":1") && sent[1].contains("\"button\":4"))
    }

    // --- retry / messages ---

    @Test fun retriesNetworkAndServerErrorsUntilGiveUp() {
        assertTrue(Send.shouldRetry(IOException("x"), 10_000))
        assertFalse(Send.shouldRetry(IOException("x"), Send.GIVE_UP_MS))
        assertTrue(Send.shouldRetry(HaHttpException(503, "x"), 1_000))
        assertFalse(Send.shouldRetry(HaHttpException(401, "x"), 1_000))
    }

    @Test fun notSentMessages() {
        assertEquals("Bedroom + not sent: Can't reach HA", Send.notSentLine(listOf(tap(1)), "Can't reach HA"))
        assertEquals("All off not sent: x", Send.notSentLine(listOf(tap(1, "bedroom", 4, true)), "x"))
        assertEquals("2 taps not sent: x", Send.notSentLine(listOf(tap(1), tap(2)), "x"))
        assertEquals("HA token rejected", Send.reason(HaHttpException(401, "")))
        assertEquals("Can't reach HA", Send.reason(IOException()))
    }

    @Test fun postEventHitsTheEventsEndpoint() {
        val calls = mutableListOf<Triple<String, String, String?>>()
        val c = HaClient(listOf("http://192.168.0.10:8123"), "tok", { m, u, _, b, _, _ -> calls += Triple(m, u, b); HttpResponse(200, "{}") })
        c.postEvent("light_tile_press", Lights.eventJson("gym", 1, false))
        assertEquals("POST", calls[0].first)
        assertEquals("http://192.168.0.10:8123/api/events/light_tile_press", calls[0].second)
        val body = JSONObject(calls[0].third!!)
        assertEquals("gym", body.getString("room"))
        assertEquals(1, body.getInt("button"))
    }

    // --- re-reads during and after a burst ---

    @Test fun aReadDrawsOnlyTheSendsItMayNotShowYet() {
        val sent = Reread.record(Reread.record(emptyList(), listOf(tap(1)), 10_000L), listOf(tap(2), tap(3)), 11_000L)
        // At 12 000 the tap sent at 10 000 should show in HA; the two sent at 11 000 may not.
        assertEquals(listOf(2L, 3L), Reread.unsettled(sent, 12_000L).map { it.seq })
        assertEquals(emptyList<Long>(), Reread.unsettled(sent, 12_600L).map { it.seq })
        // A tap still queued is drawn once, as pending, not twice.
        assertEquals(listOf(2L), Reread.unsettled(sent, 12_000L, pending = listOf(tap(3))).map { it.seq })
    }

    @Test fun oldSendsAreForgotten() {
        val sent = Reread.record(emptyList(), listOf(tap(1)), 0L)
        assertEquals(listOf(2L), Reread.record(sent, listOf(tap(2)), Reread.LAG_MS + Reread.EVERY_MS + 1).map { it.tap.seq })
    }

    @Test fun aLongBurstIsReReadAboutEveryTwoSecondsAndOnceAfter() {
        // Sends every 300 ms for 6 s; a read takes 200 ms from when it is due to when it starts.
        var due: Long? = null
        var lastSent = 0L
        val reads = mutableListOf<Long>()
        for (t in 0L..12_000L step 100L) {
            if (t <= 6_000L && t % 300L == 0L) {
                lastSent = t
                val at = Reread.afterSend(t)
                if (due == null || due > at) due = at
            }
            val d = due
            if (d != null && t >= d + 200L) {
                reads += t
                due = Reread.afterRead(t, lastSent)
            }
        }
        // During the burst the display is never left unread for much over 2 s ...
        assertTrue("reads at $reads", reads.zipWithNext().all { (a, b) -> b - a <= Reread.EVERY_MS + 300L })
        assertTrue("reads at $reads", reads.first() <= Reread.EVERY_MS + 300L)
        // ... and the last read comes after every send has settled, then they stop.
        assertTrue("reads at $reads", reads.last() >= 6_000L + Reread.LAG_MS)
        assertNull(Reread.afterRead(reads.last(), lastSent))
        assertTrue("reads at $reads", reads.size in 4..6)
    }

    @Test fun aReadAfterEverySendSettledSchedulesNothing() {
        assertNull(Reread.afterRead(10_000L, 10_000L - Reread.LAG_MS))
        assertEquals(10_000L + Reread.LAG_MS, Reread.afterRead(10_000L, 9_000L)) // not sooner than LAG after this read
        assertEquals(11_900L, Reread.afterRead(10_000L, 9_900L))
    }

    @Test fun aSendJustBeforeTheReadIsDrawnOnTopOfIt() {
        val ha = List(n) { Level.OFF }.toMutableList().also { it[0] = Level(true, 100) }
        val sent = Reread.record(emptyList(), listOf(tap(1, button = 1)), 10_000L) // Max on bedroom, 0.5 s before the read
        val drawn = Lights.applyAll(ha, Reread.unsettled(sent, 10_500L), late = false)
        assertEquals(Level(true, 255), drawn[0])
        assertEquals(Level(true, 100), Lights.applyAll(ha, Reread.unsettled(sent, 12_000L), late = false)[0])
    }

    // --- colour button (todo znq8) ---

    @Test fun parsesColourPins() {
        val pins = JSONObject().put("attributes", JSONObject().put("pins", JSONObject().put("office", "cool").put("gym", "pink")))
        val l = Lights.parse(List(n) { entry("on", 100) } + pins.toString())
        assertEquals(ColorTemp.COOL, l[Lights.roomIndex("office")].temp)
        assertEquals(ColorTemp.AUTO, l[Lights.roomIndex("gym")].temp) // unknown preset: Auto
        assertEquals(ColorTemp.AUTO, l[0].temp)
        // the sensor missing (AppDaemon never published): everything Auto
        val missing = JSONObject().put("state", "unknown").put("attributes", JSONObject().put("pins", JSONObject.NULL))
        assertTrue(Lights.parse(List(n) { entry("off", null) } + missing.toString()).all { it.temp == ColorTemp.AUTO })
    }

    @Test fun colourButtons() {
        assertEquals(listOf("warm", "soft", "neutral", "crisp", "cool"), ColorTemp.PRESETS.map { it.id })
        assertEquals(ColorTemp.PRESETS.map { it.kelvin }.sorted(), ColorTemp.PRESETS.map { it.kelvin })
        // a tap pins that colour; tapping the pinned one goes back to Auto
        assertEquals(ColorTemp.SOFT, ColorTemp.SOFT.pickFrom(ColorTemp.AUTO))
        assertEquals(ColorTemp.SOFT, ColorTemp.SOFT.pickFrom(ColorTemp.COOL))
        assertEquals(ColorTemp.AUTO, ColorTemp.SOFT.pickFrom(ColorTemp.SOFT))
        ColorTemp.entries.forEach { assertEquals(it, ColorTemp.ofButton(it.button)) }
        Button.entries.forEach { assertNull(ColorTemp.ofButton(it.n)) }
        // 0.4's numbers kept, so a tap queued across the update still means the same colour
        assertEquals(listOf(10, 11, 12, 13), listOf(ColorTemp.AUTO, ColorTemp.WARM, ColorTemp.NEUTRAL, ColorTemp.COOL).map { it.button })
        assertEquals(ColorTemp.entries.size, ColorTemp.entries.map { it.button }.toSet().size)
    }

    @Test fun colourTapIsItsOwnEvent() {
        val t = Tap(1, "office", ColorTemp.WARM.button, false, 0)
        assertEquals("light_tile_color", Lights.eventName(t))
        assertEquals(JSONObject().put("room", "office").put("temp", "warm").toString(), Lights.eventJson(t))
        assertEquals("Office Warm", t.label())
        val press = Tap(2, "office", Button.MAX.n, false, 0)
        assertEquals("light_tile_press", Lights.eventName(press))
        // survives the disk queue
        assertEquals(listOf(t, press), TapQueue.decode(TapQueue.encode(listOf(t, press))))
    }

    @Test fun colourPickChangesOnlyColourAndPressesKeepIt() {
        val office = Lights.roomIndex("office")
        val start = List(n) { Level(true, 100) }
        val warm = Lights.apply(start, Tap(1, "office", ColorTemp.WARM.button, false, 0), false)
        assertEquals(Level(true, 100, temp = ColorTemp.WARM), warm[office])
        assertEquals(start[0], warm[0])
        val max = Lights.apply(warm, Tap(2, "office", Button.MAX.n, false, 0), false)
        assertEquals(Level(true, 255, temp = ColorTemp.WARM), max[office])
        val allOff = Lights.apply(max, Tap(3, "bedroom", Button.OFF.n, true, 0), false)
        assertEquals(Level.OFF.copy(temp = ColorTemp.WARM), allOff[office])
    }
}
