package com.lightstile

import com.wearcommon.*
import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** [SendWorker] for the TV 77 tile: sends [TvStore]'s taps to HA as `lightstile_tv77` events, oldest first, never merged. Same retry rules. */
class TvSendWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        LightsTileService.appContext = ctx // for the perf sink of the shared HaClient
        val perf = PerfLog.get(ctx)
        val taps = TvStore.pending(ctx)
        if (taps.isEmpty()) return Result.success()

        val start = System.currentTimeMillis()
        val drained = TvTapQueue.drain(taps) { LightsTileService.client.postEvent(Tv77.EVENT, Tv77.eventJson(it)) }
        Tv77TileService.sent(ctx, drained.sent)
        TvStore.remove(ctx, drained.sent)
        perf.record("tv77.send", System.currentTimeMillis() - start, drained.error == null)

        val e = drained.error ?: return Result.success().also { Log.i(TAG, "sent ${drained.sent.size}") }
        val left = taps - drained.sent.toSet()
        val since = System.currentTimeMillis() - left.minOf { it.at }
        if (Send.shouldRetry(e, since)) {
            Log.w(TAG, "send failed (attempt $runAttemptCount, ${since / 1000}s after tap), retrying: $e")
            return Result.retry()
        }
        Log.e(TAG, "gave up sending ${left.size} taps after ${since / 1000}s: $e")
        TvStore.remove(ctx, left)
        perf.record("tv77.send.dropped", 0, true)
        TvStore.setError(ctx, Tv77.notSentLine(left, Send.reason(e)))
        runCatching {
            ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 120, 120), -1))
        }
        Tv77TileService.redraw(ctx)
        return Result.success()
    }

    companion object {
        private const val TAG = "Tv77Tile"
        private const val WORK = "send-tv77"

        fun enqueue(ctx: Context): Operation {
            val req = OneTimeWorkRequestBuilder<TvSendWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            return WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
