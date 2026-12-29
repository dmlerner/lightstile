package com.lightstile

import com.wearcommon.*
import android.content.Context
import android.util.Log
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import java.io.IOException
import java.util.Calendar

/**
 * Tile: the Hue lights. Rooms round the rim; the selected room's wall-switch buttons (Max / + / − / Off) inside, with its
 * colour button (Auto / Warm / Neutral / Cool) between + and −; All off.
 * A tap redraws at once with the predicted state and is queued for [SendWorker]; HA is re-read 2 s after a send, every
 * ~2 s during a burst of taps and once more after the last ([Reread]), to show what stuck. Read all 13 groups in one call
 * so switching rooms is instant.
 */
class LightsTileService : TileService() {

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        requestParams.deviceConfiguration.screenWidthDp.takeIf { it > 0 }?.let { screenDp = it }
        requestParams.deviceConfiguration.fontScale.takeIf { it > 0f }?.let { fontScale = it }
        val t0 = System.currentTimeMillis()
        val perf = PerfLog.get(this)
        val clicked = requestParams.currentState.lastClickableId
        val kind = Click.parse(clicked)
        if (kind == null) {
            // A redraw, enter, freshness or a tap elsewhere: re-read HA.
            return scope.future {
                val view = lock.withLock { refresh() }
                val built = tile(view)
                perf.record("tile.redraw", System.currentTimeMillis() - t0, view.error == null && view.levels != null)
                built
            }
        }
        // A tap never waits on the network when there is something to draw from (docs/latency.md).
        return scope.future {
            val view = handle(kind)
            if (view.queued) queueSend()
            val built = tile(view)
            perf.record("tile.tap", System.currentTimeMillis() - t0, view.levels != null && view.error == null)
            built
        }
    }

    private suspend fun handle(kind: Click): View {
        val known = cached
        if (known == null) {
            // Nothing read yet: a first tap has to read before it can predict.
            return lock.withLock {
                runCatching { cached = withPending(fetch(), System.currentTimeMillis()) }
                cached?.let { tapOrStep(kind, it) } ?: View(null, "Can't reach HA")
            }
        }
        return tapOrStep(kind, known)
    }

    private fun tapOrStep(kind: Click, base: List<Level>): View = synchronized(tapLock) {
        when (kind) {
            is Click.Select -> {
                TapStore.setRoomIndex(this, kind.index)
                if (!fresh()) redraw(this) // switching is instant from the cache; a stale cache is re-read behind it
                View(base, null)
            }
            is Click.Press -> {
                val room = Lights.ROOMS[TapStore.roomIndex(this)].id
                press(room, kind.button.n, false, base)
            }
            Click.AllOff -> press(Lights.ROOMS[0].id, Button.OFF.n, true, base)
            is Click.Color -> {
                val i = TapStore.roomIndex(this)
                press(Lights.ROOMS[i].id, kind.temp.pickFrom(base[i].temp).button, false, base)
            }
        }
    }

    /** Stores the tap, applies it to the cache and returns what to draw now. */
    private fun press(room: String, button: Int, hold: Boolean, base: List<Level>): View {
        val tap = TapStore.add(this, room, button, hold)
        TapStore.setError(this, null) // a new tap replaces an old "not sent"
        val next = Lights.apply(base, tap, late())
        cached = next
        return View(next, null, queued = true)
    }

    /** Queues the stored taps for SendWorker and waits (briefly) until WorkManager has them. */
    private suspend fun queueSend() {
        try {
            withTimeoutOrNull(QUEUE_WAIT_MS) { SendWorker.enqueue(this@LightsTileService).result.await() }
        } catch (e: Exception) {
            Log.e("LightsTile", "could not queue send", e)
            TapStore.setError(this, "Not sent: ${e.javaClass.simpleName}")
        }
    }

    @Suppress("OVERRIDE_DEPRECATION") // the replacement (recent interaction events) is batched, not live
    override fun onTileEnterEvent(requestParams: EventBuilders.TileEnterEvent) {
        PerfLog.get(this).record("tile.enter", 0, true)
        if (!fresh()) redraw(this)
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    /** What to draw: all rooms' levels (maybe cached) and an error, if any. [queued]: this draw is a tap still to send. */
    private data class View(val levels: List<Level>?, val error: String?, val queued: Boolean = false)

    /** Re-reads HA. Taps not yet sent stay drawn the way they were tapped. */
    private suspend fun refresh(): View {
        var error = TapStore.takeError(this)
        val pending = TapStore.pending(this)
        if (pending.isNotEmpty()) {
            if (System.currentTimeMillis() - pending.minOf { it.at } > Send.STUCK_MS) {
                TapStore.remove(this, pending)
                PerfLog.get(this).record("tile.send.dropped", 0, true)
                error = error ?: Send.notSentLine(pending, "never sent")
            } else {
                queueSend() // in case the queued send was lost; one that finds nothing pending is a no-op
            }
        }
        // Taps sent just before this read may not show in it yet: they are drawn on top (Reread.unsettled).
        val readAt = System.currentTimeMillis()
        try {
            cached = withPending(fetch(), readAt)
        } catch (e: IOException) {
            if (error == null) error = Send.reason(e)
        }
        Reread.afterRead(readAt, lastSentAt)?.let { scheduleRead(this, it) }
        return View(cached, error)
    }

    private fun fresh() = System.currentTimeMillis() - fetchedAt < STALE_MS

    private suspend fun fetch(): List<Level> {
        val json = client.getStates(Lights.wanted())
        val levels = try {
            Lights.parse(json)
        } catch (e: JSONException) {
            throw IOException("bad reply from HA", e)
        }
        fetchedAt = System.currentTimeMillis()
        return levels
    }

    private fun tile(view: View): TileBuilders.Tile =
        TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_MS)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(LightsLayout.build(TapStore.roomIndex(this), view.levels, view.error, screenDp, fontScale)))
            .build()

    /** A tile click id, parsed. */
    sealed interface Click {
        data class Select(val index: Int) : Click
        data class Press(val button: Button) : Click
        data object AllOff : Click
        /** A colour button: pin the selected room at [temp], or back to Auto if it is already there. */
        data class Color(val temp: ColorTemp) : Click

        companion object {
            fun parse(id: String): Click? = when {
                id.startsWith(ROOM) -> id.removePrefix(ROOM).toIntOrNull()?.takeIf { it in Lights.ROOMS.indices }?.let { Select(it) }
                id.startsWith(COLOR) -> ColorTemp.PRESETS.firstOrNull { color(it) == id }?.let { Color(it) }
                else -> parseButton(id)
            }

            private fun parseButton(id: String): Click? = when (id) {
                MAX -> Press(Button.MAX)
                UP -> Press(Button.BRIGHTER)
                DOWN -> Press(Button.DIMMER)
                OFF -> Press(Button.OFF)
                ALL_OFF -> AllOff
                else -> null // "refresh", "" (first draw) and anything unknown just re-read
            }

            /** A rim room button: "room:<index into Lights.ROOMS>". */
            const val ROOM = "room:"
            fun room(index: Int) = "$ROOM$index"
            const val MAX = "b1"
            const val UP = "b2"
            const val DOWN = "b3"
            const val OFF = "b4"
            const val ALL_OFF = "all_off"
            /** A colour button: "ct:<ColorTemp.id>" (0.4's one stepping button was a bare "ct", now ignored). */
            const val COLOR = "ct:"
            fun color(t: ColorTemp) = "$COLOR${t.id}"
            const val REFRESH = "refresh"
        }
    }

    internal companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val lock = Mutex()
        val client = HaClient(
            BuildConfig.HA_URLS.split(',').map { it.trim() }.filter { it.isNotEmpty() }, BuildConfig.HA_TOKEN,
            // appContext is set by the tile's onCreate or SendWorker before any call; the client itself is built at class load.
            perf = PerfSink { m, ms, ok -> appContext?.let { PerfLog.get(it).record(m, ms, ok) } },
        )
        @Volatile var cached: List<Level>? = null
        @Volatile var fetchedAt = 0L
        @Volatile var lastSentAt = 0L
        /** Taps sent lately, which a read may not show yet ([Reread]); guarded by [tapLock]. */
        private var sent: List<Reread.Sent> = emptyList()
        /** Orders a tap's store-and-predict. */
        val tapLock = Any()
        @Volatile var screenDp = 213
        /** The watch's text size setting: the room labels shrink by it so they still fit their ring. */
        @Volatile var fontScale = 1f
        @Volatile var appContext: Context? = null
        private var rereadJob: Job? = null
        private var readDueAt = 0L

        private fun late(): Boolean = Lights.isLate(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))

        /** Asks the tile host for a redraw. */
        fun redraw(ctx: Context) = getUpdater(ctx).requestUpdate(LightsTileService::class.java)

        /**
         * [SendWorker] sent [taps]: remember them for the reads that may not show them yet, and make sure a read comes
         * [Reread.EVERY_MS] later. Best effort: lost if the process dies first (the next enter re-reads anyway).
         */
        fun sent(ctx: Context, taps: List<Tap>) {
            if (taps.isEmpty()) return
            val now = System.currentTimeMillis()
            synchronized(tapLock) { sent = Reread.record(sent, taps, now) }
            lastSentAt = now
            scheduleRead(ctx, Reread.afterSend(now))
        }

        /** Re-reads HA at [at], unless a read is already due by then: during a burst the first one stands. */
        @Synchronized
        fun scheduleRead(ctx: Context, at: Long) {
            if (rereadJob?.isActive == true && readDueAt <= at) return
            rereadJob?.cancel()
            readDueAt = at
            rereadJob = scope.launch {
                delay(at - System.currentTimeMillis())
                redraw(ctx)
            }
        }

        /**
         * [levels] as HA reported them in a read started at [readAt], with the taps it may not show yet drawn as tapped
         * (in order): those sent just before it, then those not sent yet.
         */
        fun withPending(levels: List<Level>, readAt: Long): List<Level> = synchronized(tapLock) {
            val pending = appContext?.let { TapStore.pending(it) } ?: emptyList()
            Lights.applyAll(levels, Reread.unsettled(sent, readAt, pending) + pending, late())
        }

        const val RES_VERSION = "1"
        const val FRESHNESS_MS = 10 * 60_000L
        const val STALE_MS = 60_000L
        /** How long a tap waits for WorkManager to store its send before redrawing anyway. */
        const val QUEUE_WAIT_MS = 2_000L
    }
}
