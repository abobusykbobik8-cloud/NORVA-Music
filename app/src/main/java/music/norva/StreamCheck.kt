package music.norva

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun audioHeader(data: ByteArray): Boolean {
    if (data.size < 12) return false
    val magic = String(data, 0, 4, Charsets.US_ASCII)
    return magic in setOf("fLaC", "OggS") ||
        (magic == "RIFF" && String(data, 8, 4, Charsets.US_ASCII) == "WAVE") ||
        String(data, 4, 4, Charsets.US_ASCII) == "ftyp" ||
        (magic.startsWith("ID3") && data[3].toInt() in 2..4) ||
        (data[0].toInt() == -1 && (data[1].toInt() and 0xe0) == 0xe0)
}

internal fun truncated(expected: Long, actual: Long): Boolean =
    expected > 0 && actual > 0 && actual + maxOf(2000L, expected / 25) < expected

internal object StreamCheck {
    private val slots = Semaphore(4)

    suspend fun verified(tracks: List<OnlineTrack>): List<OnlineTrack> = coroutineScope {
        tracks.map { track ->
            async(Dispatchers.IO) {
                slots.withPermit {
                    ensureActive()
                    try {
                        track.takeIf { probe(it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        android.util.Log.w("NorvaCatalog", "${track.provider}: ${e.javaClass.simpleName}")
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun probe(track: OnlineTrack): Boolean {
        val uri = OnlineCatalog.streamUri(track.key, track.audio) ?: return false
        val http = URL(uri.toString()).openConnection() as HttpURLConnection
        return try {
            http.connectTimeout = 7000
            http.readTimeout = 8000
            http.setRequestProperty("User-Agent", "NORVAMusic/3.2 (Android music player)")
            http.setRequestProperty("Range", "bytes=0-511")
            http.setRequestProperty("Accept-Encoding", "identity")
            android.util.Log.d("NorvaCatalog", "${track.provider} stream: ${http.responseCode}")
            if (http.responseCode !in listOf(200, 206) || http.url.protocol != "https") return false
            val header = ByteArray(12)
            http.inputStream.use { java.io.DataInputStream(it).readFully(header) }
            audioHeader(header)
        } finally { http.disconnect() }
    }
}
