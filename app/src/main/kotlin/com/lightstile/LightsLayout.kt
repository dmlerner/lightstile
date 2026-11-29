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
     * +, −, Off, with the room's level between + and − on the colour button (todo znq8), a pill tinted by the room's
     * colour pin that reads "62% · Warm" and steps Auto → Warm → Neutral → Cool. The outer ring runs round the edge except a notch at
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
        // The room is the outlined one on the ring; "Bedroom · Night light · Neutral" would not fit at a readable size.
        val status = error ?: "${level?.let { Lights.text(it) } ?: "--"} · ${temp.label}"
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
        val mid = (if (error != null) STATUS_ERROR_DP else STATUS_DP) * k // an error takes two lines
        val plusY = mid / 2 + gap + hp / 2 // centre of + / − from the screen centre
        val maxY = mid / 2 + gap + hp + gap + hm / 2 // centre of Max / Off
        val plusW = pillWidth(rings.center, hp, plusY)
        val maxW = minOf(pillWidth(rings.outerIn - RING_GAP_DP * k, hm, maxY), MAX_PILL_DP * k)
        val statusW = 2 * rings.center - 2 * gap
        val statusSp = if (error != null) 10.5f * k else minOf(15f * k, 0.95f * (statusW - mid) / (labelWidth(status) * fontScale))

        val content = Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(box(LightsTileService.Click.MAX, "Max", maxW, hm, "Brightest", BUTTON, WHITE, 16f * k))
            .addContent(spacer(gap))
            .addContent(box(LightsTileService.Click.UP, "+", plusW, hp, "Brighter", BUTTON, WHITE, 26f * k))
            .addContent(spacer(gap))
            .addContent(
                box(
                    LightsTileService.Click.COLOR, status, statusW, mid, "${room.name} colour ${temp.label}, tap for ${temp.next().label}",
                    TINT[temp]!!, statusColor, statusSp, bold = error == null, maxLines = if (error != null) 2 else 1,
                ),
            )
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
                // An anticlockwise arc measures its anchor angle anticlockwise too.
                val upright = run.outer && a > 90f && a < 270f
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

    private fun load(id: String) = ModifiersBuilders.Clickable.Builder()
        .setId(id)
        .setOnClick(ActionBuilders.LoadAction.Builder().build())
        .build()

    private fun box(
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

    private fun spacer(h: Float) = LayoutElementBuilders.Spacer.Builder().setHeight(dp(h)).setWidth(dp(1f)).build()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false, maxLines: Int = 1) = Text.Builder()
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
    /** + / − : 32 until the colour button (todo znq8) took the room between them. */
    const val PLUS_DP = 28f
    const val MAX_DP = 28f
    const val GAP_DP = 3f
    /** The colour button (the status line on a pill). */
    const val STATUS_DP = 22f
    const val STATUS_ERROR_DP = 30f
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
    /** The colour button's fill per colour pin: Auto is a plain button; the pins hint at their colour. */
    val TINT = mapOf(
        ColorTemp.AUTO to BUTTON,
        ColorTemp.WARM to 0xFF6B360A.toInt(),
        ColorTemp.NEUTRAL to 0xFF55503F.toInt(),
        ColorTemp.COOL to 0xFF1E416B.toInt(),
    )
    const val ALL_OFF_BG = 0xFF7F1D1D.toInt()
}
