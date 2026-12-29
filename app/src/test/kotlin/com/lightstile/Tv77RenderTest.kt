package com.lightstile

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.renderer.TileRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.Executor

/** Draws the TV 77 tile with the real renderer to `app/build/render/tv77*.png` and taps every button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w240dp-h240dp-round-xhdpi")
class Tv77RenderTest {
    private val auto = TvState(true, 80, null, "daytime", "sunset")
    private val manual = TvState(false, 60, -25, "manual", "sunrise")
    private val manualBriOnly = TvState(false, 60, null, "manual", "sunrise")

    @Test fun autoState() { render("tv77_auto", auto, null) }
    @Test fun manualState() { render("tv77_manual", manual, null) }
    @Test fun manualBrightnessOnlyState() { render("tv77_manual_bri_only", manualBriOnly, null) }
    @Test fun unknownState() { render("tv77_unknown", null, null) }
    @Test fun errorState() { render("tv77_error", null, "Can't reach HA") }
    @Test fun sendFailedKeepsControls() { render("tv77_not_sent", manual, "TV 77 60 not sent: Can't reach HA") }
    @Test fun tvOffLongMode() { render("tv77_off", auto.copy(tvOn = false, mode = "blackout", backlight = 100, colorTemp = 50), null) }
    @Config(fontScale = 1.3f)
    @Test fun largeText() { render("tv77_large_text", manual.copy(until = "sunrise"), null, fontScale = 1.3f) }
    @Test fun smallScreen() { render("tv77_small_192", auto, null, screenDp = 192) }

    @Test fun tapsHitTheRightButtons() {
        val clicks = mutableListOf<String>()
        val parent = render("tv77_taps", manual, null) { clicks += it }
        fun tap(x: Float, y: Float): String {
            clicks.clear()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(0L, 10L, action, x, y, 0)
                parent.dispatchTouchEvent(e)
                e.recycle()
            }
            shadowOf(Looper.getMainLooper()).idle()
            return clicks.singleOrNull() ?: "none"
        }
        // px on the 480 px screen; positions from the layout's stack (title, row, dots, pill, actions), centred
        assertEquals(Tv77TileService.Click.DOWN, tap(130f, 156f))
        assertEquals(Tv77TileService.Click.UP, tap(350f, 156f))
        Tv77.PRESETS.forEachIndexed { i, p -> assertEquals(p.id, Tv77TileService.Click.color(p), tap(240f + (i - 2) * 60f, 230f)) }
        assertEquals(Tv77TileService.Click.AUTO, tap(240f, 290f))
        assertEquals(Tv77TileService.Click.NETFLIX, tap(150f, 366f))
        assertEquals(Tv77TileService.Click.OFF, tap(330f, 366f))
        assertEquals(Tv77TileService.Click.REFRESH, tap(240f, 30f))
        // auto: the filled pill only re-reads
        val autoClicks = mutableListOf<String>()
        val p2 = render("tv77_taps_auto", auto, null) { autoClicks += it }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0L, 10L, action, 240f, 290f, 0); p2.dispatchTouchEvent(e); e.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(Tv77TileService.Click.REFRESH), autoClicks)
    }

    private fun render(
        name: String, state: TvState?, error: String?, screenDp: Int = 240, fontScale: Float = 1f, onClick: (String) -> Unit = {},
    ): View {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val px = (screenDp * activity.resources.displayMetrics.density).toInt()
        val parent = FrameLayout(activity)
        activity.setContentView(parent, ViewGroup.LayoutParams(px, px))
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(Tv77Layout.build(state, error, screenDp, fontScale)).build()
        val resources = ResourceBuilders.Resources.Builder().setVersion("1").build()
        val future = TileRenderer(activity, Executor { it.run() }) { onClick(it.lastClickableId) }.inflateAsync(layout, resources, parent)
        repeat(50) { if (!future.isDone) shadowOf(Looper.getMainLooper()).idle() }
        assertTrue("render did not finish", future.isDone)
        future.get()
        parent.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, px, px)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(Color.BLACK); parent.draw(this) }
        val out = File("build/render").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return parent
    }
}
