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
    private val taste by lazy { TasteMemory(this) }
    private var listening: androidx.media3.common.MediaItem? = null
    private var audibleSince = 0L
    private var heard = 0L
    private var duration = 0L
    private var fadeStart = 0L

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
                    sampleListening(end = true, skip = reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                        reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
                    listening = mediaItem
                    heard = 0
                    this@PlaybackService.duration = 0
                    audibleSince = 0L
                    lastPlayed = null
                    fadeStart = SystemClock.elapsedRealtime()
                    player.setWakeMode(if (mediaItem?.localConfiguration?.uri?.scheme == "https") C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    Waveform.learning = isPlaying
                    if (!isPlaying) {
                        sampleListening()
                        audibleSince = 0L
                    } else {
                        audibleSince = SystemClock.elapsedRealtime()
                    }
                }
                override fun onEvents(player: Player, events: Player.Events) {
                    val item = player.currentMediaItem ?: return
                    val expected = item.requestMetadata.extras?.getLong("expectedMs") ?: 0L
                    if (player.playbackState == Player.STATE_READY && truncated(expected, player.duration)) {
                        player.stop()
                        android.widget.Toast.makeText(this@PlaybackService,
                            "Источник вернул неполную запись", android.widget.Toast.LENGTH_LONG).show()
                        return
                    }
                    if (!player.isPlaying) return
                    val id = item.mediaId
                    this@PlaybackService.duration = player.duration.coerceAtLeast(0)
                    if (listening?.mediaId == id && audibleSince == 0L) audibleSince = SystemClock.elapsedRealtime()
                    if (id == lastPlayed) return
                    lastPlayed = id
                    taste.record(id, player.mediaMetadata.artist?.toString().orEmpty(),
                        item.requestMetadata.extras?.getString("genre").orEmpty(), start = true)
                    if (item.localConfiguration?.uri?.scheme == "https") return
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
        serviceScope.launch {
            var nextSample = 0L
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                if (player.isPlaying && now >= nextSample) {
                    sampleListening()
                    nextSample = now + 8000
                }
                val fade = getSharedPreferences(SETTINGS, MODE_PRIVATE).getInt("fade", 0) * 1000L
                val elapsed = now - fadeStart
                val remaining = player.duration - player.currentPosition
                val volume = if (fade > 0 && player.isPlaying) {
                    val enter = (elapsed.toFloat() / fade).coerceIn(0f, 1f)
                    val exit = if (player.hasNextMediaItem() && remaining >= 0)
                        (remaining.toFloat() / fade).coerceIn(0f, 1f) else 1f
                    minOf(enter, exit)
                } else 1f
                if (player.volume != volume) player.volume = volume
                delay(if (fade > 0 && player.isPlaying) 50 else 500)
            }
        }
    }

    private fun sampleListening(end: Boolean = false, skip: Boolean = false) {
        val item = listening ?: return
        val now = SystemClock.elapsedRealtime()
        val delta = if (audibleSince == 0L) 0L else (now - audibleSince).coerceAtLeast(0L)
        if (audibleSince != 0L) audibleSince = now
        heard += delta
        if (delta == 0L && (!end || heard == 0L)) return
        val ratio = if (duration > 0) (heard.toFloat() / duration).coerceIn(0f, 1f) else null
        taste.record(item.mediaId, item.mediaMetadata.artist?.toString().orEmpty(),
            item.requestMetadata.extras?.getString("genre").orEmpty(), seconds = delta / 1000f,
            skip = end && skip && heard < 30_000 && (ratio ?: 0f) < .5f,
            finish = ratio.takeIf { end }, spectrum = Waveform.spectrum.takeIf { delta >= 1000 })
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
            val resolved = mediaItems.map { item ->
                val uri = OnlineCatalog.streamUri(item.mediaId, item.requestMetadata.mediaUri?.toString())
                    ?: android.net.Uri.parse(item.mediaId).takeIf { it.scheme == "content" }
                if (uri == null) return Futures.immediateFailedFuture(IllegalArgumentException("Invalid media ID"))
                item.buildUpon().setUri(uri).build()
            }
            return Futures.immediateFuture(resolved)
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
        sampleListening(end = true)
        Waveform.learning = false
        serviceScope.cancel()
        session?.release()
        player.release()
        super.onDestroy()
    }
}
