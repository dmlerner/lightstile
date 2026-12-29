package com.lightstile

import com.wearcommon.*
import org.json.JSONException
import org.json.JSONObject

/**
 * The living-room 77" LG's picture as HA's `sensor.lg_77_picture_adjust` reports it. [auto]: the automation is in
 * charge (its [mode], e.g. "daytime"); else a manual picture holds until [until] ("sunrise" / "sunset"). [colorTemp] is
 * webOS's colorTemperature: -50 warmest (W50), 0 neutral, +50 coolest (C50). The sign was backwards in 0.6: Alex
 * tapped Warm (+50) and the 77 went cooler (todo 0t3f).
 */
data class TvState(
    val auto: Boolean,
    val backlight: Int,
    val colorTemp: Int?,
    val mode: String = "",
    val until: String = "",
    val tvOn: Boolean = true,
)

/** One colour dot: its [colorTemp] value and the Lights tile colour it borrows. */
data class TvPreset(val id: String, val label: String, val colorTemp: Int, val swatch: ColorTemp)

/** A tap waiting to go to HA: a manual picture (optional [colorTemp] to leave colour as is), ([action] null, [backlight] null) back to Auto, or an [action] ("off" / "netflix"). */
data class TvTap(val seq: Long, val backlight: Int?, val colorTemp: Int?, val at: Long, val action: String? = null) {
    val auto: Boolean get() = action == null && backlight == null
    fun label(): String = when (action) {
        Tv77.ACTION_OFF -> "TV 77 Off"
        Tv77.ACTION_NETFLIX -> "TV 77 Netflix"
        else -> if (auto) "TV 77 Auto" else "TV 77 $backlight"
    }
}

object Tv77 {
    const val ENTITY = "sensor.lg_77_picture_adjust"
    const val EVENT = "lightstile_tv77"
    const val STEP = 10
    const val MAX_BACKLIGHT = 100
    const val ACTION_OFF = "off"
    const val ACTION_NETFLIX = "netflix"

    /** Warm to cool, the order the dots sit in. */
    val PRESETS = listOf(
        TvPreset("warm", "Warm", -50, ColorTemp.WARM),
        TvPreset("soft", "Soft", -25, ColorTemp.SOFT),
        TvPreset("neutral", "Neutral", 0, ColorTemp.NEUTRAL),
        TvPreset("crisp", "Crisp", 25, ColorTemp.CRISP),
        TvPreset("cool", "Cool", 50, ColorTemp.COOL),
    )

    fun want() = Want(ENTITY, listOf("backlight", "color_temp", "mode", "until", "tv"))

    /**
     * The sensor's `{"state", "attributes"}` JSON as a state; null when it is unknown / unavailable (state neither
     * "manual" nor "auto") or lacks its numbers. Numbers are clamped to their ranges.
     */
    fun parse(json: String): TvState? {
        val o = JSONObject(json)
        val auto = when (o.optString("state")) {
            "auto" -> true
            "manual" -> false
            else -> return null
        }
        val a = o.optJSONObject("attributes") ?: return null
        fun num(k: String): Int? = if (!a.has(k) || a.isNull(k)) null else try { Math.round(a.getDouble(k)).toInt() } catch (e: JSONException) { null }
        fun str(k: String): String = if (a.isNull(k)) "" else a.optString(k, "")
        val b = num("backlight") ?: return null
        val c = if (auto) null else num("color_temp")?.coerceIn(-50, 50)
        return TvState(auto, b.coerceIn(0, MAX_BACKLIGHT), c, str("mode"), str("until"), str("tv") != "off")
    }

    /** The dot nearest to [colorTemp] (ties go to the warmer). */
    fun nearest(colorTemp: Int): TvPreset = PRESETS.minByOrNull { Math.abs(it.colorTemp - colorTemp) }!!

    /** What + / − (delta ±[STEP]) leaves: a manual picture from the current values, backlight clamped to 0..100, leaving colour untouched if none is pinned. */
    fun stepped(s: TvState, delta: Int): TvState = manual(s, (s.backlight + delta).coerceIn(0, MAX_BACKLIGHT), if (s.auto) null else s.colorTemp)

    /** What a colour dot leaves: manual, same backlight. */
    fun colored(s: TvState, colorTemp: Int): TvState = manual(s, s.backlight, colorTemp)

    private fun manual(s: TvState, backlight: Int, colorTemp: Int?) = s.copy(auto = false, backlight = backlight, colorTemp = colorTemp, mode = "manual")

    /** The state after [tap]: manual with its values, auto, or TV off / Netflix. */
    fun apply(s: TvState, tap: TvTap): TvState = when {
        tap.action == ACTION_OFF -> s.copy(tvOn = false)
        tap.action == ACTION_NETFLIX -> s.copy(tvOn = true)
        tap.auto -> s.copy(auto = true, colorTemp = null, mode = "")
        else -> s.copy(auto = false, backlight = tap.backlight!!, colorTemp = tap.colorTemp, mode = "manual")
    }

    fun applyAll(s: TvState, taps: List<TvTap>): TvState = taps.fold(s) { acc, t -> apply(acc, t) }

    /** The body of a `lightstile_tv77` event. */
    fun eventJson(t: TvTap): String = when {
        t.action == ACTION_OFF -> JSONObject().put("off", true).toString()
        t.action == ACTION_NETFLIX -> JSONObject().put("netflix", true).toString()
        t.auto -> JSONObject().put("auto", true).toString()
        t.colorTemp == null -> JSONObject().put("backlight", t.backlight).toString()
        else -> JSONObject().put("backlight", t.backlight).put("color_temp", t.colorTemp).toString()
    }

    /** The pill at the bottom: "Auto · daytime" or "Manual · till sunrise". */
    fun statusText(s: TvState): String = if (s.auto) {
        if (s.mode.isBlank()) "Auto" else "Auto · ${s.mode}"
    } else {
        if (s.until.isBlank()) "Manual" else "Manual · till ${s.until}"
    }

    fun notSentLine(failed: List<TvTap>, reason: String): String =
        (if (failed.size == 1) failed[0].label() else "${failed.size} taps") + " not sent: $reason"
}

/** The TV taps as stored on disk (one tab-separated line each) and drained in order, like [TapQueue]. */
object TvTapQueue {
    fun encode(taps: List<TvTap>): String =
        taps.joinToString("\n") { "${it.seq}\t${it.action ?: it.backlight ?: "auto"}\t${it.colorTemp ?: "none"}\t${it.at}" }

    fun decode(s: String?): List<TvTap> = s.orEmpty().lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size != 4) return@mapNotNull null
        runCatching {
            val seq = f[0].toLong()
            val at = f[3].toLong()
            if (f[1] == Tv77.ACTION_OFF || f[1] == Tv77.ACTION_NETFLIX) {
                TvTap(seq, null, null, at, action = f[1])
            } else {
                TvTap(seq, f[1].toIntOrNull(), f[2].toIntOrNull(), at)
            }
        }.getOrNull()
    }

    fun append(taps: List<TvTap>, lastSeq: Long, backlight: Int?, colorTemp: Int?, now: Long, action: String? = null): Pair<List<TvTap>, TvTap> {
        val t = TvTap(lastSeq + 1, backlight, colorTemp, now, action)
        return (taps + t) to t
    }

    data class Drained(val sent: List<TvTap>, val failed: TvTap?, val error: java.io.IOException?)

    /** Sends [taps] oldest first and stops at the first failure, so HA sees them in the order tapped. */
    fun drain(taps: List<TvTap>, send: (TvTap) -> Unit): Drained {
        val sent = mutableListOf<TvTap>()
        for (t in taps.sortedBy { it.seq }) {
            try {
                send(t)
            } catch (e: java.io.IOException) {
                return Drained(sent, t, e)
            }
            sent += t
        }
        return Drained(sent, null, null)
    }
}
