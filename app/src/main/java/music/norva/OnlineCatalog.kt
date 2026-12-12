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
    val key get() = if (audio == null) "audius:$id" else "commons:$id"
    val provider get() = if (audio == null) "Audius" else "Wikimedia Commons"
    val storedId get() = if (audio == null) id else "commons_$id"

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

    suspend fun search(query: String): OnlineResults = supervisorScope {
        val audius = async(Dispatchers.IO) { fetchOrNull { searchAudius(query) } }
        val commons = async(Dispatchers.IO) { fetchOrNull { searchCommons(query) } }
        val a = audius.await()
        val b = commons.await()
        val ordered = (a.orEmpty() + b.orEmpty()).distinctBy { it.key }.sortedWith(
            compareByDescending<OnlineTrack> { relevance(query, it) }.thenBy { it.provider }
        )
        val relevant = ordered.filter { relevance(query, it) >= 70 }
        OnlineResults(query, failed = a == null && b == null, partial = (a == null) xor (b == null),
            remaining = relevant).let { verifyPage(it) }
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
    } catch (_: Exception) {
        null
    }

    suspend fun discover(query: String, offset: Int): List<OnlineTrack> = withContext(Dispatchers.IO) {
        searchAudius(query, offset)
    }

    private fun searchAudius(query: String, offset: Int = 0): List<OnlineTrack> {
        val params = listOf("limit" to "40", "offset" to offset.toString(), "app_name" to "NORVA")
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

    private fun words(value: String) = value.lowercase(Locale.ROOT).replace('ё', 'е')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun relevance(query: String, track: OnlineTrack): Int {
        val q = words(query)
        val title = words(track.title)
        val artist = words(track.artist)
        val all = "$title $artist".split(' ').toSet()
        return when {
            q.isEmpty() -> 0
            title == q -> 110
            artist == q -> 105
            q == "$title $artist" || q == "$artist $title" -> 110
            q.split(' ').all { it in all } -> 85
            title.contains(q) || artist.contains(q) -> 70
            else -> q.split(' ').count { it in all }.coerceAtMost(40)
        }
    }

    private fun json(endpoint: String, vararg params: Pair<String, String>): JSONObject {
        val uri = Uri.parse(endpoint).buildUpon().apply {
            params.forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build()
        val connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7_000
            readTimeout = 9_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "NORVAMusic/3.1 (Android music player)")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
