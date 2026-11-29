package com.lightstile

import android.content.Context
import android.content.SharedPreferences

/**
 * The taps not yet sent to HA (in order), the last send error and the chosen room, on disk so a killed
 * process loses none of them. Written with commit(), not apply(): a tap is only answered once it is stored.
 */
object TapStore {
    @Volatile private var prefs: SharedPreferences? = null

    private fun prefs(ctx: Context): SharedPreferences =
        prefs ?: ctx.applicationContext.getSharedPreferences("taps", Context.MODE_PRIVATE).also { prefs = it }

    @Synchronized
    fun pending(ctx: Context): List<Tap> = TapQueue.decode(prefs(ctx).getString(QUEUE, null))

    /** Stores one more tap at the end of the queue. */
    @Synchronized
    fun add(ctx: Context, room: String, button: Int, hold: Boolean): Tap {
        val p = prefs(ctx)
        val (next, tap) = TapQueue.append(pending(ctx), p.getLong(SEQ, 0L), room, button, hold, System.currentTimeMillis())
        p.edit().putString(QUEUE, TapQueue.encode(next)).putLong(SEQ, tap.seq).commit()
        return tap
    }

    /** Drops [done] from the queue (sent, or given up on). Taps added meanwhile stay. */
    @Synchronized
    fun remove(ctx: Context, done: List<Tap>) {
        val gone = done.map { it.seq }.toSet()
        prefs(ctx).edit().putString(QUEUE, TapQueue.encode(pending(ctx).filter { it.seq !in gone })).commit()
    }

    @Synchronized
    fun setError(ctx: Context, error: String?) {
        prefs(ctx).edit().apply { if (error == null) remove(ERROR) else putString(ERROR, error) }.commit()
    }

    /** The error to show once, cleared as it is read. */
    @Synchronized
    fun takeError(ctx: Context): String? {
        val e = prefs(ctx).getString(ERROR, null) ?: return null
        setError(ctx, null)
        return e
    }

    /** The room shown on the tile (index into [Lights.ROOMS]). */
    @Synchronized
    fun roomIndex(ctx: Context): Int = Lights.validIndex(prefs(ctx).getInt(ROOM, 0))

    @Synchronized
    fun setRoomIndex(ctx: Context, i: Int) {
        prefs(ctx).edit().putInt(ROOM, i).commit()
    }

    private const val QUEUE = "queue"
    private const val SEQ = "seq"
    private const val ROOM = "room"
    private const val ERROR = "error"
}
