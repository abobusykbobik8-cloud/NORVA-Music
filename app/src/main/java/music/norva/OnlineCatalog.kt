package music.norva

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class OnlineTrack(val id: String, val title: String, val artist: String, val duration: Long, val artwork: String?) {
    val key: String get() = "audius:$id"

    fun mediaItem(): MediaItem = MediaItem.Builder().setMediaId(key)
        .setUri(requireNotNull(OnlineCatalog.streamUri(key)))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setArtworkUri(artwork?.let(Uri::parse)).build())
        .build()
}

data class OnlineResults(
    val query: String = "",
    val tracks: List<OnlineTrack> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false
)

object OnlineCatalog {
    private const val API = "https://api.audius.co/v1"
    private val idPattern = Regex("[A-Za-z0-9]{1,32}")

    fun streamUri(key: String): Uri? {
        if (!key.startsWith("audius:")) return null
        val id = key.removePrefix("audius:")
        if (!idPattern.matches(id)) return null
        return Uri.parse("$API/tracks/$id/stream?app_name=NORVA")
    }

    suspend fun search(query: String): List<OnlineTrack> = withContext(Dispatchers.IO) {
        val endpoint = Uri.parse("$API/tracks/search").buildUpon()
            .appendQueryParameter("query", query).appendQueryParameter("limit", "25")
            .appendQueryParameter("app_name", "NORVA").build()
        val connection = (URL(endpoint.toString()).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val results = JSONObject(payload).getJSONArray("data")
            buildList<OnlineTrack> {
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    val name = item.optString("title").trim()
                    if (!idPattern.matches(id) || name.isEmpty() || !item.optBoolean("is_streamable") ||
                        item.optBoolean("is_stream_gated") || item.optBoolean("is_unlisted")) continue
                    val images = item.optJSONObject("artwork")
                    val cover = listOf("480x480", "150x150").firstNotNullOfOrNull { size ->
                        images?.optString(size)?.takeIf { Uri.parse(it).scheme == "https" }
                    }
                    val artist = item.optJSONObject("user")?.optString("name")?.trim().orEmpty()
                    add(OnlineTrack(id, name, artist.ifBlank { "Audius" }, item.optLong("duration") * 1000, cover))
                }
            }.distinctBy { it.id }
        } finally {
            connection.disconnect()
        }
    }
}
