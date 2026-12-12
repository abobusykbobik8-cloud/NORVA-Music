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

data class QueueEntry(val id: String, val title: String, val artist: String)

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
    val buffering: Boolean = false,
    val format: String = "",
    val source: String = ""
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
    val queueEntries = MutableStateFlow<List<QueueEntry>>(emptyList())
    val playback = MutableStateFlow(Playback())
    val online = MutableStateFlow(OnlineResults())
    private val taste = TasteMemory(app)
    private val savedCatalogue = SavedCatalogue(app)
    val favoriteStreams = MutableStateFlow(savedCatalogue.list())
    val recommendations = MutableStateFlow(OnlineResults())
    val graphics = MutableStateFlow(GlassOptions.load(prefs))
    private val catalogue = linkedMapOf<String, OnlineTrack>()
    private val feedOffsets = hashMapOf<String, Int>()
    private var feedPage = 0
    private var feedRequest: Job? = null
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val busy = MutableStateFlow(false)
    val deadline = MutableStateFlow(0L)
    private val storage = TrackDownloads(app)
    val downloading = MutableStateFlow<Map<String, Int>>(emptyMap())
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
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) publishQueue(player)
                        publish(player)
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        val isOnline = player.currentMediaItem?.mediaId?.let { it.startsWith("audius:") || it.startsWith("commons:") || it.startsWith("archive:") } == true
                        messages.tryEmit(if (isOnline) "Поток недоступен. Проверьте интернет или выберите другой трек."
                            else "Не удалось воспроизвести файл")
                    }
                })
                publishQueue(player)
                publish(player)
                ready.value = true
                sleep(null)
                updateEffects()
            }.onFailure { messages.tryEmit("Не удалось подключиться к плееру") }
        }, executor)
    }

    private fun publishQueue(player: Player) {
        queueEntries.value = List(player.mediaItemCount) { index ->
            val item = player.getMediaItemAt(index)
            QueueEntry(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(),
                item.mediaMetadata.artist?.toString().orEmpty())
        }
    }

    fun enqueue(track: OnlineTrack) {
        val player = controller ?: return
        if (player.mediaItemCount == 0) return stream(track, listOf(track))
        rememberStreams(listOf(track))
        player.addMediaItem(track.mediaItem())
        messages.tryEmit("В конце очереди · ${track.title}")
    }

    fun choose(index: Int, id: String) {
        val player = controller ?: return
        if (index !in 0 until player.mediaItemCount || player.getMediaItemAt(index).mediaId != id) return
        player.seekToDefaultPosition(index)
        player.prepare()
        player.play()
    }

    fun removeQueued(index: Int, id: String) {
        val player = controller ?: return
        if (index != player.currentMediaItemIndex && index in 0 until player.mediaItemCount &&
            player.getMediaItemAt(index).mediaId == id) player.removeMediaItem(index)
    }

    private fun publish(player: Player) {
        playback.value = Playback(player.currentMediaItem?.mediaId,
            player.mediaMetadata.title?.toString().orEmpty(), player.mediaMetadata.artist?.toString().orEmpty(),
            player.isPlaying, player.shuffleModeEnabled, player.repeatMode, player.duration.coerceAtLeast(0),
            player.currentMediaItemIndex, player.mediaItemCount, player.mediaMetadata.artworkUri?.toString(),
            player.playbackState == Player.STATE_BUFFERING && player.playWhenReady, audioFormat(player), player.mediaMetadata.albumTitle?.toString().orEmpty())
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
            val index = queue.indexOfFirst { it.uri == track.uri }
            if (index < 0) return@launch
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
                val result = OnlineCatalog.search(query)
                rememberStreams(result.tracks)
                online.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                android.util.Log.e("NorvaCatalog", e.javaClass.simpleName + " " + e.stackTrace.firstOrNull())
                online.value = OnlineResults(query = query, failed = true)
            }
        }
    }

    fun moreSearch() {
        val previous = online.value
        if (previous.loading || previous.remaining.isEmpty()) return
        online.value = previous.copy(loading = true)
        searchRequest = viewModelScope.launch {
            val result = OnlineCatalog.verifyPage(previous.copy(failed = false))
            rememberStreams(result.tracks)
            online.value = result
        }
    }

    fun stream(track: OnlineTrack, queue: List<OnlineTrack>) {
        val player = controller ?: return
        val streams = queue
        rememberStreams(streams)
        val index = streams.indexOfFirst { it.key == track.key }
        if (index < 0) return
        playRequest?.cancel()
        player.setMediaItems(streams.map(OnlineTrack::mediaItem), index, 0)
        player.prepare()
        player.play()
    }

    private fun audioFormat(player: Player): String {
        val group = player.currentTracks.groups.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }
            ?: return ""
        val index = (0 until group.length).firstOrNull(group::isTrackSelected) ?: return ""
        val format = group.getTrackFormat(index)
        val codec = when (format.sampleMimeType) {
            "audio/mpeg" -> "MP3"
            "audio/mp4a-latm" -> "AAC"
            "audio/flac" -> "FLAC"
            "audio/raw" -> "PCM"
            "audio/vorbis" -> "Vorbis"
            "audio/opus" -> "Opus"
            else -> format.codecs ?: format.sampleMimeType.orEmpty().substringAfter('/')
        }
        return listOfNotNull(
            codec.takeIf { it.isNotBlank() },
            format.sampleRate.takeIf { it > 0 }?.let { "$it Гц" },
            format.channelCount.takeIf { it > 0 }?.let { "$it кан." }
        ).joinToString(" · ")
    }

    fun download(track: OnlineTrack) {
        if (!track.downloadable || track.key in downloading.value) return
        downloading.update { it + (track.key to -1) }
        viewModelScope.launch {
            try {
                storage.save(track) { percent -> downloading.update { it + (track.key to percent) } }
                messages.tryEmit("Трек сохранён в «Скачанное»")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                messages.tryEmit("Каталог не отдал файл. Повторите попытку или проверьте доступность загрузки.")
            } finally {
                downloading.update { it - track.key }
            }
        }
    }

    fun graphics(value: GlassOptions) {
        value.save(prefs)
        graphics.value = value
    }

    private fun rememberStreams(tracks: List<OnlineTrack>) {
        tracks.forEach { catalogue[it.key] = it }
        while (catalogue.size > 800) catalogue.remove(catalogue.keys.first())
    }

    fun moreRecommendations() {
        if (feedRequest?.isActive == true) return
        val existing = recommendations.value.tracks
        recommendations.value = OnlineResults(tracks = existing, loading = true)
        feedRequest = viewModelScope.launch {
            val likes = favorites.value.toSet()
            val profile = withContext(Dispatchers.IO) { taste.snapshot() }.toMutableMap()
            (tracks.value.filter { it.uri in likes }).forEach {
                profile.putIfAbsent(it.uri, Taste(it.artist, ""))
            }
            favoriteStreams.value.forEach {
                profile.putIfAbsent(it.key, Taste(it.artist, it.genre))
            }
            try {
                val seeds = TasteRanker.seeds(profile, likes)
                val seed = seeds[feedPage++ % seeds.size]
                val offset = feedOffsets[seed] ?: 0
                var batch = OnlineCatalog.discover(seed, offset)
                feedOffsets[seed] = offset + 40
                val seen = existing.mapTo(hashSetOf()) { it.key }
                if (batch.none { it.key !in seen } && seed.isNotBlank()) {
                    val fallback = feedOffsets[""] ?: 0
                    batch = OnlineCatalog.discover("", fallback)
                    feedOffsets[""] = fallback + 40
                }
                rememberStreams(batch)
                val ordered = withContext(Dispatchers.Default) {
                    TasteRanker.rank(batch.filter { it.key !in seen }, profile, likes)
                }
                recommendations.value = OnlineResults(tracks = (existing + ordered).takeLast(600), failed = ordered.isEmpty())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recommendations.value = OnlineResults(tracks = existing, failed = true)
            }
        }
    }

    fun resetTaste() {
        feedRequest?.cancel()
        feedRequest = null
        taste.reset()
        feedPage = 0
        feedOffsets.clear()
        recommendations.value = OnlineResults()
        moreRecommendations()
    }

    fun streamInfo(key: String) = catalogue[key] ?: favoriteStreams.value.find { it.key == key }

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
        if (enabled) {
            streamInfo(uri)?.let(savedCatalogue::save)
            dao.favorite(Favorite(uri))
        } else {
            savedCatalogue.remove(uri)
            dao.unfavorite(uri)
        }
        favoriteStreams.value = savedCatalogue.list()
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

    fun updateEffects() = command(EFFECTS, Bundle.EMPTY) {}

    private fun command(name: String, args: Bundle, result: (Bundle) -> Unit) {
        val response = controller?.sendCustomCommand(SessionCommand(name, Bundle.EMPTY), args) ?: return
        response.addListener({ runCatching { response.get().extras }.onSuccess(result) }, executor)
    }

    override fun onCleared() {
        MediaController.releaseFuture(future)
        super.onCleared()
    }
}
