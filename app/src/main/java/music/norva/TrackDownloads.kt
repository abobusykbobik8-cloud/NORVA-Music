package music.norva

import android.content.Context
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection

const val DOWNLOAD_FOLDER = "norva:downloads"
private const val MAX_DOWNLOAD_BYTES = 250L * 1024 * 1024

class TrackDownloads(private val context: Context) {
    suspend fun save(track: OnlineTrack, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val url = OnlineCatalog.downloadUrl(track)
        val directory = File(context.filesDir, "tracks").apply { mkdirs() }
        val target = File(directory, "${track.storedId}.audio")
        val temporary = File.createTempFile("norva-", ".part", context.cacheDir)
        try {
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
            }
            try {
                check(connection.responseCode == HttpURLConnection.HTTP_OK)
                check(connection.url.protocol == "https")
                val type = connection.contentType.orEmpty().substringBefore(';').trim()
                check(type.startsWith("audio/") || type in setOf("application/octet-stream", "video/mp4", "application/ogg"))
                val length = connection.contentLengthLong
                check(length <= MAX_DOWNLOAD_BYTES)
                var total = 0L
                var last = -1
                connection.inputStream.use { input ->
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            total += size
                            check(total <= MAX_DOWNLOAD_BYTES)
                            output.write(buffer, 0, size)
                            if (length > 0) {
                                val percent = (total * 100 / length).toInt().coerceIn(0, 100)
                                if (percent != last) {
                                    last = percent
                                    progress(percent)
                                }
                            }
                        }
                    }
                }
                check(total > 0 && (length <= 0 || total == length))
            } finally {
                connection.disconnect()
            }
            coroutineContext.ensureActive()
            val reader = android.media.MediaMetadataRetriever()
            val duration = try {
                reader.setDataSource(temporary.absolutePath)
                check(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
                reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { reader.release() }
            check(duration > 0 && !truncated(track.duration, duration))
            check(temporary.renameTo(target))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
            val item = Track(uri.toString(), track.title, track.artist, track.attribution.ifBlank { track.provider }, duration, target.name,
                folder = DOWNLOAD_FOLDER)
            LibraryDatabase.get(context).library().upsert(listOf(item))
        } finally {
            temporary.delete()
        }
    }
}
