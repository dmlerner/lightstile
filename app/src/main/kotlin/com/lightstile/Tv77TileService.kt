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

/**
 * Tile: the living-room 77" LG's picture (OLED backlight and colour temperature) through HA's
 * `sensor.lg_77_picture_adjust` and the `lightstile_tv77` event. Same rules as [LightsTileService]: a tap redraws at once
 * from the predicted state and is queued for [TvSendWorker]; HA is re-read after a send to show what stuck.
 */
class Tv77TileService : TileService() {

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        LightsTileService.appContext = applicationContext
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        requestParams.deviceConfiguration.screenWidthDp.takeIf { it > 0 }?.let { screenDp = it }
        requestParams.deviceConfiguration.fontScale.takeIf { it > 0f }?.let { fontScale = it }
        val t0 = System.currentTimeMillis()
        val perf = PerfLog.get(this)
        val kind = Click.parse(requestParams.currentState.lastClickableId)
        if (kind == null) {
            return scope.future {
                val view = lock.withLock { refresh() }
                val built = tile(view)
                perf.record("tv77.redraw", System.currentTimeMillis() - t0, view.error == null && view.state != null)
                built
            }
        }
        // A tap never waits on the network when there is something to draw from (docs/latency.md).
        return scope.future {
            val view = handle(kind)
            if (view.queued) queueSend()
            val built = tile(view)
            perf.record("tv77.tap", System.currentTimeMillis() - t0, view.state != null && view.error == null)
            built
        }
    }

    private suspend fun handle(kind: Click): View {
        var known = cached
        if (known == null) {
            // Nothing read yet (or unknown): a tap has to read before it can predict.
            val view = lock.withLock { refresh() }
            known = view.state ?: return view
        }
        val base: TvState = known
        return synchronized(tapLock) {
            val tap = when (kind) {
                Click.Up -> Tv77.stepped(base, Tv77.STEP).let { TvStore.add(this, it.backlight, it.colorTemp) }
                Click.Down -> Tv77.stepped(base, -Tv77.STEP).let { TvStore.add(this, it.backlight, it.colorTemp) }
                is Click.Color -> TvStore.add(this, base.backlight, kind.colorTemp)
                Click.Auto -> TvStore.add(this, null, null)
                Click.Off -> TvStore.add(this, null, null, Tv77.ACTION_OFF)
                Click.Netflix -> TvStore.add(this, null, null, Tv77.ACTION_NETFLIX)
            }
            TvStore.setError(this, null) // a new tap replaces an old "not sent"
            val next = Tv77.apply(base, tap)
            cached = next
            View(next, null, queued = true)
        }
    }

    private suspend fun queueSend() {
        try {
            withTimeoutOrNull(QUEUE_WAIT_MS) { TvSendWorker.enqueue(this@Tv77TileService).result.await() }
        } catch (e: Exception) {
            Log.e("Tv77Tile", "could not queue send", e)
            TvStore.setError(this, "Not sent: ${e.javaClass.simpleName}")
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTileEnterEvent(requestParams: EventBuilders.TileEnterEvent) {
        PerfLog.get(this).record("tv77.enter", 0, true)
        if (System.currentTimeMillis() - fetchedAt >= STALE_MS) redraw(this)
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    private data class View(val state: TvState?, val error: String?, val queued: Boolean = false)

    /** Re-reads HA. Taps not yet sent stay drawn the way they were tapped. */
    private suspend fun refresh(): View {
        var error = TvStore.takeError(this)
        val pending = TvStore.pending(this)
        if (pending.isNotEmpty()) {
            if (System.currentTimeMillis() - pending.minOf { it.at } > Send.STUCK_MS) {
                TvStore.remove(this, pending)
                PerfLog.get(this).record("tv77.send.dropped", 0, true)
                error = error ?: Tv77.notSentLine(pending, "never sent")
            } else {
                queueSend()
            }
        }
        val readAt = System.currentTimeMillis()
        try {
            cached = withPending(fetch(), readAt)
        } catch (e: IOException) {
            if (error == null) error = Send.reason(e)
        }
        Reread.afterRead(readAt, lastSentAt)?.let { scheduleRead(this, it) }
        return View(cached, error)
    }

    private fun fetch(): TvState? {
        val json = client.getStates(listOf(Tv77.want()))
        val state = try {
            Tv77.parse(json[0])
        } catch (e: JSONException) {
            throw IOException("bad reply from HA", e)
        }
        fetchedAt = System.currentTimeMillis()
        return state
    }

    private fun tile(view: View): TileBuilders.Tile =
        TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setFreshnessIntervalMillis(FRESHNESS_MS)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(Tv77Layout.build(view.state, view.error, screenDp, fontScale)))
            .build()

    /** A tile click id, parsed. */
    sealed interface Click {
        data object Up : Click
        data object Down : Click
        data object Auto : Click
        data object Off : Click
        data object Netflix : Click
        data class Color(val colorTemp: Int) : Click

        companion object {
            fun parse(id: String): Click? = when {
                id == UP -> Up
                id == DOWN -> Down
                id == AUTO -> Auto
                id == OFF -> Off
                id == NETFLIX -> Netflix
                id.startsWith(COLOR) -> Tv77.PRESETS.firstOrNull { color(it) == id }?.let { Color(it.colorTemp) }
                else -> null // "refresh", "" (first draw) and anything unknown just re-read
            }

            const val UP = "tv:up"
            const val DOWN = "tv:down"
            const val AUTO = "tv:auto"
            const val OFF = "tv:off"
            const val NETFLIX = "tv:netflix"
            const val COLOR = "tv:ct:"
            fun color(p: TvPreset) = "$COLOR${p.id}"
            const val REFRESH = "refresh"
        }
    }

    internal companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val lock = Mutex()
        val client get() = LightsTileService.client
        @Volatile var cached: TvState? = null
        @Volatile var fetchedAt = 0L
        @Volatile var lastSentAt = 0L
        private var sent: List<Pair<TvTap, Long>> = emptyList()
        val tapLock = Any()
        @Volatile var screenDp = 213
        @Volatile var fontScale = 1f
        @Volatile var appContext: Context? = null
        private var rereadJob: Job? = null
        private var readDueAt = 0L

        fun redraw(ctx: Context) = getUpdater(ctx).requestUpdate(Tv77TileService::class.java)

        /** [TvSendWorker] sent [taps]: remember them for reads that may not show them yet, and read again soon. */
        fun sent(ctx: Context, taps: List<TvTap>) {
            if (taps.isEmpty()) return
            val now = System.currentTimeMillis()
            synchronized(tapLock) {
                sent = (sent + taps.map { it to now }).filter { it.second > now - Reread.LAG_MS - Reread.EVERY_MS }
            }
            lastSentAt = now
            scheduleRead(ctx, Reread.afterSend(now))
        }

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

        /** [state] as HA reported it in a read started at [readAt], with the taps it may not show yet drawn as tapped. */
        fun withPending(state: TvState?, readAt: Long): TvState? = synchronized(tapLock) {
            if (state == null) return null
            val pending = appContext?.let { TvStore.pending(it) } ?: emptyList()
            val queued = pending.map { it.seq }.toSet()
            val unsettled = sent.filter { it.second > readAt - Reread.LAG_MS && it.first.seq !in queued }.map { it.first }.sortedBy { it.seq }
            Tv77.applyAll(state, unsettled + pending)
        }

        const val RES_VERSION = "1"
        const val FRESHNESS_MS = 10 * 60_000L
        const val STALE_MS = 60_000L
        const val QUEUE_WAIT_MS = 2_000L
    }
}
