package music.norva

import android.net.Uri
import kotlinx.coroutines.*

internal object ArchiveMusic {
    private val license = Regex("""https?://creativecommons\.org/(?:licenses/(?:by(?:-nc)?(?:-sa|-nd)?|publicdomain)|publicdomain/(?:zero|mark))(?:/[0-9.]+)?/?""")
    private val safeId = Regex("[a-zA-Z0-9_.-]{1,160}")

    suspend fun find(input: String): List<OnlineTrack> = coroutineScope {
        val text = SearchTerms.clean(input)
        if (text.isBlank()) return@coroutineScope emptyList()
        val expression = """mediatype:audio AND (collection:jamendo-albums OR collection:netlabels OR collection:freemusicarchive) AND licenseurl:*creativecommons.org* AND (title:"$text" OR creator:"$text")"""
        val response = OnlineCatalog.json("https://archive.org/advancedsearch.php",
            "q" to expression, "rows" to "4", "fl[]" to "identifier", "output" to "json")
        val docs = response.getJSONObject("response").getJSONArray("docs")
        (0 until docs.length()).map { i ->
            async(Dispatchers.IO) {
                val id = docs.getJSONObject(i).getString("identifier")
                try { files(id) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { emptyList() }
            }
        }.awaitAll().flatten()
    }

    private fun files(id: String): List<OnlineTrack> {
        if (!safeId.matches(id) || id.all { it == '.' }) return emptyList()
        val data = OnlineCatalog.json("https://archive.org/metadata/$id")
        val meta = data.getJSONObject("metadata")
        val rights = meta.optString("licenseurl")
        if (!license.matches(rights) || meta.optBoolean("access-restricted-item")) return emptyList()
        val files = data.getJSONArray("files")
        return buildList {
            for (i in 0 until files.length()) {
                val item = files.getJSONObject(i)
                val file = item.optString("name")
                if (!file.endsWith(".mp3", true) || '/' in file || item.optBoolean("private")) continue
                val hash = item.optString("md5")
                if (!hash.matches(Regex("[a-f0-9]{32}"))) continue
                val title = item.optString("title").ifBlank { file.dropLast(4).replace('_',' ') }
                val author = item.optString("creator").ifBlank { meta.optString("creator", "Internet Archive") }
                val url = "https://archive.org/download/$id/${Uri.encode(file)}"
                val seconds = item.optString("length").split(':').fold(0.0) { n, s -> n * 60 + (s.toDoubleOrNull() ?: 0.0) }
                add(OnlineTrack(hash, title, author, (seconds * 1000).toLong(), null, true,
                    item.optString("genre"), url, "$rights · https://archive.org/details/$id"))
            }
        }
    }
}
