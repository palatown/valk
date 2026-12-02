package io.github.palatown.valk.data

import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.temporal.ChronoUnit

/** One GPS fix. [ele] is meters above sea level, if known. */
data class Fix(val lat: Double, val lon: Double, val ele: Double?, val time: Long, val accuracyM: Float)

/** A recording as far as it got: segments split at each pause, and whether it's paused now. */
data class Recorded(val started: Long, val segments: List<List<Fix>>, val paused: Boolean) {
    val points get() = segments.sumOf { it.size }
    val last get() = segments.lastOrNull { it.isNotEmpty() }?.last()

    fun stats() = Stats().also { s ->
        for (seg in segments) { s.newSegment(); for (f in seg) s.add(f.lat, f.lon, f.ele, f.time) }
    }
}

/**
 * The track being recorded, kept as an append-only text file that every fix is written to as it
 * comes in, so a crash, a killed process or a dead battery loses at most the last few seconds.
 * The GPX is only written at the end, from this file.
 *
 * Lines: `start <ms>`, `seg <ms>` (a new segment, at the start and after each pause),
 * `pause <ms>`, and `pt <lat> <lon> <ele or -> <ms> <accuracy m>`. A cut-off last line is ignored.
 */
class TrackLog(val file: File) {
    private var out: FileOutputStream? = null
    private var lastSync = 0L

    val exists get() = file.exists()

    fun start(now: Long) {
        check(!file.exists()) { "a recording is already in progress" }
        file.parentFile?.mkdirs()
        append("start $now\nseg $now\n", sync = true)
    }

    fun add(f: Fix) {
        append("pt ${f.lat} ${f.lon} ${f.ele?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "-"} ${f.time} ${"%.0f".format(java.util.Locale.ROOT, f.accuracyM)}\n",
            sync = f.time - lastSync > SYNC_MS)
    }

    fun pause(now: Long) = append("pause $now\n", sync = true)
    fun resume(now: Long) = append("seg $now\n", sync = true)

    fun read(): Recorded = parse(if (file.exists()) file.readText() else "")

    fun close() { out?.let { runCatching { it.fd.sync() }; it.close() }; out = null }

    /** Done with it: only after the GPX made from it is safely written. */
    fun delete() { close(); file.delete() }

    private fun append(line: String, sync: Boolean) {
        val o = out ?: FileOutputStream(file, true).also { out = it }
        // Unbuffered: each write reaches the OS at once, so it survives the app being killed.
        o.write(line.toByteArray())
        if (sync) { o.fd.sync(); lastSync = System.currentTimeMillis() }
    }

    companion object {
        /** How often fixes are forced to the storage itself, for power loss rather than process death. */
        private const val SYNC_MS = 30_000L

        fun parse(text: String): Recorded {
            var started = 0L
            val segs = ArrayList<ArrayList<Fix>>()
            var paused = false
            for (line in text.lineSequence()) {
                val w = line.trim().split(' ')
                try {
                    when (w[0]) {
                        "start" -> started = w[1].toLong()
                        "seg" -> { segs.add(ArrayList()); paused = false }
                        "pause" -> { w[1].toLong(); paused = true }
                        "pt" -> {
                            if (w.size < 6) continue
                            val f = Fix(w[1].toDouble(), w[2].toDouble(), w[3].takeIf { it != "-" }?.toDouble(), w[4].toLong(), w[5].toFloat())
                            (segs.lastOrNull() ?: ArrayList<Fix>().also { segs.add(it) }).add(f)
                        }
                    }
                } catch (e: RuntimeException) {
                    // A line cut off mid-write; whatever came before it is fine.
                }
            }
            if (started == 0L) started = segs.firstOrNull { it.isNotEmpty() }?.first()?.time ?: 0L
            return Recorded(started, segs.filter { it.isNotEmpty() }, paused)
        }

        /**
         * Whether to keep [f] after [prev]: drop poor fixes, and while standing still keep one a
         * minute rather than one a second of jitter.
         */
        fun keep(prev: Fix?, f: Fix): Boolean {
            if (f.accuracyM > MAX_ACCURACY_M) return false
            if (prev == null) return true
            if (f.time - prev.time >= 60_000) return true
            return distanceM(prev, f) >= maxOf(MIN_MOVE_M, f.accuracyM / 2.0)
        }

        const val MAX_ACCURACY_M = 40f
        const val MIN_MOVE_M = 3.0

        fun distanceM(a: Fix, b: Fix): Double {
            val r = 6371008.8
            val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat)
            val dp = p2 - p1; val dl = Math.toRadians(b.lon - a.lon)
            val h = Math.sin(dp / 2).let { it * it } + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2).let { it * it }
            return 2 * r * Math.asin(Math.sqrt(h))
        }

        fun gpx(rec: Recorded, name: String, now: Long): String {
            fun iso(ms: Long) = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()
            fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8"?>
<gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:valk="https://github.com/palatown/valk/gpx/1" creator="valk" version="1.1">
 <metadata>
  <name>${esc(name)}</name>
  <time>${iso(rec.started)}</time>
  <extensions>
   <valk:item>
    <valk:type>track</valk:type>
    <valk:created>${iso(now)}</valk:created>
   </valk:item>
  </extensions>
 </metadata>
 <trk>
  <name>${esc(name)}</name>
""")
            for (seg in rec.segments) {
                sb.append("  <trkseg>\n")
                for (f in seg) {
                    sb.append("   <trkpt lat=\"").append("%.7f".format(java.util.Locale.ROOT, f.lat))
                        .append("\" lon=\"").append("%.7f".format(java.util.Locale.ROOT, f.lon)).append("\">")
                    f.ele?.let { sb.append("<ele>").append("%.1f".format(java.util.Locale.ROOT, it)).append("</ele>") }
                    sb.append("<time>").append(iso(f.time)).append("</time></trkpt>\n")
                }
                sb.append("  </trkseg>\n")
            }
            sb.append(" </trk>\n</gpx>\n")
            return sb.toString()
        }
    }
}
