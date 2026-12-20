package dev.entangle.app.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.entangle.app.MainActivity
import dev.entangle.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal interface TtsMediaControlHandler {
    fun onMediaTogglePlayPause(play: Boolean)

    fun onMediaNextPassage()

    fun onMediaPreviousPassage()

    fun onMediaSetSpeed(speed: Float)

    fun onMediaStop()
}

internal data class TtsMediaSnapshot(
    val active: Boolean = false,
    val playing: Boolean = false,
    val bookTitle: String = "Entangle",
    val passageLabel: String = "",
    val passageOrdinal: Int = 0,
    val totalPassages: Int = 0,
    val speed: Float = 1.0f,
    val engineLabel: String = "",
)

internal object TtsPlaybackBridge {
    @Volatile
    var handler: TtsMediaControlHandler? = null

    private val mutableSnapshot = MutableStateFlow(TtsMediaSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    fun update(snapshot: TtsMediaSnapshot) {
        mutableSnapshot.value = snapshot
    }
}

@OptIn(UnstableApi::class)
class EntanglePlaybackService : MediaSessionService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null
    private var player: EntangleSessionPlayer? = null
    private var collectorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        ensureNotificationChannel()
        val sessionPlayer = EntangleSessionPlayer(Looper.getMainLooper())
        player = sessionPlayer
        val launchIntent =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val sessionActivity =
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        mediaSession =
            MediaSession
                .Builder(this, sessionPlayer)
                .setSessionActivity(sessionActivity)
                .build()

        // Promote immediately inside onCreate/onStartCommand so Android never raises
        // ForegroundServiceDidNotStartInTimeException when playback finishes quickly or before bind.
        promoteForeground(TtsPlaybackBridge.snapshot.value)

        collectorJob =
            serviceScope.launch {
                TtsPlaybackBridge.snapshot.collect { snap ->
                    sessionPlayer.applySnapshot(snap)
                    updateWakeLock(snap.active && snap.playing)
                    if (snap.active) {
                        updateNotification(snap)
                    } else {
                        releaseWakeLock()
                        if (foregroundStarted) {
                            ServiceCompat.stopForeground(this@EntanglePlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            foregroundStarted = false
                            isForegroundPromoted = false
                        }
                        stopSelf()
                    }
                }
            }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        super.onStartCommand(intent, flags, startId)
        val initialSnap = TtsPlaybackBridge.snapshot.value
        promoteForeground(initialSnap)

        when (intent?.action) {
            ACTION_TOGGLE -> TtsPlaybackBridge.handler?.onMediaTogglePlayPause(!initialSnap.playing)
            ACTION_PREV -> TtsPlaybackBridge.handler?.onMediaPreviousPassage()
            ACTION_NEXT -> TtsPlaybackBridge.handler?.onMediaNextPassage()
            ACTION_STOP -> {
                TtsPlaybackBridge.handler?.onMediaStop()
                releaseWakeLock()
                if (foregroundStarted) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    foregroundStarted = false
                    isForegroundPromoted = false
                }
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val latest = TtsPlaybackBridge.snapshot.value
        updateWakeLock(latest.active && latest.playing)
        if (!latest.active) {
            if (foregroundStarted) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                isForegroundPromoted = false
            }
            stopSelf()
            return START_NOT_STICKY
        }
        player?.applySnapshot(latest)
        updateNotification(latest)
        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!TtsPlaybackBridge.snapshot.value.playing) {
            releaseWakeLock()
            if (foregroundStarted) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                isForegroundPromoted = false
            }
            stopSelf()
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        foregroundStarted = false
        isForegroundPromoted = false
        releaseWakeLock()
        collectorJob?.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }

    private fun promoteForeground(snap: TtsMediaSnapshot) {
        val notification = buildNotification(snap)
        runCatching {
            val fgsType =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            foregroundStarted = true
            isForegroundPromoted = true
        }.onFailure {
            runCatching {
                startForeground(NOTIFICATION_ID, notification)
                foregroundStarted = true
                isForegroundPromoted = true
            }
        }
    }

    private fun updateNotification(snap: TtsMediaSnapshot) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notification = buildNotification(snap)
        if (!foregroundStarted && snap.playing) {
            promoteForeground(snap)
        } else {
            runCatching { nm.notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun updateWakeLock(hold: Boolean) {
        if (hold) {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(PowerManager::class.java) ?: return
            val lock =
                wakeLock
                    ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Entangle:NarrationWakeLock").apply {
                        setReferenceCounted(false)
                        wakeLock = this
                    }
            runCatching { lock.acquire(2L * 60L * 60L * 1000L) }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun buildNotification(snap: TtsMediaSnapshot): Notification {
        val launchIntent =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        val contentIntent =
            PendingIntent.getActivity(
                this,
                1,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val prevPending = serviceActionPendingIntent(2, ACTION_PREV)
        val togglePending = serviceActionPendingIntent(3, ACTION_TOGGLE)
        val nextPending = serviceActionPendingIntent(4, ACTION_NEXT)
        val stopPending = serviceActionPendingIntent(5, ACTION_STOP)

        val builder =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_narration)
                .setContentTitle(snap.bookTitle.ifBlank { "Entangle" })
                .setContentText(
                    listOfNotNull(
                        snap.engineLabel.takeIf { it.isNotBlank() },
                        snap.passageLabel.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { if (snap.playing) "Reading aloud" else "Paused" },
                ).setContentIntent(contentIntent)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setOngoing(snap.playing)
                .addAction(android.R.drawable.ic_media_previous, "Previous", prevPending)
                .addAction(
                    if (snap.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (snap.playing) "Pause" else "Play",
                    togglePending,
                ).addAction(android.R.drawable.ic_media_next, "Next", nextPending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)

        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper
                    .MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        }
        return builder.build()
    }

    private fun serviceActionPendingIntent(
        requestCode: Int,
        action: String,
    ): PendingIntent {
        val intent = Intent(this, EntanglePlaybackService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                "Natural Narration",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Offline audiobook-style read-aloud controls"
                setShowBadge(false)
            }
        nm.createNotificationChannel(channel)
    }

    private inner class EntangleSessionPlayer(
        looper: Looper,
    ) : SimpleBasePlayer(looper) {
        private var currentSnap: TtsMediaSnapshot = TtsPlaybackBridge.snapshot.value

        fun applySnapshot(snapshot: TtsMediaSnapshot) {
            currentSnap = snapshot
            invalidateState()
        }

        override fun getState(): State {
            val snap = currentSnap
            val commands =
                Player.Commands
                    .Builder()
                    .addAll(
                        Player.COMMAND_PLAY_PAUSE,
                        Player.COMMAND_STOP,
                        Player.COMMAND_SET_SPEED_AND_PITCH,
                        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_GET_METADATA,
                    ).apply {
                        if (snap.passageOrdinal > 0) add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                        if (snap.passageOrdinal + 1 < snap.totalPassages) add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    }.build()

            val metadata =
                MediaMetadata
                    .Builder()
                    .setTitle(snap.bookTitle.ifBlank { "Entangle" })
                    .setArtist(
                        listOfNotNull(
                            snap.passageLabel.takeIf { it.isNotBlank() },
                            snap.engineLabel.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                    ).build()

            val item =
                MediaItemData
                    .Builder("entangle-passage-${snap.passageOrdinal}")
                    .setMediaItem(
                        MediaItem
                            .Builder()
                            .setMediaId("entangle-passage-${snap.passageOrdinal}")
                            .setMediaMetadata(metadata)
                            .build(),
                    ).setMediaMetadata(metadata)
                    .setIsSeekable(false)
                    .build()

            val playbackState =
                if (!snap.active) {
                    Player.STATE_IDLE
                } else {
                    Player.STATE_READY
                }

            return State
                .Builder()
                .setAvailableCommands(commands)
                .setPlayWhenReady(snap.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(playbackState)
                .setPlaybackParameters(PlaybackParameters(snap.speed.coerceIn(0.5f, 2.5f)))
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(),
                ).setPlaylist(listOf(item))
                .setCurrentMediaItemIndex(0)
                .build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            TtsPlaybackBridge.handler?.onMediaTogglePlayPause(playWhenReady)
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int,
        ): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                -> TtsPlaybackBridge.handler?.onMediaNextPassage()
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                -> TtsPlaybackBridge.handler?.onMediaPreviousPassage()
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
            TtsPlaybackBridge.handler?.onMediaSetSpeed(playbackParameters.speed)
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            TtsPlaybackBridge.handler?.onMediaStop()
            return Futures.immediateVoidFuture()
        }
    }

    companion object {
        private const val CHANNEL_ID = "entangle_narration"
        private const val NOTIFICATION_ID = 4107
        private const val ACTION_PREV = "dev.entangle.app.tts.ACTION_PREV"
        private const val ACTION_TOGGLE = "dev.entangle.app.tts.ACTION_TOGGLE"
        private const val ACTION_NEXT = "dev.entangle.app.tts.ACTION_NEXT"
        private const val ACTION_STOP = "dev.entangle.app.tts.ACTION_STOP"

        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        private var isServiceRunning = false

        @Volatile
        private var isForegroundPromoted = false

        internal fun syncPlayback(
            context: Context,
            snapshot: TtsMediaSnapshot,
        ) {
            TtsPlaybackBridge.update(snapshot)
            if (snapshot.active && snapshot.playing && (!isServiceRunning || !isForegroundPromoted)) {
                val appCtx = context.applicationContext
                mainHandler.post {
                    val latest = TtsPlaybackBridge.snapshot.value
                    if (latest.active && latest.playing && (!isServiceRunning || !isForegroundPromoted)) {
                        runCatching {
                            appCtx.startForegroundService(
                                Intent(appCtx, EntanglePlaybackService::class.java),
                            )
                        }
                    }
                }
            }
        }
    }
}
