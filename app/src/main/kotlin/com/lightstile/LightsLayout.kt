package com.lightstile

import android.graphics.Paint
import android.graphics.Typeface
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.degrees
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders

/** The tile's layout, built from plain state so it can be rendered in a test (`LayoutRenderTest`). */
object LightsLayout {
    /**
     * Two rings of room buttons and, inside them, the wall switch's four buttons top to bottom as on the switch: Max,
     * +, −, Off. Between + and − the room's level ("62%", "62% · Auto" when no colour is pinned) and a row of five
     * colour buttons, warm to cool (todo n3xe; 0.4 had one button stepping three colours): a tap pins that colour, a
     * tap on the pinned one (outlined) goes back to Auto. The outer ring runs round the edge except a notch at
     * 12 o'clock, where the tile carousel draws the app icon; the inner ring is two arcs at 9 and 3 o'clock, beside
     * + and −, leaving the top and bottom free for Max and Off. A room's fill shows whether it is on (amber) or off
     * (grey); the selected room has a white outline, so a selected room that is off still looks off. All off is red.
     * Sizes are for the 240 dp Pixel Watch 5 and scale with the screen.
     *
     * No ArcAdapter for anything that changes between draws: the tile host diffs each new layout into its views and
     * does not apply a change inside an ArcAdapter's content, so 0.2's rim (Boxes in ArcAdapters) kept the old room
     * highlighted (todo 9xmz). ArcLine / ArcText diff correctly; `LayoutRenderTest.selectingAnotherRoomRedraws` checks.
     */
    fun build(
        idx: Int, levels: List<Level>?, error: String?, screenDp: Int, fontScale: Float = 1f,
    ): LayoutElementBuilders.LayoutElement {
        val room = Lights.ROOMS[idx]
        val level = levels?.get(idx)
        val k = (screenDp / 240f).coerceIn(0.7f, 1.3f)
        val rings = Rings(screenDp, k, fontScale)

        val temp = level?.temp ?: ColorTemp.AUTO
        // The room is the outlined one on the ring; a pinned colour is the outlined swatch below.
        val status = "${level?.let { Lights.text(it) } ?: "--"}${if (temp == ColorTemp.AUTO) " · Auto" else ""}"
        val statusColor = when {
            error != null -> AMBER
            level == null || !level.on -> DIM
            else -> LIT
        }
        val offLabel = level?.let { Lights.offLabel(it) } ?: "Off"

        // + and − are the widest pills that fit inside the inner ring; Max and Off sit above and below it, between
        // the inner ring's two arcs, as wide as clears them.
        val hp = PLUS_DP * k
        val hm = MAX_DP * k
        val gap = GAP_DP * k
        val levelH = LEVEL_DP * k
        val swatchH = SWATCH_DP * k
        val mid = levelH + gap + swatchH // the level line and the colour row; an error takes both
        val plusY = mid / 2 + gap + hp / 2 // centre of + / − from the screen centre
        val maxY = mid / 2 + gap + hp + gap + hm / 2 // centre of Max / Off
        val plusW = pillWidth(rings.center, hp, plusY)
        val maxW = minOf(pillWidth(rings.outerIn - RING_GAP_DP * k, hm, maxY), MAX_PILL_DP * k)
        val statusW = 2 * rings.center - 2 * gap
        // As big as fits the line both ways (the watch's text size setting scales sp, so divide it back out).
        val statusSp = minOf(14f * k, 0.95f * statusW / (labelWidth(status) * fontScale), levelH / (LINE_HEIGHT * fontScale))

        val content = Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(box(LightsTileService.Click.MAX, "Max", maxW, hm, "Brightest", BUTTON, WHITE, 16f * k))
            .addContent(spacer(gap))
            .addContent(box(LightsTileService.Click.UP, "+", plusW, hp, "Brighter", BUTTON, WHITE, 26f * k))
            .addContent(spacer(gap))
            .apply {
                if (error != null) {
                    addContent(box(LightsTileService.Click.REFRESH, error, statusW, mid, error, BLACK, statusColor, 11f * k, bold = false, maxLines = 3))
                } else {
                    addContent(Box.Builder().setWidth(dp(statusW)).setHeight(dp(levelH)).addContent(text(status, statusSp, statusColor, bold = true)).build())
                    addContent(spacer(gap))
                    // The row's middle sits swatchH / 2 below the screen's middle; as wide as fits inside the inner ring.
                    addContent(swatches(room.name, temp, pillWidth(rings.center, swatchH, mid / 2 - swatchH / 2), swatchH, k))
                }
            }
            .addContent(spacer(gap))
            .addContent(box(LightsTileService.Click.DOWN, "−", plusW, hp, "Dimmer", BUTTON, WHITE, 26f * k))
            .addContent(spacer(gap))
            .addContent(
                box(LightsTileService.Click.OFF, offLabel, maxW, hm, if (offLabel == "Night") "Night light" else "Off", BUTTON, WHITE, 16f * k),
            )
            .build()

        // Tapping anywhere outside the buttons re-reads HA.
        val root = Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(load(LightsTileService.Click.REFRESH)).build())
        rings.chips(idx, levels).forEach { root.addContent(it) }
        return root.addContent(content).build()
    }

    /**
     * The two rings of room buttons, each a curved pill (an arc line with round ends) with its label curved along it,
     * so the ring has no wedge-shaped gaps between flat buttons. One font size for all of them, the largest (up to
     * [RING_FONT_SP]) at which every label fits in its ring; each slot gets an angle in proportion to its label's width,
     * so each ring is full. Every button is its own arc, centred on its angle; the outer ring's bottom half runs
     * anticlockwise so its labels read upright.
     */
    private class Rings(screenDp: Int, k: Float, private val fontScale: Float) {
        val thick = RING_DP * k
        /** Outer ring: from the screen edge in. */
        val outerR = screenDp / 2f
        val outerIn = outerR - thick
        /** Inner ring: just inside the outer one. */
        val innerR = outerIn - RING_GAP_DP * k
        val innerIn = innerR - thick
        /** Radius of the free circle in the middle. */
        val center = innerIn - RING_GAP_DP * k
        private val pad = RING_PAD_DP * k
        private val border = SELECTED_BORDER_DP * k
        private val gap = RING_SLOT_GAP_DP * k

        /** A run of slots spread clockwise over [sweep] degrees from [from], on the band whose outer edge is [rOut]. */
        private inner class Run(val slots: List<String>, val from: Float, val sweep: Float, val rOut: Float, val outer: Boolean) {
            /** Lengths are measured along the middle of the band, where the labels run. */
            val rMid = rOut - thick / 2
            val length = sweep * RAD * rMid - gap * slots.size
            /** The largest font at which every label of this run fits. */
            val maxFont = (length - pad * slots.size) / slots.sumOf { labelWidth(labelOf(it)).toDouble() }.toFloat() / fontScale
            fun place(font: Float): List<Pair<String, ClosedFloatingPointRange<Float>>> { // slot, its angles
                val widths = Lights.spans(slots.map { labelWidth(labelOf(it)) * font * fontScale + pad }, length)
                val gapDeg = gap / rMid / RAD
                var a = from + gapDeg / 2
                return slots.zip(widths).map { (id, w) ->
                    val deg = w / rMid / RAD
                    (id to a..a + deg).also { a += deg + gapDeg }
                }
            }
        }

        private val runs = listOf(
            Run(Lights.RING_OUTER, NOTCH_DEG / 2, 360f - NOTCH_DEG, outerR, outer = true),
            Run(Lights.RING_LEFT, 270f - INNER_HALF_DEG, 2 * INNER_HALF_DEG, innerR, outer = false),
            Run(Lights.RING_RIGHT, 90f - INNER_HALF_DEG, 2 * INNER_HALF_DEG, innerR, outer = false),
        )
        val font = minOf(RING_FONT_SP * k, runs.minOf { it.maxFont })
        private val textHeight = labelPaint.fontMetrics.let { (it.descent - it.ascent) / labelPaint.textSize } * font * fontScale

        fun chips(selected: Int, levels: List<Level>?): List<LayoutElementBuilders.LayoutElement> = runs.flatMap { run ->
            run.place(font).flatMap { (id, span) ->
                val r = Lights.roomIndex(id)
                val (bg, fg) = when {
                    r < 0 -> ALL_OFF_BG to WHITE
                    levels?.getOrNull(r)?.on == true -> ON_BG to LIT
                    else -> BUTTON to DIM
                }
                val click = load(if (r < 0) LightsTileService.Click.ALL_OFF else LightsTileService.Click.room(r))
                val desc = if (r < 0) "All lights off" else Lights.ROOMS[r].name + if (r == selected) ", selected" else ""
                val mods = ModifiersBuilders.ArcModifiers.Builder()
                    .setClickable(click)
                    .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(desc).build())
                    .build()
                val a = (span.start + span.endInclusive) / 2
                // A round end adds half the thickness beyond the line's length, so the line is shorter by that.
                val deg = span.endInclusive - span.start - thick / run.rMid / RAD
                // Text direction (todo n3xe): every label reads clockwise, its letters' tops toward the rim, except outer
                // ring labels well into the bottom half, which read anticlockwise (tops toward the middle) so they stand
                // upright. Sideways labels near 9 and 3 o'clock stay clockwise, so on each side both rings read the same
                // way: up the left side, down the right (0.4 flipped at exactly 3 / 9, so Hall bath read down between
                // Hall and Bed bath reading up). An anticlockwise arc measures its anchor angle anticlockwise too.
                val upright = run.outer && a > 90f + SIDEWAYS_DEG && a < 270f - SIDEWAYS_DEG
                val parts = mutableListOf<LayoutElementBuilders.LayoutElement>()
                fun line(rOut: Float, t: Float, length: Float, color: Int) = parts.add(
                    ring(rOut, a, false, LayoutElementBuilders.ArcLine.Builder()
                        .setLength(degrees(length)).setThickness(dp(t)).setColor(argb(color))
                        .setStrokeCap(LayoutElementBuilders.STROKE_CAP_ROUND).setModifiers(mods).build()),
                )
                // The selected room: a white outline round its usual fill, so on / off still reads from the fill.
                if (r == selected) {
                    line(run.rOut, thick, deg, SELECTED)
                    line(run.rOut - border, thick - 2 * border, deg, bg)
                } else {
                    line(run.rOut, thick, deg, bg)
                }
                val text = LayoutElementBuilders.ArcText.Builder()
                    .setText(labelOf(id))
                    .setArcDirection(if (upright) LayoutElementBuilders.ARC_DIRECTION_COUNTER_CLOCKWISE else LayoutElementBuilders.ARC_DIRECTION_CLOCKWISE)
                    .setFontStyle(FontStyle.Builder().setSize(sp(font)).setColor(argb(fg)).setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD).build())
                    .setModifiers(mods)
                    .build()
                parts.add(ring(run.rOut - (thick - textHeight) / 2, a, upright, text))
                parts
            }
        }

        /** One arc element centred at angle [a] on a circle of outer radius [rOut]. */
        private fun ring(rOut: Float, a: Float, ccw: Boolean, content: LayoutElementBuilders.ArcLayoutElement) =
            Box.Builder().setWidth(dp(2 * rOut)).setHeight(dp(2 * rOut))
                .addContent(
                    LayoutElementBuilders.Arc.Builder()
                        .setAnchorAngle(degrees(if (ccw) 360f - a else a))
                        .setAnchorType(LayoutElementBuilders.ARC_ANCHOR_CENTER)
                        .setArcDirection(if (ccw) LayoutElementBuilders.ARC_DIRECTION_COUNTER_CLOCKWISE else LayoutElementBuilders.ARC_DIRECTION_CLOCKWISE)
                        .setVerticalAlign(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
                        .addContent(content)
                        .build(),
                )
                .build()
    }

    private const val RAD = (Math.PI / 180).toFloat()

    /** A label's width in dp at 1 sp (font scale 1), bold, in the system font (what the renderer draws it in). */
    private fun labelWidth(label: String): Float = labelPaint.measureText(label) / labelPaint.textSize

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textSize = 100f }

    fun labelOf(slot: String) = if (slot == Lights.ALL_OFF_SLOT) "All off" else Lights.ROOMS[Lights.roomIndex(slot)].short

    /** The widest pill of height [h], centred [y] dp from the middle, that stays within a circle of radius [r]. */
    private fun pillWidth(r: Float, h: Float, y: Float): Float {
        val reach = (r - h / 2).let { it * it - y * y }
        return if (reach <= 0f) h else 2 * (Math.sqrt(reach.toDouble()).toFloat() + h / 2)
    }

    internal fun load(id: String) = ModifiersBuilders.Clickable.Builder()
        .setId(id)
        .setOnClick(ActionBuilders.LoadAction.Builder().build())
        .build()

    internal fun box(
        id: String, label: String, w: Float, h: Float, desc: String, bg: Int, fg: Int, size: Float, radius: Float = h / 2,
        bold: Boolean = true, maxLines: Int = 1,
    ): LayoutElementBuilders.LayoutElement {
        val mods = ModifiersBuilders.Modifiers.Builder()

            .setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(argb(bg))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radius)).build())
                    .build(),
            )
            .setClickable(load(id))
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(desc).build())
            .build()
        return Box.Builder()
            .setWidth(dp(w)).setHeight(dp(h))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(mods)
            .addContent(text(label, size, fg, bold = bold, maxLines = maxLines))
            .build()
    }

    /**
     * The five colour buttons, warm to cool, each a dot of its colour; the pinned one has a white ring round it (with a
     * black gap, so the ring shows on the near-white cool dots too). At most [w] wide, [h] tall.
     */
    private fun swatches(roomName: String, pinned: ColorTemp, w: Float, h: Float, k: Float): LayoutElementBuilders.LayoutElement {
        val gap = SWATCH_GAP_DP * k
        val d = minOf(h, (w - gap * (ColorTemp.PRESETS.size - 1)) / ColorTemp.PRESETS.size)
        val row = LayoutElementBuilders.Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        ColorTemp.PRESETS.forEachIndexed { i, t ->
            if (i > 0) row.addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(gap)).setHeight(dp(1f)).build())
            val on = t == pinned
            val desc = "$roomName ${t.label} ${t.kelvin} K" + if (on) ", pinned, tap for Auto" else ""
            row.addContent(dotButton(LightsTileService.Click.color(t), desc, SWATCH[t]!!, on, d, k))
        }
        return row.build()
    }


    /** One colour dot of diameter [d], clickable as [id]; [on] puts a white ring round it (with a black gap, so it shows on near-white dots). */
    internal fun dotButton(id: String, desc: String, color: Int, on: Boolean, d: Float, k: Float): LayoutElementBuilders.LayoutElement {
        val ring = SELECTED_BORDER_DP * k
        val dot = d - 2 * (ring + SWATCH_RING_GAP_DP * k)
        val outer = ModifiersBuilders.Modifiers.Builder()
            .setClickable(load(id))
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(desc).build())
        if (on) {
            outer.setBackground(
                ModifiersBuilders.Background.Builder().setColor(argb(SELECTED))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(d / 2)).build()).build(),
            )
        }
        val inner = d - 2 * ring
        val gapBox = Box.Builder().setWidth(dp(inner)).setHeight(dp(inner))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder().setBackground(
                    ModifiersBuilders.Background.Builder().setColor(argb(BLACK))
                        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(inner / 2)).build()).build(),
                ).build(),
            )
            .addContent(
                Box.Builder().setWidth(dp(dot)).setHeight(dp(dot))
                    .setModifiers(
                        ModifiersBuilders.Modifiers.Builder().setBackground(
                            ModifiersBuilders.Background.Builder().setColor(argb(color))
                                .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(dot / 2)).build()).build(),
                        ).build(),
                    ).build(),
            )
            .build()
        return Box.Builder().setWidth(dp(d)).setHeight(dp(d))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(outer.build())
            .addContent(gapBox)
            .build()
    }

    internal fun spacer(h: Float) = LayoutElementBuilders.Spacer.Builder().setHeight(dp(h)).setWidth(dp(1f)).build()

    internal fun text(s: String, size: Float, color: Int, bold: Boolean = false, maxLines: Int = 1) = Text.Builder()
        .setText(s)
        .setMaxLines(maxLines)
        .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
        .setFontStyle(
            FontStyle.Builder()
                .setSize(sp(size))
                .setColor(argb(color))
                .apply { if (bold) setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD) }
                .build(),
        )
        .build()

    /** Layout sizes at 240 dp (Pixel Watch 5), scaled by screen width / 240. */
    const val RING_DP = 24f
    const val RING_GAP_DP = 3f
    const val RING_FONT_SP = 16f
    const val RING_SLOT_GAP_DP = 3f
    /** Room either side of a label: the pill's round ends and the selected outline. */
    const val RING_PAD_DP = 14f
    /** Left free at 12 o'clock on the outer ring for the app icon the tile carousel draws over the top of the tile. */
    const val NOTCH_DEG = 32f
    /** Each inner arc spans this either side of 9 / 3 o'clock; more would run into Max and Off. */
    const val INNER_HALF_DEG = 50f
    const val SELECTED_BORDER_DP = 2.5f
    /** Outer ring labels centred within this of 3 / 9 o'clock read with their side (clockwise), not upright. */
    const val SIDEWAYS_DEG = 25f
    /** + / − : 32 until the colour button (todo znq8) took the room between them, 26 since the colour row (n3xe). */
    const val PLUS_DP = 26f
    /** Max / Off: 28 until the colour row; Max's top is now about 39 dp below the top edge, still clear of the app icon. */
    const val MAX_DP = 26f
    const val GAP_DP = 3f
    /** The level line ("62% · Auto") and, under it, the row of colour buttons. */
    const val LEVEL_DP = 16f
    const val SWATCH_DP = 24f
    /** A text line's height per sp of font size (system font, ascent to descent plus a little). */
    const val LINE_HEIGHT = 1.15f
    const val SWATCH_GAP_DP = 2.5f
    /** Black between a pinned dot and its white ring. */
    const val SWATCH_RING_GAP_DP = 1.5f
    /** Max / Off width: as wide as clears the inner ring's arcs at [INNER_HALF_DEG]. */
    const val MAX_PILL_DP = 84f

    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()
    const val ON_BG = 0xFF4A3A0C.toInt()
    const val DIM = 0xFFB0B0B0.toInt()
    const val AMBER = 0xFFFFC107.toInt()
    const val LIT = 0xFFFFD54F.toInt()
    const val SELECTED = 0xFFFFFFFF.toInt()
    const val BUTTON = 0xFF333B44.toInt()
    /** Each colour button's dot: roughly the light's colour, the cool end nudged blue so the five tell apart. */
    val SWATCH = mapOf(
        ColorTemp.WARM to 0xFFFF8A2A.toInt(),
        ColorTemp.SOFT to 0xFFFFB45E.toInt(),
        ColorTemp.NEUTRAL to 0xFFFFDDB0.toInt(),
        ColorTemp.CRISP to 0xFFF4F1EC.toInt(),
        ColorTemp.COOL to 0xFFC4D8FF.toInt(),
    )
    const val ALL_OFF_BG = 0xFF7F1D1D.toInt()
}
