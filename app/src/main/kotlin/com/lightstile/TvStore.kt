package com.lightstile

import android.content.Context
import android.content.SharedPreferences

/** [TapStore] for the TV 77 tile: its unsent taps and last send error, on disk (commit(), so a tap is stored before it is answered). */
object TvStore {
    @Volatile private var prefs: SharedPreferences? = null

    private fun prefs(ctx: Context): SharedPreferences =
        prefs ?: ctx.applicationContext.getSharedPreferences("tv77taps", Context.MODE_PRIVATE).also { prefs = it }

    @Synchronized
    fun pending(ctx: Context): List<TvTap> = TvTapQueue.decode(prefs(ctx).getString(QUEUE, null))

    /** Stores one more tap at the end of the queue (both null and no action = back to Auto). */
    @Synchronized
    fun add(ctx: Context, backlight: Int?, colorTemp: Int?, action: String? = null): TvTap {
        val p = prefs(ctx)
        val (next, tap) = TvTapQueue.append(pending(ctx), p.getLong(SEQ, 0L), backlight, colorTemp, System.currentTimeMillis(), action)
        p.edit().putString(QUEUE, TvTapQueue.encode(next)).putLong(SEQ, tap.seq).commit()
        return tap
    }

    @Synchronized
    fun remove(ctx: Context, done: List<TvTap>) {
        val gone = done.map { it.seq }.toSet()
        prefs(ctx).edit().putString(QUEUE, TvTapQueue.encode(pending(ctx).filter { it.seq !in gone })).commit()
    }

    @Synchronized
    fun setError(ctx: Context, error: String?) {
        prefs(ctx).edit().apply { if (error == null) remove(ERROR) else putString(ERROR, error) }.commit()
    }

    @Synchronized
    fun takeError(ctx: Context): String? {
        val e = prefs(ctx).getString(ERROR, null) ?: return null
        setError(ctx, null)
        return e
    }

    private const val QUEUE = "queue"
    private const val SEQ = "seq"
    private const val ERROR = "error"
}
