package music.norva

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.room.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

@Entity
data class Track(
    @PrimaryKey val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val file: String,
    val lyrics: String? = null,
    val folder: String? = null
) {
    fun mediaItem(includeArtwork: Boolean) = MediaItem.Builder().setMediaId(uri).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
            .setArtworkData(Artwork.bytes(uri).takeIf { includeArtwork }, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build())
        .build()
}

@Entity
data class Favorite(@PrimaryKey val uri: String)
@Entity
data class Played(@PrimaryKey val uri: String, val timestamp: Long)
@Entity
data class Playlist(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)
@Entity(
    primaryKeys = ["playlist", "uri"],
    foreignKeys = [ForeignKey(entity = Playlist::class, parentColumns = ["id"], childColumns = ["playlist"], onDelete = ForeignKey.CASCADE)]
)
data class PlaylistTrack(val playlist: Long, val uri: String, val added: Long)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM Track ORDER BY title COLLATE NOCASE") fun tracks(): Flow<List<Track>>
    @Query("SELECT uri FROM Favorite") fun favorites(): Flow<List<String>>
    @Query("SELECT t.* FROM Played p JOIN Track t ON p.uri=t.uri ORDER BY p.timestamp DESC") fun history(): Flow<List<Track>>
    @Query("SELECT * FROM Playlist ORDER BY name COLLATE NOCASE") fun playlists(): Flow<List<Playlist>>
    @Query("SELECT * FROM PlaylistTrack ORDER BY added") fun playlistTracks(): Flow<List<PlaylistTrack>>
    @Upsert suspend fun upsert(tracks: List<Track>)
    @Upsert suspend fun played(track: Played)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun favorite(value: Favorite)
    @Query("DELETE FROM Favorite WHERE uri = :uri") suspend fun unfavorite(uri: String)
    @Insert suspend fun create(playlist: Playlist)
    @Delete suspend fun delete(playlist: Playlist)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(track: PlaylistTrack)
    @Query("DELETE FROM PlaylistTrack WHERE playlist = :id AND uri = :uri") suspend fun remove(id: Long, uri: String)
    @Query("DELETE FROM Track WHERE folder IS NULL") suspend fun clearMediaStore()
    @Query("DELETE FROM Track WHERE folder = :folder") suspend fun clearFolder(folder: String)
    @Transaction suspend fun replace(folder: String?, tracks: List<Track>) {
        if (folder == null) clearMediaStore() else clearFolder(folder)
        upsert(tracks)
    }
}

@Database(entities = [Track::class, Favorite::class, Played::class, Playlist::class, PlaylistTrack::class],
    version = 1, exportSchema = false)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    companion object {
        @Volatile private var instance: LibraryDatabase? = null
        fun get(context: Context): LibraryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LibraryDatabase::class.java, "norva.db")
                .build().also { instance = it }
        }
    }
}

private val audioExtensions = setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "oga", "opus")
private fun String.extension() = substringAfterLast('.', "").lowercase()
private fun String.validTag(fallback: String) = takeUnless { it.isBlank() || it == "<unknown>" } ?: fallback

class LocalLibrary(private val context: Context) {
    private val resolver = context.contentResolver
    private val dao = LibraryDatabase.get(context).library()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf("_id", "title", "artist", "album", "duration", "_display_name", "mime_type", "_data")
        val results = mutableListOf<Track>()
        resolver.query(audio, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(5) ?: continue
                if (name.extension() !in audioExtensions) continue
                val sidecar = cursor.getString(7)?.let { path ->
                    val file = java.io.File(path)
                    java.io.File(file.parentFile, file.nameWithoutExtension + ".lrc")
                        .takeIf { it.isFile && it.canRead() }?.let { Uri.fromFile(it).toString() }
                }
                results += Track(ContentUris.withAppendedId(audio, cursor.getLong(0)).toString(),
                    cursor.getString(1).orEmpty().validTag(name.substringBeforeLast('.')),
                    cursor.getString(2).orEmpty().validTag("Неизвестный исполнитель"),
                    cursor.getString(3).orEmpty().validTag("Без альбома"), cursor.getLong(4), name, sidecar)
            }
        } ?: error("Хранилище музыки недоступно")
        dao.replace(null, results)
    }

    private data class Document(val id: String, val name: String, val mime: String)

    suspend fun importFolder(tree: Uri): Int = withContext(Dispatchers.IO) {
        val result = mutableListOf<Track>()
        val pending = ArrayDeque<String>().apply { add(DocumentsContract.getTreeDocumentId(tree)) }
        val visited = hashSetOf<String>()
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            if (!visited.add(parent)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val columns = arrayOf("document_id", "_display_name", "mime_type")
            val entries = resolver.query(children, columns, null, null, null)?.use { cursor ->
                buildList<Document> {
                    while (cursor.moveToNext()) add(Document(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                }
            } ?: error("Папка недоступна")
            val lyrics = entries.filter { it.name.extension() == "lrc" }
                .associateBy { it.name.substringBeforeLast('.').lowercase() }
            entries.forEach { entry ->
                if (entry.mime == DocumentsContract.Document.MIME_TYPE_DIR) pending.add(entry.id)
                if (entry.name.extension() !in audioExtensions) return@forEach
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.id)
                val stem = entry.name.substringBeforeLast('.')
                val lrc = lyrics[stem.lowercase()]?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.id).toString() }
                result += metadata(uri, entry.name, stem, lrc, tree.toString())
            }
        }
        dao.replace(tree.toString(), result)
        result.size
    }

    private fun metadata(uri: Uri, name: String, stem: String, lyrics: String?, folder: String): Track {
        val tags = runCatching {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(context, uri)
                listOf(MediaMetadataRetriever.METADATA_KEY_TITLE, MediaMetadataRetriever.METADATA_KEY_ARTIST,
                    MediaMetadataRetriever.METADATA_KEY_ALBUM, MediaMetadataRetriever.METADATA_KEY_DURATION)
                    .map { retriever.extractMetadata(it).orEmpty() }
            }
        }.getOrDefault(List(4) { "" })
        return Track(uri.toString(), tags[0].validTag(stem), tags[1].validTag("Неизвестный исполнитель"),
            tags[2].validTag("Без альбома"), tags[3].toLongOrNull() ?: 0L, name, lyrics, folder)
    }
}

data class Cover(val bitmap: Bitmap, val color: Int, val jpeg: ByteArray)

object Artwork {
    private val cache = object : LruCache<String, Cover>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Cover) = value.bitmap.byteCount + value.jpeg.size
    }

    fun bytes(uri: String): ByteArray? = cache.get(uri)?.jpeg

    suspend fun load(context: Context, uri: String): Cover? = withContext(Dispatchers.IO) {
        cache.get(uri) ?: runCatching {
            val raw = MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(context, Uri.parse(uri))
                retriever.embeddedPicture
            } ?: return@withContext null
            decode(raw)?.also { cache.put(uri, it) }
        }.getOrNull()
    }

    suspend fun loadOnline(key: String, uri: String): Cover? = withContext(Dispatchers.IO) {
        cache.get(key) ?: runCatching {
            if (Uri.parse(uri).scheme != "https") return@withContext null
            val connection = (java.net.URL(uri).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 8_000
            }
            try {
                if (connection.responseCode != java.net.HttpURLConnection.HTTP_OK) return@withContext null
                val raw = connection.inputStream.use { input ->
                    val result = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (result.size() + count > 2 * 1024 * 1024) return@withContext null
                        result.write(buffer, 0, count)
                    }
                    result.toByteArray()
                }
                decode(raw)?.also { cache.put(key, it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }

    private fun decode(raw: ByteArray): Cover? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth !in 1..16000 || bounds.outHeight !in 1..16000) return null
        val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 720).coerceAtLeast(1))
        val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val preview = Bitmap.createScaledBitmap(bitmap, 1, 1, true)
        val color = preview.getPixel(0, 0).takeIf { Color.alpha(it) > 0 } ?: 0xff264638.toInt()
        if (preview !== bitmap) preview.recycle()
        val jpeg = java.io.ByteArrayOutputStream().use { stream ->
            val scale = minOf(1f, 256f / maxOf(bitmap.width, bitmap.height))
            val thumbnail = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            thumbnail.compress(Bitmap.CompressFormat.JPEG, 78, stream)
            if (thumbnail !== bitmap) thumbnail.recycle()
            stream.toByteArray()
        }
        return Cover(bitmap, color, jpeg)
    }

}

data class Lyric(val time: Long, val text: String)

object Lrc {
    private val timestamp = Regex("""\[(\d{1,4}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offset = Regex("""\[offset\s*:\s*([+-]?\d+)]""", RegexOption.IGNORE_CASE)

    fun parse(source: String): List<Lyric> {
        val adjustment = offset.find(source)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return source.lineSequence().flatMap { line ->
            val marks = timestamp.findAll(line).toList()
            val words = line.substring((marks.lastOrNull()?.range?.last ?: -1) + 1).trim()
            marks.asSequence().map { mark ->
                val (_, minutes, seconds, fraction) = mark.groupValues
                val time = minutes.toLong() * 60_000 + seconds.toLong() * 1000 + fraction.padEnd(3, '0').toLong()
                Lyric((time + adjustment).coerceAtLeast(0), words)
            }
        }.sortedBy { it.time }.toList()
    }
}
