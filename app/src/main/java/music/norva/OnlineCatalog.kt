package music.norva

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class OnlineTrack(
    val id: String, val title: String, val artist: String, val duration: Long, val artwork: String?,
    val downloadable: Boolean = false, val genre: String = "", val audio: String? = null,
    val attribution: String = ""
) {
    private val archive get() = audio?.startsWith("https://archive.org/download/") == true
    val key get() = when { archive -> "archive:$id"; audio == null -> "audius:$id"; else -> "commons:$id" }
    val provider get() = when { archive -> "Internet Archive"; audio == null -> "Audius"; else -> "Wikimedia Commons" }
    val storedId get() = if (audio == null) id else key.replace(':', '_')

    fun mediaItem() = MediaItem.Builder().setMediaId(key)
        .setUri(requireNotNull(OnlineCatalog.streamUri(key, audio)))
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(audio?.let(Uri::parse))
            .setExtras(android.os.Bundle().apply { putString("genre", genre); putLong("expectedMs", duration) }).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setGenre(genre)
            .setAlbumTitle(attribution.ifBlank { provider }).setArtworkUri(artwork?.let(Uri::parse)).build())
        .build()
}

data class OnlineResults(
    val query: String = "",
    val tracks: List<OnlineTrack> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val partial: Boolean = false,
    val remaining: List<OnlineTrack> = emptyList()
)

object OnlineCatalog {
    private const val API = "https://api.audius.co/v1"
    private val idPattern = Regex("[A-Za-z0-9]{1,32}")

    fun streamUri(key: String, audio: String? = null): Uri? {
        if (key.matches(Regex("archive:[a-f0-9]{32}"))) {
            return audio?.let(Uri::parse)?.takeIf {
                it.scheme == "https" && it.authority == "archive.org" && it.pathSegments.size == 3 &&
                    it.pathSegments.first() == "download" && it.lastPathSegment?.endsWith(".mp3", true) == true
            }
        }
        if (key.startsWith("commons:") && key.substringAfter(':').toLongOrNull() != null) {
            return audio?.let(Uri::parse)?.takeIf {
                it.scheme == "https" && it.host == "upload.wikimedia.org" && it.path.orEmpty().startsWith("/wikipedia/commons/")
            }
        }
        val id = key.removePrefix("audius:")
        return if (key.startsWith("audius:") && idPattern.matches(id))
            Uri.parse("$API/tracks/$id/stream?app_name=NORVA") else null
    }

    fun downloadUrl(track: OnlineTrack): URL {
        require(track.downloadable && idPattern.matches(track.id))
        if (track.audio != null) return URL(requireNotNull(streamUri(track.key, track.audio)).toString())
        return URL("$API/tracks/${track.id}/download?app_name=NORVA")
    }

    suspend fun search(query: String): OnlineResults = withContext(Dispatchers.IO) {
        val first = lookup(query)
        if (!first.failed || first.remaining.isNotEmpty()) return@withContext first
        delay(700)
        lookup(query)
    }

    private suspend fun lookup(query: String): OnlineResults = supervisorScope {
        val sources = SearchTerms.queries(query).map { term ->
            async(Dispatchers.IO) { fetchOrNull { searchAudius(term, limit = 100) } }
        } + listOf(
            async(Dispatchers.IO) { fetchOrNull { searchCommons(query) } },
            async(Dispatchers.IO) { fetchOrNull { ArchiveMusic.find(query) } }
        )
        val responses = sources.awaitAll()
        android.util.Log.d("NorvaCatalog", "Source counts: ${responses.map { it?.size }}")
        val relevant = responses.filterNotNull().flatten().distinctBy { it.key }
            .map { it to SearchTerms.score(query, it.title, it.artist) }
            .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        verifyPage(OnlineResults(query, failed = responses.all { it == null },
            partial = responses.any { it == null }, remaining = relevant))
    }

    suspend fun verifyPage(results: OnlineResults): OnlineResults {
        val batch = results.remaining.take(12)
        val available = StreamCheck.verified(batch)
        return results.copy(tracks = results.tracks + available, remaining = results.remaining.drop(batch.size),
            loading = false, failed = results.failed || (batch.isNotEmpty() && available.isEmpty() && results.tracks.isEmpty()))
    }

    private inline fun <T> fetchOrNull(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        android.util.Log.w("NorvaCatalog", e.javaClass.simpleName)
        null
    }

    suspend fun discover(query: String, offset: Int): List<OnlineTrack> = withContext(Dispatchers.IO) {
        searchAudius(query, offset)
    }

    private fun searchAudius(query: String, offset: Int = 0, limit: Int = 40): List<OnlineTrack> {
        val params = listOf("limit" to limit.toString(), "offset" to offset.toString(), "app_name" to "NORVA")
        val results = if (query.isBlank()) json("$API/tracks/trending", *params.toTypedArray())
            else json("$API/tracks/search", *(params + ("query" to query)).toTypedArray())
        val data = results.getJSONArray("data")
        return buildList {
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id")
                val name = item.optString("title").trim()
                if (!idPattern.matches(id) || name.isEmpty() || !item.optBoolean("is_streamable") ||
                    item.optBoolean("is_stream_gated") || item.optBoolean("is_unlisted") ||
                    item.optBoolean("is_delete") || !item.optBoolean("is_available", true) ||
                    !item.isNull("stream_conditions") || item.optLong("duration") <= 0 ||
                    item.optJSONObject("access")?.optBoolean("stream", true) == false ||
                    item.optString("track_cid").isBlank() || item.isNull("track_cid")) continue
                val images = item.optJSONObject("artwork")
                val cover = listOf("480x480", "150x150").firstNotNullOfOrNull { images?.optString(it)?.let(::https) }
                val artist = item.optJSONObject("user")?.optString("name")?.trim().orEmpty()
                add(OnlineTrack(id, name, artist.ifBlank { "Audius" }, item.optLong("duration") * 1000, cover,
                    downloadable = item.optBoolean("is_downloadable") && !item.optBoolean("is_download_gated")
                        && item.optJSONObject("access")?.optBoolean("download", true) != false
                        && item.isNull("download_conditions"), genre = item.optString("genre").takeUnless { it == "null" }.orEmpty()))
            }
        }
    }

    private fun searchCommons(query: String): List<OnlineTrack> {
        val pages = json("https://commons.wikimedia.org/w/api.php",
            "action" to "query", "generator" to "search", "gsrsearch" to "filetype:audio music $query",
            "gsrnamespace" to "6", "gsrlimit" to "24", "prop" to "imageinfo",
            "iiprop" to "url|mime|extmetadata", "format" to "json")
            .optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        return buildList {
            for (key in pages.keys()) {
                val page = pages.optJSONObject(key) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val metadata = info.optJSONObject("extmetadata") ?: continue
                fun tag(name: String) = metadata.optJSONObject(name)?.optString("value").orEmpty()
                val license = tag("LicenseShortName")
                if (!license.startsWith("CC BY") && !license.startsWith("CC0") && license != "Public domain") continue
                val audio = info.optString("url")
                val id = page.optLong("pageid").toString()
                if (streamUri("commons:$id", audio) == null) continue
                val extension = Uri.parse(audio).lastPathSegment.orEmpty().substringAfterLast('.').lowercase(Locale.ROOT)
                if (extension !in setOf("mp3", "ogg", "oga", "opus", "flac", "wav", "aac", "m4a")) continue
                val title = page.optString("title").substringAfter(':').substringBeforeLast('.').replace('_', ' ')
                val artist = android.text.Html.fromHtml(tag("Artist"), android.text.Html.FROM_HTML_MODE_COMPACT)
                    .toString().trim().take(100).ifBlank { "Wikimedia Commons" }
                val credit = "$license · ${info.optString("descriptionurl")}"
                add(OnlineTrack(id, title, artist, 0, null, downloadable = true, audio = audio, attribution = credit))
            }
        }
    }

    private fun https(value: String): String? = value.takeIf { Uri.parse(it).scheme == "https" }

    internal fun json(endpoint: String, vararg params: Pair<String, String>): JSONObject {
        val uri = Uri.parse(endpoint).buildUpon().apply {
            params.forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build()
        val connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7_000
            readTimeout = 9_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "NORVAMusic/3.2 (Android music player)")
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                android.util.Log.w("NorvaCatalog", "${uri.host} HTTP ${connection.responseCode}")
                error("Catalogue unavailable")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
