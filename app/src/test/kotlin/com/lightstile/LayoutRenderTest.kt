package com.lightstile

import android.app.Activity
import android.content.Context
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

/**
 * Draws the tile with the real ProtoLayout renderer and writes `app/build/render/<name>.png`, so the layout can be
 * looked at without an emulator or the watch. Pixel Watch 5 is 480 x 480 px at xhdpi (240 dp).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w240dp-h240dp-round-xhdpi")
class LayoutRenderTest {

    private val levels = Lights.ROOMS.mapIndexed { i, _ ->
        when (i) {
            0 -> Level(true, 158) // bedroom 62%
            2 -> Level(true, 255) // living
            3 -> Level(true, 60) // kitchen
            else -> Level.OFF
        }
    }

    @Test fun pixelWatch5() { render("pw5_bedroom", 0, levels, null, 240) }

    @Test fun darkRoomShowsNight() { render("pw5_gym_off", Lights.roomIndex("gym"), levels, null, 240) }

    @Test fun error() { render("pw5_error", 0, levels, "Bedroom + not sent: Can't reach HA", 240) }

    /** The watch's largest text size: the ring labels shrink to fit. */
    @Config(fontScale = 1.3f)
    @Test fun largeText() { render("pw5_large_text", 0, levels, null, 240, fontScale = 1.3f) }

    @Test fun colourPinned() {
        val pinned = levels.toMutableList().also { it[0] = it[0].copy(temp = ColorTemp.WARM) }
        render("pw5_warm", 0, pinned, null, 240)
        val office = Lights.roomIndex("office")
        val cool = levels.toMutableList().also { it[office] = Level(true, 200, temp = ColorTemp.COOL) }
        render("pw5_office_cool", office, cool, null, 240)
        val bb = Lights.roomIndex("bedroom bathroom")
        val neutral = levels.toMutableList().also { it[bb] = Level(true, 1, nightOnly = true, temp = ColorTemp.NEUTRAL) }
        render("pw5_long_status", bb, neutral, null, 240)
        val soft = levels.toMutableList().also { it[office] = Level(true, 120, temp = ColorTemp.SOFT) }
        render("pw5_office_soft", office, soft, null, 240)
    }

    @Test fun smallScreen() { render("small_192", Lights.roomIndex("office bathroom"), levels, null, 192) }

    /** Taps go through the renderer's own hit-testing, rotated rim buttons included (px on the 480 px screen). */
    @Test fun tapsHitTheRightButtons() {
        val clicks = mutableListOf<String>()
        val parent = render("pw5_taps", 0, levels, null, 240) { clicks += it }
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
        fun room(id: String) = LightsTileService.Click.room(Lights.roomIndex(id))
        assertEquals("all_off", tap(190f, 450f)) // just left of 6 o'clock
        assertEquals(room("living"), tap(345f, 60f)) // outer ring, right of the notch
        assertEquals(room("bedroom"), tap(115f, 60f)) // outer ring, left of the notch (outlined: selected)
        assertEquals(room("hallway bathroom"), tap(28f, 265f)) // outer ring at 9 o'clock
        assertEquals(room("bedroom closet"), tap(95f, 160f)) // inner ring, left arc
        assertEquals(room("office bathroom"), tap(370f, 290f)) // inner ring, right arc
        assertEquals(room("gym"), tap(300f, 448f)) // outer ring bottom, anticlockwise
        assertEquals(LightsTileService.Click.MAX, tap(240f, 122f))
        assertEquals(LightsTileService.Click.UP, tap(160f, 188f))
        assertEquals(LightsTileService.Click.DOWN, tap(320f, 290f))
        assertEquals(LightsTileService.Click.OFF, tap(240f, 357f))
        // the colour row under the level line, warm to cool (each dot about 24 dp = 48 px apart)
        val y = 262f
        ColorTemp.PRESETS.forEachIndexed { i, t -> assertEquals(t.id, LightsTileService.Click.color(t), tap(240f + (i - 2) * 53f, y)) }
        assertEquals(LightsTileService.Click.REFRESH, tap(240f, 20f)) // the notch at 12 o'clock, under the app icon
        assertEquals(LightsTileService.Click.REFRESH, tap(345f, 115f)) // between Max and the inner ring
    }

    /**
     * The tile host keeps one renderer and diffs each new layout into the views it already has. Selecting another
     * room must move the outline there: the diffed draw must match a fresh draw of the new layout.
     */
    @Test fun selectingAnotherRoomRedraws() {
        val living = Lights.roomIndex("living")
        val kitchen = Lights.roomIndex("kitchen")
        val fresh = pixels(draw("pw5_select_fresh", listOf(living), levels))
        val diffed = pixels(draw("pw5_select_diffed", listOf(0, living), levels))
        assertTrue("after selecting Living, the diffed draw differs from a fresh one in ${diffCount(fresh, diffed)} px", fresh.contentEquals(diffed))
        // A room going on in the same redraw (what a tap after a select does).
        val lit = levels.toMutableList().also { it[kitchen] = Level(true, 200) }
        val fresh2 = pixels(draw("pw5_select_fresh2", listOf(kitchen), lit))
        val diffed2 = pixels(draw("pw5_select_diffed2", listOf(living, kitchen), levels, lit))
        assertTrue("after selecting Kitchen, ${diffCount(fresh2, diffed2)} px differ", fresh2.contentEquals(diffed2))
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun diffCount(a: IntArray, b: IntArray) = a.indices.count { a[it] != b[it] }

    /** Draws [rooms] one after another on one renderer and parent (as the tile host does); the last [levelsSeq] repeats. */
    private fun draw(name: String, rooms: List<Int>, vararg levelsSeq: List<Level>): Bitmap {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val px = (240 * activity.resources.displayMetrics.density).toInt()
        val parent = FrameLayout(activity)
        activity.setContentView(parent, ViewGroup.LayoutParams(px, px))
        val resources = ResourceBuilders.Resources.Builder().setVersion("1").build()
        val renderer = TileRenderer(activity, Executor { it.run() }) {}
        rooms.forEachIndexed { i, idx ->
            val lv = levelsSeq[minOf(i, levelsSeq.size - 1)]
            val layout = LayoutElementBuilders.Layout.Builder().setRoot(LightsLayout.build(idx, lv, null, 240)).build()
            val future = renderer.inflateAsync(layout, resources, parent)
            repeat(50) { if (!future.isDone) shadowOf(Looper.getMainLooper()).idle() }
            assertTrue("render did not finish", future.isDone)
            future.get()
            shadowOf(Looper.getMainLooper()).idle()
        }
        parent.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, px, px)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(Color.BLACK); parent.draw(this) }
        val out = File("build/render").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    private fun render(
        name: String, idx: Int, levels: List<Level>?, error: String?, screenDp: Int, fontScale: Float = 1f,
        onClick: (String) -> Unit = {},
    ): View {
        // In an activity so the views are attached to a window: a detached view never turns a touch into a click.
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx: Context = activity
        val px = (screenDp * ctx.resources.displayMetrics.density).toInt()
        val parent = FrameLayout(ctx)
        activity.setContentView(parent, ViewGroup.LayoutParams(px, px))
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(LightsLayout.build(idx, levels, error, screenDp, fontScale)).build()
        val resources = ResourceBuilders.Resources.Builder().setVersion("1").build()
        val direct = Executor { it.run() }
        val future = TileRenderer(ctx, direct) { onClick(it.lastClickableId) }.inflateAsync(layout, resources, parent)
        repeat(50) { if (!future.isDone) shadowOf(Looper.getMainLooper()).idle() }
        assertTrue("render did not finish", future.isDone)
        future.get()
        parent.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, px, px)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        parent.draw(canvas)
        val out = File("build/render").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return parent
    }
}
