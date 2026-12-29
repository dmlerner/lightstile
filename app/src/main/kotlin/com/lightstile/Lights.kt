package com.lightstile

import com.wearcommon.*
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * One room: the string AppDaemon's `route_tile_press` expects, its full name (errors, centre line), the HA group to
 * read, the [short] label on its rim button, and its [night] light bulb (AppDaemon's `NIGHT_LIGHT_BY_ROOM` in
 * `hue_switches/config.py`).
 */
data class Room(val id: String, val name: String, val entity: String, val short: String = name, val night: String? = null)

/** The four wall-switch buttons the tile presses (AppDaemon button numbers). */
enum class Button(val n: Int) { MAX(1), BRIGHTER(2), DIMMER(3), OFF(4) }

/**
 * A room's colour temperature, set by the tile's five colour buttons (AppDaemon's `light_tile_color`, todo znq8, five
 * since todo n3xe). [AUTO] follows the sun schedule; the others pin the room at that colour until it is set back to
 * Auto or the room has been off a while. Declared warm to cool, the order the buttons sit in, evenly spaced in mired
 * (AppDaemon's `TILE_COLOR_PRESETS`). [id] is AppDaemon's name, [label] the spoken one, [kelvin] the colour.
 * [button] is fixed per colour, not the ordinal, so a tap queued before an update still means the same colour.
 */
enum class ColorTemp(val id: String, val label: String, val kelvin: Int, val button: Int) {
    AUTO("auto", "Auto", 0, 10),
    WARM("warm", "Warm", 2200, 11),
    SOFT("soft", "Soft", 2700, 14),
    NEUTRAL("neutral", "Neutral", 3500, 12),
    CRISP("crisp", "Crisp", 4500, 15),
    COOL("cool", "Cool", 6500, 13);

    /** What tapping this colour's button does to a room now at [current]: pins it, or unpins it if already pinned here. */
    fun pickFrom(current: ColorTemp): ColorTemp = if (this == current) AUTO else this

    companion object {
        /** The colours with a button, warm to cool. */
        val PRESETS = entries.filter { it != AUTO }
        fun ofButton(n: Int): ColorTemp? = entries.firstOrNull { it.button == n }
        fun ofId(id: String?): ColorTemp = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * A room as HA reports it. [brightness] is 0-255, the average of the bulbs that are on (0 when off).
 * [available] is false when HA says unavailable / unknown / the group is missing. [nightOnly]: the only bulb on is
 * the room's night light.
 */
data class Level(
    val on: Boolean, val brightness: Int, val available: Boolean = true, val nightOnly: Boolean = false,
    /** The room's colour pin ([ColorTemp.AUTO] = none). */
    val temp: ColorTemp = ColorTemp.AUTO,
) {
    /** Just the night light, at night-light brightness. Every bulb dimmed to 1 also averages 1, but is not this. */
    val isNight: Boolean get() = available && on && nightOnly && brightness <= Lights.NIGHT
    val isOff: Boolean get() = available && !on

    /**
     * Whether [button] (+ or −) lights the room from AppDaemon's off-room ladder instead of scaling it
     * (`ladder_room_off`): off, or at <= 1. For − a room at <= 1 counts as off only if it is just the night light;
     * real lights − took down to 1 stay there instead of jumping back up to dim.
     */
    fun ladderOff(button: Button): Boolean =
        !on || (brightness <= Lights.NIGHT && (button != Button.DIMMER || nightOnly))

    companion object {
        val OFF = Level(false, 0)
        val UNKNOWN = Level(false, 0, available = false)
    }
}

/** A tap waiting to go to HA. [seq] orders them; each tap is its own event, never merged. */
data class Tap(val seq: Long, val room: String, val button: Int, val hold: Boolean, val at: Long) {
    val allOff: Boolean get() = hold && button == Button.OFF.n
    /** A colour pick (the colour button), not a switch press. */
    val color: ColorTemp? get() = ColorTemp.ofButton(button)

    /** The label for errors and the log: "Bedroom +", "All off", "Office Warm". */
    fun label(): String = if (allOff) "All off" else "${Lights.roomName(room)} ${color?.label ?: Lights.buttonLabel(button)}"
}

object Lights {
    /** Most used first. */
    val ROOMS = listOf(
        Room("bedroom", "Bedroom", "light.bedroom", night = "light.bedroom_1"),
        Room("bedroom bathroom", "Bedroom bathroom", "light.bedroom_bathroom", "Bed bath", night = "light.bedroom_bathroom_1"),
        Room("living", "Living", "light.living", night = "light.living_2"),
        Room("kitchen", "Kitchen", "light.kitchen", night = "light.kitchen_7"),
        Room("bedroom closet", "Bedroom closet", "light.bedroom_closet", "Closet", night = "light.bedroom_closet_1"),
        Room("office", "Office", "light.office", night = "light.office_3"),
        Room("hallway bathroom", "Hallway bathroom", "light.hallway_bathroom", "Hall bath", night = "light.hallway_bathroom_2"),
        Room("laundry", "Laundry", "light.laundry", night = "light.laundry_1"),
        Room("office bathroom", "Office bathroom", "light.office_bathroom", "Ofc bath", night = "light.office_bathroom_1"),
        Room("piano", "Piano", "light.piano", night = "light.piano_1"),
        Room("gym", "Gym", "light.gym", night = "light.gym_1"),
        Room("office closet", "Office closet", "light.office_closet", "Ofc closet", night = "light.office_closet_1"),
        Room("hallway", "Hallway", "light.hallway", "Hall", night = "light.hallway_1"),
    )

    /** A rim slot that is not a room: the All off button. */
    const val ALL_OFF_SLOT = "all off"

    /**
     * The room buttons, in two rings and grouped by part of the house. [RING_OUTER] goes clockwise round the edge from
     * just right of 12 o'clock (the top is left free for the app icon the carousel draws) back to just left of it, with
     * All off near 6 o'clock. The inner ring is two arcs at the sides: [RING_LEFT] at 9 o'clock (bedroom wing, by
     * Bedroom on the outer ring) and [RING_RIGHT] at 3 o'clock (office wing, by Ofc closet), each listed clockwise.
     * Every room is in exactly one of them.
     */
    val RING_OUTER = listOf(
        "living", "kitchen", "piano", "office closet", "gym", ALL_OFF_SLOT, "laundry", "hallway bathroom", "hallway", "bedroom",
    )
    val RING_LEFT = listOf("bedroom bathroom", "bedroom closet")
    val RING_RIGHT = listOf("office", "office bathroom")

    fun roomIndex(id: String): Int = ROOMS.indexOfFirst { it.id == id }

    /** Splits [total] among slots in proportion to [weights] (label widths), so the slots fill the whole arc. */
    fun spans(weights: List<Float>, total: Float): List<Float> {
        val sum = weights.sum()
        return weights.map { if (sum <= 0f) total / weights.size else total * it / sum }
    }

    /** AppDaemon's brightness levels (`hue_switches/models.py`): medium and dim by day, and late (23:00-06:00). */
    const val MAX = 255
    const val MEDIUM_DAY = 150
    const val MEDIUM_LATE = 75
    const val DIM_DAY = 25
    const val DIM_LATE = 1
    /** A night light's brightness (AppDaemon's `NIGHT_LIGHT_BRIGHTNESS`, its late dim). */
    const val NIGHT = 1
    /** AppDaemon's `short_release_factor`: + scales by this, − by its inverse. */
    const val STEP = 1.8
    /** The lowest a − can take a lit room (AppDaemon's `SCALE_FLOOR`); − on a room already there sends nothing. */
    const val SCALE_FLOOR = 1

    /**
     * AppDaemon's relative step (`LightController._scale` from [SCALE_FLOOR] to [MAX]): by [factor], but at least 5% of
     * the range, clamped, and truncated like its `int()`.
     */
    fun scale(b: Int, factor: Double): Int {
        if (b == 0 || factor == 1.0) return b
        val shifted = (b - SCALE_FLOOR).toDouble()
        val step = maxOf(Math.abs(1 - factor) * shifted, 0.05 * (MAX - SCALE_FLOOR))
        val scaled = shifted + (if (factor > 1) step else -step) + SCALE_FLOOR
        return scaled.coerceIn(SCALE_FLOOR.toDouble(), MAX.toDouble()).toInt()
    }

    fun isLate(hour: Int): Boolean = hour >= 23 || hour < 6

    fun roomName(id: String): String = ROOMS.firstOrNull { it.id == id }?.name ?: id

    fun buttonLabel(n: Int): String = when (n) {
        Button.MAX.n -> "Max"
        Button.BRIGHTER.n -> "+"
        Button.DIMMER.n -> "−"
        else -> "Off"
    }

    /** [saved] if it is a valid room index, else the first room. */
    fun validIndex(saved: Int): Int = if (saved in ROOMS.indices) saved else 0

    /** The body of a `light_tile_press` event. */
    fun eventJson(room: String, button: Int, hold: Boolean): String =
        JSONObject().put("room", room).put("button", button).put("hold", hold).toString()

    /** The HA event a tap is sent as: a switch press, or a colour pick. */
    fun eventName(t: Tap): String = if (t.color != null) COLOR_EVENT else PRESS_EVENT

    fun eventJson(t: Tap): String =
        t.color?.let { JSONObject().put("room", t.room).put("temp", it.id).toString() } ?: eventJson(t.room, t.button, t.hold)

    const val PRESS_EVENT = "light_tile_press"
    const val COLOR_EVENT = "light_tile_color"
    /** AppDaemon publishes the colour pins here: attribute `pins` = {room: "warm" | "neutral" | "cool"}. */
    const val PINS_ENTITY = "sensor.light_tile_color"

    /**
     * The template reply (one `{"state", "attributes": {"brightness"}, "only_on"}` per room, in [ROOMS] order, then
     * [PINS_ENTITY]'s `{"attributes": {"pins"}}`) as levels. A group that is on but shows no brightness counts as full;
     * `only_on` (just the night bulb is on) is false when missing. No pins entry, or no pins, = every room on Auto.
     */
    fun parse(entries: List<String>): List<Level> {
        if (entries.size != ROOMS.size && entries.size != ROOMS.size + 1) {
            throw JSONException("expected ${ROOMS.size} rooms, got ${entries.size}")
        }
        val pins = entries.getOrNull(ROOMS.size)?.let { JSONObject(it).optJSONObject("attributes")?.optJSONObject("pins") }
        return entries.take(ROOMS.size).mapIndexed { i, e ->
            val o = JSONObject(e)
            val level = when (o.optString("state")) {
                "on" -> {
                    val b = o.optJSONObject("attributes")?.takeIf { !it.isNull("brightness") }?.optInt("brightness", MAX) ?: MAX
                    Level(true, b.coerceIn(0, MAX), nightOnly = o.optBoolean("only_on", false))
                }
                "off" -> Level.OFF
                else -> Level.UNKNOWN
            }
            level.copy(temp = ColorTemp.ofId(pins?.optString(ROOMS[i].id, "")))
        }
    }

    /** What the room should read after [button] is pressed (hold on Off = all off, handled in [predictAll]). */
    fun predict(l: Level, button: Button, late: Boolean): Level {
        if (!l.available) return l
        return when (button) {
            Button.MAX -> Level(true, MAX)
            // From the ladder every bulb of the room comes on, so it is no longer just the night light.
            Button.BRIGHTER ->
                if (l.ladderOff(button)) Level(true, if (late) MEDIUM_LATE else MEDIUM_DAY)
                else Level(true, scale(l.brightness, STEP))
            Button.DIMMER -> when {
                l.ladderOff(button) -> Level(true, if (late) DIM_LATE else DIM_DAY)
                l.brightness <= SCALE_FLOOR -> l // lit at the floor: AppDaemon's "stay", nothing changes
                else -> Level(true, scale(l.brightness, 1 / STEP))
            }
            // Fully dark: the night light. Anything lit, even just the night light: off.
            Button.OFF -> if (!l.on) Level(true, NIGHT, nightOnly = true) else Level.OFF
        }
    }

    /** All rooms after [tap] is pressed. A switch press keeps the room's colour pin; a colour pick changes only that. */
    fun apply(levels: List<Level>, tap: Tap, late: Boolean): List<Level> {
        if (tap.allOff) return levels.map { if (it.available) Level.OFF.copy(temp = it.temp) else it }
        val i = ROOMS.indexOfFirst { it.id == tap.room }
        if (i < 0) return levels
        tap.color?.let { c -> return levels.mapIndexed { j, l -> if (j == i) l.copy(temp = c) else l } }
        val b = Button.entries.firstOrNull { it.n == tap.button } ?: return levels
        return levels.mapIndexed { j, l -> if (j == i) predict(l, b, late).copy(temp = l.temp) else l }
    }

    /** [levels] with every tap in [taps] applied, in order. */
    fun applyAll(levels: List<Level>, taps: List<Tap>, late: Boolean): List<Level> =
        taps.fold(levels) { acc, t -> apply(acc, t, late) }

    fun percent(l: Level): Int = Math.round(l.brightness * 100f / MAX).coerceIn(1, 100)

    /** The line under the room name: "62%", "Off", "Night light" (just the night bulb; bulbs − took to 1 read "1%"). */
    fun text(l: Level): String = when {
        !l.available -> "Unavailable"
        !l.on -> "Off"
        l.isNight -> "Night light"
        else -> "${percent(l)}%"
    }

    /** The label of the Off button: button 4 on a dark room turns the night light on. */
    fun offLabel(l: Level): String = if (l.available && !l.on) "Night" else "Off"

    /** HA read list: each room's group, its brightness, and whether only its night bulb is on; then the colour pins. */
    fun wanted(): List<Want> = ROOMS.map { Want(it.entity, listOf("brightness"), it.night) } + Want(PINS_ENTITY, listOf("pins"))
}

/** The queue of taps, as stored on disk (one tab-separated line each) and drained in order. */
object TapQueue {
    fun encode(taps: List<Tap>): String = taps.joinToString("\n") { "${it.seq}\t${it.room}\t${it.button}\t${it.hold}\t${it.at}" }

    fun decode(s: String?): List<Tap> = s.orEmpty().lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size != 5) return@mapNotNull null
        runCatching { Tap(f[0].toLong(), f[1], f[2].toInt(), f[3].toBoolean(), f[4].toLong()) }.getOrNull()
    }

    /** Adds a tap at the end; [lastSeq] is the highest number used so far. */
    fun append(taps: List<Tap>, lastSeq: Long, room: String, button: Int, hold: Boolean, now: Long): Pair<List<Tap>, Tap> {
        val t = Tap(lastSeq + 1, room, button, hold, now)
        return (taps + t) to t
    }

    /** What [drain] did: the taps that went through, and the one that failed (the rest were not tried). */
    data class Drained(val sent: List<Tap>, val failed: Tap?, val error: IOException?)

    /** Sends [taps] oldest first and stops at the first failure, so HA always sees them in the order tapped. */
    fun drain(taps: List<Tap>, send: (Tap) -> Unit): Drained {
        val sent = mutableListOf<Tap>()
        for (t in taps.sortedBy { it.seq }) {
            try {
                send(t)
            } catch (e: IOException) {
                return Drained(sent, t, e)
            }
            sent += t
        }
        return Drained(sent, null, null)
    }
}

object Send {
    /** A send that keeps failing is given up this long after the tap, and the tile says so. */
    const val GIVE_UP_MS = 2 * 60_000L

    /** Taps still pending this long after the tap mean no sender ran at all: drop them and say so. */
    const val STUCK_MS = 5 * 60_000L

    /** No network or a 5xx (HA restarting) is worth retrying until [GIVE_UP_MS]; a 4xx never gets better. */
    fun shouldRetry(e: IOException, sinceTapMs: Long): Boolean {
        if (e is HaHttpException && e.code < 500) return false
        return sinceTapMs < GIVE_UP_MS
    }

    /** The tile's error after giving up: "Bedroom + not sent: Can't reach HA". */
    fun notSentLine(failed: List<Tap>, reason: String): String {
        val what = when (failed.size) {
            0 -> "Tap"
            1 -> failed[0].label()
            else -> "${failed.size} taps"
        }
        return "$what not sent: $reason"
    }

    fun reason(e: IOException): String = when (e) {
        is HaHttpException -> if (e.code == 401) "HA token rejected" else "HA error ${e.code}"
        else -> "Can't reach HA"
    }
}

/**
 * When to re-read HA after taps are sent, and what a read may not show yet. HA shows a press 0.1-1.3 s after the event
 * is posted (office, measured 2026-11-26), so a read can miss the last few sends: those are drawn on top of it as
 * predictions, and a later read replaces them. During a long burst of taps HA is re-read about every [EVERY_MS], so the
 * tile is never far from what the lights really did; one more read comes [EVERY_MS] after the last send.
 */
object Reread {
    /** A tap sent at least this long before a read started is taken to show in it. */
    const val LAG_MS = 1_500L

    /** A read comes this long after the first send of a burst, again while sends keep coming, and after the last. */
    const val EVERY_MS = 2_000L

    data class Sent(val tap: Tap, val at: Long)

    /** The sent taps a read started at [readAt] may not show yet, oldest first; any still [pending] are left to it. */
    fun unsettled(sent: List<Sent>, readAt: Long, pending: List<Tap> = emptyList()): List<Tap> {
        val queued = pending.map { it.seq }.toSet()
        return sent.filter { it.at > readAt - LAG_MS && it.tap.seq !in queued }.map { it.tap }.sortedBy { it.seq }
    }

    /** [sent] plus [taps] sent at [now], without those no read from now on needs. */
    fun record(sent: List<Sent>, taps: List<Tap>, now: Long): List<Sent> =
        (sent + taps.map { Sent(it, now) }).filter { it.at > now - LAG_MS - EVERY_MS }

    /** After a send at [now]: when to read, if no read is due yet. */
    fun afterSend(now: Long): Long = now + EVERY_MS

    /** After a read that started at [readAt]: when to read again, or null if it already showed every send. */
    fun afterRead(readAt: Long, lastSentAt: Long): Long? =
        if (lastSentAt > readAt - LAG_MS) maxOf(lastSentAt + EVERY_MS, readAt + LAG_MS) else null
}
