package com.lightstile

import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.ModifiersBuilders

/**
 * The TV 77 tile, from plain state so `Tv77RenderTest` can draw it. Top to bottom: title, a row "−  80  +" (backlight,
 * step 10), five colour dots warm to cool (the nearest to the current colour is ringed), and a status pill: "Auto ·
 * daytime" (filled) or "Manual · till sunrise" (tap = back to Auto). [state] null (sensor unknown / unreachable) draws
 * "TV 77 ?" and [error] (or "Unknown") as a message; tapping anything outside a button re-reads.
 */
object Tv77Layout {
    fun build(state: TvState?, error: String?, screenDp: Int, fontScale: Float = 1f): LayoutElementBuilders.LayoutElement {
        val k = (screenDp / 240f).coerceIn(0.7f, 1.3f)
        val titleColor = if (state == null) LightsLayout.DIM else LightsLayout.WHITE
        val title = if (state == null) "TV 77 ?" else if (!state.tvOn) "TV 77 · off" else "TV 77"
        val gap = 5f * k
        val content = Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(sized(LightsLayout.text(title, 15f * k, titleColor, bold = true), 190f * k, TITLE_DP * k))
            .addContent(LightsLayout.spacer(gap))
        if (state == null) {
            content.addContent(LightsLayout.box(Tv77TileService.Click.REFRESH, error ?: "Unknown", 170f * k, 90f * k, error ?: "Unknown, tap to read again",
                LightsLayout.BLACK, if (error != null) LightsLayout.AMBER else LightsLayout.DIM, 13f * k, bold = false, maxLines = 4))
        } else {
            val stepW = 58f * k
            val valueW = 66f * k
            val row = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(LightsLayout.box(Tv77TileService.Click.DOWN, "−", stepW, STEP_DP * k, "Dimmer", LightsLayout.BUTTON, LightsLayout.WHITE, 28f * k))
                .addContent(sized(LightsLayout.text("${state.backlight}", 30f * k, if (state.tvOn) LightsLayout.LIT else LightsLayout.DIM, bold = true), valueW, STEP_DP * k))
                .addContent(LightsLayout.box(Tv77TileService.Click.UP, "+", stepW, STEP_DP * k, "Brighter", LightsLayout.BUTTON, LightsLayout.WHITE, 28f * k))
                .build()
            content.addContent(row).addContent(LightsLayout.spacer(gap))
            content.addContent(dots(state, k)).addContent(LightsLayout.spacer(gap))
            if (error != null) {
                content.addContent(LightsLayout.box(Tv77TileService.Click.REFRESH, error, 190f * k, PILL_DP * k, error, LightsLayout.BLACK, LightsLayout.AMBER, 10f * k, bold = false, maxLines = 2))
            } else if (state.auto) {
                // Filled = the automation is in charge; nothing to undo, so a tap just re-reads.
                content.addContent(LightsLayout.box(Tv77TileService.Click.REFRESH, Tv77.statusText(state), 170f * k, PILL_DP * k, "Automatic", LightsLayout.ON_BG, LightsLayout.LIT, 13f * k))
            } else {
                content.addContent(LightsLayout.box(Tv77TileService.Click.AUTO, Tv77.statusText(state), 170f * k, PILL_DP * k, "Manual, tap for Auto", LightsLayout.BUTTON, LightsLayout.WHITE, 13f * k))
            }
            content.addContent(LightsLayout.spacer(gap))
            val actions = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(LightsLayout.box(Tv77TileService.Click.NETFLIX, "Netflix", ACTION_W * k, ACTION_DP * k, "Resume most recent Netflix show", LightsLayout.BUTTON, LightsLayout.WHITE, 14f * k))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f * k)).setHeight(dp(1f)).build())
                .addContent(LightsLayout.box(Tv77TileService.Click.OFF, "TV off", ACTION_W * k, ACTION_DP * k, "Turn TV off", LightsLayout.ALL_OFF_BG, LightsLayout.WHITE, 14f * k))
                .build()
            content.addContent(actions)
        }
        // Tapping anywhere outside the buttons re-reads HA.
        return Box.Builder().setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(LightsLayout.load(Tv77TileService.Click.REFRESH)).build())
            .addContent(content.build())
            .build()
    }

    private fun dots(s: TvState, k: Float): LayoutElementBuilders.LayoutElement {
        val gap = 4f * k
        val d = DOT_DP * k
        val picked = if (s.auto || s.colorTemp == null) null else Tv77.nearest(s.colorTemp)
        val row = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
        Tv77.PRESETS.forEachIndexed { i, p ->
            if (i > 0) row.addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(gap)).setHeight(dp(1f)).build())
            val on = p == picked
            val sign = if (p.colorTemp > 0) "+" else ""
            row.addContent(LightsLayout.dotButton(Tv77TileService.Click.color(p), "${p.label} $sign${p.colorTemp}" + if (on) ", selected" else "",
                LightsLayout.SWATCH[p.swatch]!!, on, d, k))
        }
        return row.build()
    }

    private fun sized(e: LayoutElementBuilders.LayoutElement, w: Float, h: Float) =
        Box.Builder().setWidth(dp(w)).setHeight(dp(h)).addContent(e).build()

    private const val TITLE_DP = 18f
    private const val STEP_DP = 38f
    private const val DOT_DP = 26f
    private const val PILL_DP = 24f
    private const val ACTION_DP = 42f
    private const val ACTION_W = 82f
}
