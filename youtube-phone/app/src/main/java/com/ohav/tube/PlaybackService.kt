package com.ohav.tube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while a video plays with the screen off or behind other apps, and gives Android its
 * media controls (notification, lock screen, headset buttons, picture-in-picture buttons).
 */
class PlaybackService : Service() {
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private val giveUp = Runnable { stopSelf() }
    private var artId: String? = null
    private var art: Bitmap? = null

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = control("pause")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.playback), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tube:playback")
        wakeLock.setReferenceCounted(false)
        session = MediaSession(this, "Tube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = control("play")
                override fun onPause() = control("pause")
                override fun onStop() = control("pause")
                override fun onSkipToNext() = control("next")
                override fun onSkipToPrevious() = control("prev")
                override fun onSeekTo(pos: Long) = control("seek", pos)
            })
            setSessionActivity(openApp())
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = Playback.now
        // startForegroundService must be answered with startForeground, even when playback has already ended.
        val notification = notification(now)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, notification)
        when (val command = intent?.action) {
            null -> Unit
            else -> control(command)
        }
        if (now == null) stopSelf() else show(now)
        return START_NOT_STICKY
    }

    fun show(now: NowPlaying) {
        if (artId != now.id) {
            artId = now.id
            art = null
            scope.launch {
                val image = Thumbnails.load(now.id)
                if (artId == now.id && image != null) {
                    art = image
                    Playback.now?.let(::publish)
                }
            }
        }
        publish(now)
        handler.removeCallbacks(giveUp)
        if (now.playing) wakeLock.acquire(6 * 60 * 60 * 1000L)
        else {
            if (wakeLock.isHeld) wakeLock.release()
            handler.postDelayed(giveUp, PAUSED_LIMIT_MS)
        }
    }

    private fun publish(now: NowPlaying) {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.channel)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (now.durationMs > 0) now.durationMs else -1)
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
                )
                .setState(if (now.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, now.positionMs, if (now.playing) now.rate else 0f)
                .build()
        )
        getSystemService(NotificationManager::class.java).notify(ID, notification(now))
    }

    private fun notification(now: NowPlaying?): Notification {
        val toggle = if (now?.playing == true) action(R.drawable.ic_pause, R.string.pause, "pause") else action(R.drawable.ic_play, R.string.play, "play")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(now?.title ?: getString(R.string.app_name))
            .setContentText(now?.channel)
            .setLargeIcon(art)
            .setContentIntent(openApp())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(now?.playing == true)
            .setShowWhen(false)
            .addAction(action(R.drawable.ic_prev, R.string.previous, "prev"))
            .addAction(toggle)
            .addAction(action(R.drawable.ic_next, R.string.next, "next"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    private fun action(icon: Int, label: Int, command: String): Notification.Action {
        val intent = Intent(this, PlaybackService::class.java).setAction(command)
        val pending = PendingIntent.getForegroundService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), pending).build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE
    )

    private fun control(command: String, positionMs: Long = 0) {
        Playback.control?.invoke(command, positionMs)
    }

    /** Swiped away from the recent apps: stop, like any player. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        control("pause")
        stopSelf()
    }

    override fun onDestroy() {
        running = null
        handler.removeCallbacks(giveUp)
        scope.cancel()
        unregisterReceiver(unplugged)
        if (wakeLock.isHeld) wakeLock.release()
        session.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        /** Paused this long, the notification goes away. */
        private const val PAUSED_LIMIT_MS = 15 * 60 * 1000L
        var running: PlaybackService? = null
            private set
    }
}
