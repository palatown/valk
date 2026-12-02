package io.github.palatown.valk

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.palatown.valk.data.Fix
import io.github.palatown.valk.data.Recording
import io.github.palatown.valk.ui.duration
import io.github.palatown.valk.ui.miles

/**
 * Records the track: keeps GPS on with the screen off or the app in the background, under an
 * ongoing notification, and hands each fix to [Recording].
 */
class RecordService : Service(), LocationListener {
    private lateinit var thread: HandlerThread
    private var listening = false
    private var lastNote = 0L
    private val altitude = AltitudeConverter()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("valk-record").apply { start() }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Track recording", NotificationManager.IMPORTANCE_LOW))
        Recording.open(this, System.currentTimeMillis())
        try {
            startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // Restarted by the system from the background, where Android won't allow it; the
            // recording is on disk and carries on when valk is next opened.
            Log.w(TAG, "can't record in the background now", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = System.currentTimeMillis()
        when (intent?.action) {
            PAUSE -> Recording.pause(now)
            RESUME -> Recording.resume(now)
        }
        if (Recording.isPaused) stopGps() else startGps()
        notifyNow()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (listening) return
        try {
            getSystemService(LocationManager::class.java)
                .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, thread.looper)
            listening = true
        } catch (e: SecurityException) {
            Log.e(TAG, "no location permission", e)
        }
    }

    private fun stopGps() {
        if (!listening) return
        getSystemService(LocationManager::class.java).removeUpdates(this)
        listening = false
    }

    // On the recording thread: the altitude lookup reads a model from disk.
    override fun onLocationChanged(loc: Location) {
        // A remembered fix from earlier would draw a line from wherever that was.
        if (android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 10_000_000_000L) return
        val ele = try {
            if (!loc.hasMslAltitude() && loc.hasAltitude()) altitude.addMslAltitudeToLocation(this, loc)
            if (loc.hasMslAltitude()) loc.mslAltitudeMeters else null
        } catch (e: Exception) { null }
        Recording.add(Fix(loc.latitude, loc.longitude, ele, loc.time, if (loc.hasAccuracy()) loc.accuracy else 999f))
        if (System.currentTimeMillis() - lastNote > 15_000) notifyNow()
    }

    private fun notifyNow() {
        lastNote = System.currentTimeMillis()
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, note())
    }

    private fun note(): Notification {
        val r = Recording.state.value
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val text = r?.let { val s = it.stats(); "${miles(s.distanceM)} · moving ${duration(s.movingS)}" } ?: "Waiting for GPS…"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(if (r?.paused == true) "Recording paused" else "Recording track")
            .setContentText(text)
            .setWhen(r?.started ?: System.currentTimeMillis()).setUsesChronometer(r?.paused != true).setShowWhen(true)
            .setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .build()
    }

    override fun onDestroy() {
        stopGps()
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "valk.Record"
        private const val CHANNEL = "recording"
        private const val NOTE_ID = 8
        private const val PAUSE = "pause"
        private const val RESUME = "resume"

        fun start(context: Context) = context.startForegroundService(Intent(context, RecordService::class.java))
        fun pause(context: Context) = context.startService(Intent(context, RecordService::class.java).setAction(PAUSE))
        fun resume(context: Context) = context.startService(Intent(context, RecordService::class.java).setAction(RESUME))
        fun stop(context: Context) = context.stopService(Intent(context, RecordService::class.java))
    }
}
