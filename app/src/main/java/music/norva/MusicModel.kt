package music.norva

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executor

data class Playback(
    val id: String? = null,
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val duration: Long = 0,
    val index: Int = 0,
    val queueSize: Int = 0,
    val artworkUri: String? = null,
    val buffering: Boolean = false
)

class MusicModel(private val app: Application) : AndroidViewModel(app) {
    private val dao = LibraryDatabase.get(app).library()
    private val library = LocalLibrary(app)
    private val scanLock = Mutex()
    val prefs = app.getSharedPreferences(SETTINGS, 0)
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val tracks = dao.tracks().stateIn(viewModelScope, sharing, emptyList())
    val favorites = dao.favorites().stateIn(viewModelScope, sharing, emptyList())
    val history = dao.history().stateIn(viewModelScope, sharing, emptyList())
    val playlists = dao.playlists().stateIn(viewModelScope, sharing, emptyList())
    val playlistTracks = dao.playlistTracks().stateIn(viewModelScope, sharing, emptyList())
    val playback = MutableStateFlow(Playback())
    val online = MutableStateFlow(OnlineResults())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val busy = MutableStateFlow(false)
    val deadline = MutableStateFlow(0L)
    val equalizerAvailable = MutableStateFlow<Boolean?>(null)
    val bassAvailable = MutableStateFlow<Boolean?>(null)
    val ready = MutableStateFlow(false)
    private val executor = Executor { app.mainExecutor.execute(it) }
    private val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    private var controller: MediaController? = null
    private var playRequest: Job? = null
    private var searchRequest: Job? = null

    init {
        future.addListener({
            runCatching { future.get() }.onSuccess { player ->
                controller = player
                player.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) = publish(player)
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        val isOnline = player.currentMediaItem?.mediaId?.let(OnlineCatalog::streamUri) != null
                        messages.tryEmit(if (isOnline) "Поток Audius недоступен. Проверьте интернет или выберите другой трек."
                            else "Не удалось воспроизвести файл")
                    }
                })
                publish(player)
                ready.value = true
                sleep(null)
                updateEffects()
            }.onFailure { messages.tryEmit("Не удалось подключиться к плееру") }
        }, executor)
    }

    private fun publish(player: Player) {
        playback.value = Playback(player.currentMediaItem?.mediaId,
            player.mediaMetadata.title?.toString().orEmpty(), player.mediaMetadata.artist?.toString().orEmpty(),
            player.isPlaying, player.shuffleModeEnabled, player.repeatMode, player.duration.coerceAtLeast(0),
            player.currentMediaItemIndex, player.mediaItemCount, player.mediaMetadata.artworkUri?.toString(),
            player.playbackState == Player.STATE_BUFFERING && player.playWhenReady)
    }

    fun scan() = operation { library.refresh() }

    fun importFolder(uri: Uri) = operation {
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val count = library.importFolder(uri)
        messages.tryEmit("Импортировано файлов: $count")
    }

    private fun operation(task: suspend () -> Unit) {
        viewModelScope.launch {
            scanLock.withLock {
                busy.value = true
                try { task() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { messages.tryEmit("Не удалось прочитать хранилище. Проверьте доступ к файлам.") }
                finally { busy.value = false }
            }
        }
    }

    fun play(track: Track, collection: List<Track>) {
        val player = controller ?: return
        val queue = collection.ifEmpty { listOf(track) }
        playRequest?.cancel()
        playRequest = viewModelScope.launch {
            Artwork.load(app, track.uri)
            val index = queue.indexOfFirst { it.uri == track.uri }.coerceAtLeast(0)
            player.setMediaItems(queue.mapIndexed { i, item -> item.mediaItem(i == index) }, index, 0)
            player.prepare()
            player.play()
        }
    }

    fun searchOnline(input: String) {
        val query = input.trim().take(120)
        searchRequest?.cancel()
        if (query.isBlank()) {
            online.value = OnlineResults()
            return
        }
        online.value = OnlineResults(query = query, loading = true)
        searchRequest = viewModelScope.launch {
            try {
                online.value = OnlineResults(query = query, tracks = OnlineCatalog.search(query))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                online.value = OnlineResults(query = query, failed = true)
            }
        }
    }

    fun stream(track: OnlineTrack, queue: List<OnlineTrack>) {
        val player = controller ?: return
        val index = queue.indexOfFirst { it.id == track.id }
        if (index < 0) return
        playRequest?.cancel()
        player.setMediaItems(queue.map(OnlineTrack::mediaItem), index, 0)
        player.prepare()
        player.play()
    }

    fun toggle() {
        controller?.let { player ->
            if (player.playWhenReady) player.pause()
            else {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        }
    }
    fun next() { controller?.seekToNextMediaItem() }
    fun previous() { controller?.seekToPrevious() }
    fun position(): Long = controller?.currentPosition?.coerceAtLeast(0) ?: 0L
    fun seek(position: Long) { controller?.seekTo(position) }
    fun shuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun repeat() { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3 } }
    fun favorite(uri: String, enabled: Boolean) = viewModelScope.launch {
        if (enabled) dao.favorite(Favorite(uri)) else dao.unfavorite(uri)
    }
    fun create(name: String) = viewModelScope.launch { dao.create(Playlist(name = name.trim())) }
    fun delete(playlist: Playlist) = viewModelScope.launch { dao.delete(playlist) }
    fun inPlaylist(id: Long, uri: String, enabled: Boolean) = viewModelScope.launch {
        if (enabled) dao.add(PlaylistTrack(id, uri, System.currentTimeMillis())) else dao.remove(id, uri)
    }

    fun sleep(minutes: Int?) {
        val args = Bundle().apply { minutes?.let { putInt("minutes", it) } }
        command(SLEEP, args) { deadline.value = it.getLong("deadline") }
    }

    fun updateEffects() = command(EFFECTS, Bundle.EMPTY) {
        equalizerAvailable.value = it.getBoolean("equalizer")
        bassAvailable.value = it.getBoolean("bass")
    }

    private fun command(name: String, args: Bundle, result: (Bundle) -> Unit) {
        val response = controller?.sendCustomCommand(SessionCommand(name, Bundle.EMPTY), args) ?: return
        response.addListener({ runCatching { response.get().extras }.onSuccess(result) }, executor)
    }

    override fun onCleared() {
        MediaController.releaseFuture(future)
        super.onCleared()
    }
}
