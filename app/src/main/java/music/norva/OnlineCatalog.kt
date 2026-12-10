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
    val downloadable: Boolean = false, val external: String? = null
) {
    val key get() = if (external == null) "audius:$id" else "apple:$id"

    fun mediaItem() = MediaItem.Builder().setMediaId(key)
        .setUri(requireNotNull(OnlineCatalog.streamUri(key)))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setArtworkUri(artwork?.let(Uri::parse)).build())
        .build()
}

data class OnlineResults(
    val query: String = "",
    val tracks: List<OnlineTrack> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
    val partial: Boolean = false
)

object OnlineCatalog {
    private const val API = "https://api.audius.co/v1"
    private val idPattern = Regex("[A-Za-z0-9]{1,32}")

    fun streamUri(key: String): Uri? {
        val id = key.removePrefix("audius:")
        return if (key.startsWith("audius:") && idPattern.matches(id))
            Uri.parse("$API/tracks/$id/stream?app_name=NORVA") else null
    }

    fun downloadUrl(track: OnlineTrack): URL {
        require(track.external == null && track.downloadable && idPattern.matches(track.id))
        return URL("$API/tracks/${track.id}/download?app_name=NORVA")
    }

    suspend fun search(query: String): OnlineResults = supervisorScope {
        val audius = async(Dispatchers.IO) { fetchOrNull { searchAudius(query) } }
        val apple = async(Dispatchers.IO) { fetchOrNull { searchApple(query) } }
        val a = audius.await()
        val b = apple.await()
        val ordered = (a.orEmpty() + b.orEmpty()).distinctBy { it.key }.sortedWith(
            compareByDescending<OnlineTrack> { relevance(query, it) }.thenBy { it.external != null }
        )
        OnlineResults(query, ordered, failed = a == null && b == null, partial = (a == null) xor (b == null))
    }

    private inline fun <T> fetchOrNull(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun searchAudius(query: String): List<OnlineTrack> {
        val results = json("$API/tracks/search", "query" to query, "limit" to "40", "app_name" to "NORVA")
            .getJSONArray("data")
        return buildList {
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val id = item.optString("id")
                val name = item.optString("title").trim()
                if (!idPattern.matches(id) || name.isEmpty() || !item.optBoolean("is_streamable") ||
                    item.optBoolean("is_stream_gated") || item.optBoolean("is_unlisted")) continue
                val images = item.optJSONObject("artwork")
                val cover = listOf("480x480", "150x150").firstNotNullOfOrNull { images?.optString(it)?.let(::https) }
                val artist = item.optJSONObject("user")?.optString("name")?.trim().orEmpty()
                add(OnlineTrack(id, name, artist.ifBlank { "Audius" }, item.optLong("duration") * 1000, cover,
                    downloadable = item.optBoolean("is_downloadable") && !item.optBoolean("is_download_gated")
                        && item.isNull("download_conditions")))
            }
        }
    }

    private fun searchApple(query: String): List<OnlineTrack> {
        val country = Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"
        val results = json("https://itunes.apple.com/search", "term" to query, "country" to country,
            "entity" to "song", "limit" to "20").getJSONArray("results")
        return buildList {
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val id = item.optLong("trackId")
                val name = item.optString("trackName").trim()
                val link = https(item.optString("trackViewUrl")) ?: continue
                if (id <= 0 || name.isBlank()) continue
                val title = OnlineTrack(id.toString(), name, item.optString("artistName"),
                    item.optLong("trackTimeMillis"), https(item.optString("artworkUrl100")), external = link)
                if (relevance(query, title) >= 70) add(title)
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
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
