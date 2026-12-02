package io.github.palatown.valk.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The track being recorded, for the whole app: [RecordService] feeds it fixes and the map draws
 * [state]. Everything goes through the [TrackLog] on disk first.
 */
object Recording {
    private val _state = MutableStateFlow<Recorded?>(null)
    /** The recording so far, or null when not recording. */
    val state: StateFlow<Recorded?> = _state

    private var log: TrackLog? = null
    private val segments = ArrayList<ArrayList<Fix>>()
    private var started = 0L
    private var paused = false
    /** Last fix kept, to judge the next one by. */
    private var lastKept: Fix? = null

    fun file(context: Context) = File(context.filesDir, "recording/track.log")

    /** Whether a recording is underway (on disk, so also after the app was killed). */
    fun pending(context: Context) = file(context).exists()

    /**
     * Picks up the recording on disk, or starts one. A recording that was going when the app was
     * killed goes on in a new segment, so the gap isn't drawn as a straight line.
     */
    @Synchronized fun open(context: Context, now: Long): Recorded {
        log?.let { return snapshot() }
        val l = TrackLog(file(context))
        if (!l.exists) l.start(now)
        val r = l.read()
        if (!r.paused && r.points > 0) l.resume(now)
        log = l
        started = r.started.takeIf { it > 0 } ?: now
        paused = r.paused
        segments.clear()
        r.segments.mapTo(segments) { ArrayList(it) }
        if (!paused) segments.add(ArrayList())
        lastKept = r.last
        return snapshot()
    }

    val isPaused @Synchronized get() = paused

    /** A new fix from the GPS; kept unless it's poor or adds nothing. */
    @Synchronized fun add(f: Fix) {
        val l = log ?: return
        if (paused || !TrackLog.keep(lastKept, f)) return
        l.add(f)
        if (segments.isEmpty()) segments.add(ArrayList())
        segments.last().add(f)
        lastKept = f
        snapshot()
    }

    @Synchronized fun pause(now: Long) {
        val l = log ?: return
        if (paused) return
        l.pause(now); paused = true
        snapshot()
    }

    @Synchronized fun resume(now: Long) {
        val l = log ?: return
        if (!paused) return
        l.resume(now); paused = false
        segments.add(ArrayList())
        snapshot()
    }

    /**
     * Stops taking fixes and returns everything recorded, read back from disk. The file stays
     * until [delete], so nothing is lost if saving the track fails.
     */
    @Synchronized fun finish(context: Context): Recorded? {
        log?.close(); log = null
        val f = file(context)
        return if (f.exists()) TrackLog(f).read() else null
    }

    @Synchronized fun delete(context: Context) {
        log?.close(); log = null
        file(context).delete()
        segments.clear(); lastKept = null; paused = false
        _state.value = null
    }

    private fun snapshot(): Recorded =
        Recorded(started, segments.filter { it.isNotEmpty() }.map { it.toList() }, paused).also { _state.value = it }
}
