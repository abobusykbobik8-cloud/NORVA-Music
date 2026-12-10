package music.norva

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*

const val EFFECTS = "music.norva.EFFECTS"
const val SLEEP = "music.norva.SLEEP"
const val SETTINGS = "preferences"

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sound = EqualizerProcessor()
    private var timer: CountDownTimer? = null
    private var deadline = 0L
    private var lastPlayed: String? = null

    override fun onCreate() {
        super.onCreate()
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(sound, TeeAudioProcessor(Waveform)))
                    .build()
        }
        player = ExoPlayer.Builder(this, renderers).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                    val online = mediaItem?.mediaId?.let(OnlineCatalog::streamUri) != null
                    player.setWakeMode(if (online) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
                }
                override fun onEvents(player: Player, events: Player.Events) {
                    if (!player.isPlaying) return
                    val id = player.currentMediaItem?.mediaId ?: return
                    if (id == lastPlayed || OnlineCatalog.streamUri(id) != null) return
                    lastPlayed = id
                    serviceScope.launch {
                        LibraryDatabase.get(this@PlaybackService).library().played(Played(id, System.currentTimeMillis()))
                    }
                }
            })
        }
        configureEffects()
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(activity).setCallback(callback).build()
    }

    private val callback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val result = super.onConnect(session, controller)
            if (controller.packageName != packageName) {
                if (!result.isAccepted) return result
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(result.availableSessionCommands)
                    .setAvailablePlayerCommands(result.availablePlayerCommands.buildUpon()
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .build())
                    .build()
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(result.availableSessionCommands.buildUpon()
                    .add(SessionCommand(EFFECTS, Bundle.EMPTY)).add(SessionCommand(SLEEP, Bundle.EMPTY)).build())
                .build()
        }

        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: List<androidx.media3.common.MediaItem>): ListenableFuture<List<androidx.media3.common.MediaItem>> {
            if (controller.packageName != packageName) return super.onAddMediaItems(session, controller, mediaItems)
            return Futures.immediateFuture(mediaItems.mapNotNull { item ->
                val uri = OnlineCatalog.streamUri(item.mediaId)
                    ?: android.net.Uri.parse(item.mediaId).takeIf { it.scheme == "content" }
                uri?.let { item.buildUpon().setUri(it).build() }
            })
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val data = when (customCommand.customAction) {
                EFFECTS -> {
                    configureEffects()
                    Bundle.EMPTY
                }
                SLEEP -> {
                    if (args.containsKey("minutes")) setTimer(args.getInt("minutes").coerceIn(0, 180))
                    Bundle().apply { putLong("deadline", deadline) }
                }
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, data))
        }
    }

    private fun configureEffects() {
        sound.configure(getSharedPreferences(SETTINGS, MODE_PRIVATE))
    }

    private fun setTimer(minutes: Int) {
        timer?.cancel()
        deadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0
        timer = if (minutes == 0) null else object : CountDownTimer(minutes * 60_000L, 60_000L) {
            override fun onTick(millisUntilFinished: Long) = Unit
            override fun onFinish() {
                deadline = 0
                player.pause()
            }
        }.start()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        timer?.cancel()
        serviceScope.cancel()
        session?.release()
        player.release()
        super.onDestroy()
    }
}
