package music.norva

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

data class Taste(
    val artist: String, val genre: String, val seconds: Float = 0f, val starts: Int = 0,
    val skips: Int = 0, val completion: Float = 0f, val bass: Float = 0f, val mid: Float = 0f,
    val treble: Float = 0f, val samples: Int = 0, val last: Long = 0L
)

object TasteRanker {
    fun affinity(id: String, taste: Taste, favorites: Set<String>): Double =
        (if (id in favorites) 5.0 else 0.0) + ln(1.0 + taste.seconds / 30.0) +
            min(taste.starts, 8) * .32 + taste.completion * 1.8 - min(taste.skips, 8) * 1.3

    // Retain explicit likes and halve the influence of implicit feedback every 45 days.
    private fun weight(id: String, item: Taste, favorites: Set<String>, now: Long): Double {
        val days = if (item.last <= 0L) 0.0 else (now - item.last).coerceAtLeast(0L) / 86400000.0
        return affinity(id, item, emptySet()) * .5.pow(days / 45) + if (id in favorites) 5.0 else 0.0
    }

    private fun key(text: String) = text.trim().lowercase(Locale.ROOT)

    fun seeds(memory: Map<String, Taste>, favorites: Set<String>): List<String> {
        val now = System.currentTimeMillis()
        val categories = linkedMapOf<String, Double>()
        memory.forEach { (id, taste) ->
            val weight = weight(id, taste, favorites, now)
            for (name in listOf(taste.genre, taste.artist)) {
                if (name.isBlank() || name in setOf("Audius", "Wikimedia Commons", "Неизвестный исполнитель")) continue
                categories[name] = categories.getOrDefault(name, 0.0) + weight
            }
        }
        return categories.entries.filter { it.value > .2 }.sortedByDescending { it.value }.take(3).map { it.key } + ""
    }

    fun rank(candidates: List<OnlineTrack>, memory: Map<String, Taste>, favorites: Set<String>): List<OnlineTrack> {
        val now = System.currentTimeMillis()
        val artists = hashMapOf<String, Double>()
        val genres = hashMapOf<String, Double>()
        val sound = DoubleArray(3)
        memory.forEach { (id, item) ->
            val weight = weight(id, item, favorites, now)
            if (item.artist.isNotBlank()) artists.merge(key(item.artist), weight, Double::plus)
            if (item.genre.isNotBlank()) genres.merge(key(item.genre), weight, Double::plus)
            if (weight > 0 && item.samples > 0) {
                sound[0] += item.bass * weight
                sound[1] += item.mid * weight
                sound[2] += item.treble * weight
            }
        }
        val norm = sqrt(sound.sumOf { it * it })
        fun score(candidate: OnlineTrack): Double {
            val item = memory[candidate.key]
            val artist = artists[key(candidate.artist)] ?: 0.0
            val genre = genres[key(candidate.genre)] ?: 0.0
            val sonic = if (item != null && item.samples > 0 && norm > 0) {
                val length = sqrt(item.bass * item.bass + item.mid * item.mid + item.treble * item.treble)
                if (length > 0) (sound[0] * item.bass + sound[1] * item.mid + sound[2] * item.treble) / (norm * length) else 0.0
            } else 0.0
            val recent = item != null && item.last > 0 && now - item.last in 0L..1800000L
            val novelty = when {
                item == null -> 1.5
                recent -> -3.0
                else -> -.2 * min(item.starts, 10)
            }
            return artist.coerceIn(-7.0, 7.0) * .55 + genre.coerceIn(-10.0, 10.0) * .72 +
                sonic * 2.5 + novelty - (item?.skips ?: 0) * 1.15
        }
        val sorted = candidates.distinctBy { it.key }.map { it to score(it) }.sortedByDescending { it.second }.map { it.first }
        val counts = hashMapOf<String, Int>()
        return sorted.partition { counts.merge(key(it.artist), 1, Int::plus)!! <= 2 }.let { it.first + it.second }
    }
}

class TasteMemory(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("taste_v4", Context.MODE_PRIVATE)

    fun snapshot(): Map<String, Taste> = synchronized(lock) {
        val json = read()
        json.keys().asSequence().mapNotNull { id ->
            val v = json.optJSONObject(id) ?: return@mapNotNull null
            id to Taste(v.optString("a"), v.optString("g"), v.optDouble("s", 0.0).toFloat(),
                v.optInt("n"), v.optInt("k"), v.optDouble("c", 0.0).toFloat(),
                v.optDouble("b", 0.0).toFloat(), v.optDouble("m", 0.0).toFloat(),
                v.optDouble("h", 0.0).toFloat(), v.optInt("f"), v.optLong("t"))
        }.toMap()
    }

    fun record(id: String, artist: String, genre: String, seconds: Float = 0f, start: Boolean = false,
        skip: Boolean = false, finish: Float? = null, spectrum: Spectrum? = null) = synchronized(lock) {
        val json = read()
        val entry = json.optJSONObject(id) ?: JSONObject()
        if (artist.isNotBlank()) entry.put("a", artist.take(180))
        if (genre.isNotBlank()) entry.put("g", genre.take(100))
        entry.put("s", entry.optDouble("s", 0.0) + seconds.coerceAtLeast(0f))
        entry.put("n", entry.optInt("n") + if (start) 1 else 0)
        entry.put("k", entry.optInt("k") + if (skip) 1 else 0)
        if (finish != null) entry.put("c", entry.optDouble("c", 0.0) * .65 + finish.coerceIn(0f, 1f) * .35)
        if (spectrum != null && spectrum.bass + spectrum.mid + spectrum.treble > .015f) {
            val n = entry.optInt("f").coerceAtMost(25)
            for ((key, value) in listOf("b" to spectrum.bass, "m" to spectrum.mid, "h" to spectrum.treble)) {
                entry.put(key, (entry.optDouble(key, 0.0) * n + value) / (n + 1))
            }
            entry.put("f", n + 1)
        }
        entry.put("t", System.currentTimeMillis())
        json.put(id, entry)
        if (json.length() > 900) {
            val oldest = json.keys().asSequence().minByOrNull { json.optJSONObject(it)?.optLong("t") ?: 0L }
            if (oldest != null) json.remove(oldest)
        }
        preferences.edit().putString("profile", json.toString()).apply()
    }

    fun reset() = synchronized(lock) { preferences.edit().remove("profile").apply() }

    private fun read() = runCatching { JSONObject(preferences.getString("profile", "{}").orEmpty()) }
        .getOrElse { JSONObject() }

    companion object { private val lock = Any() }
}

class SavedCatalogue(context: Context) {
    private val prefs = context.getSharedPreferences("catalogue_favorites", Context.MODE_PRIVATE)

    fun save(track: OnlineTrack) {
        val data = JSONObject().put("id", track.id).put("title", track.title).put("artist", track.artist)
            .put("duration", track.duration).put("artwork", track.artwork).put("download", track.downloadable)
            .put("genre", track.genre).put("audio", track.audio).put("credit", track.attribution)
        prefs.edit().putString(track.key, data.toString()).apply()
    }

    fun remove(key: String) { prefs.edit().remove(key).apply() }

    fun list(): List<OnlineTrack> = prefs.all.values.mapNotNull { raw ->
        runCatching {
            val v = JSONObject(raw as String)
            OnlineTrack(v.getString("id"), v.getString("title"), v.getString("artist"),
                v.optLong("duration"), if (v.isNull("artwork")) null else v.getString("artwork"),
                v.optBoolean("download"), v.optString("genre"),
                if (v.isNull("audio")) null else v.getString("audio"), v.optString("credit"))
        }.getOrNull()
    }.sortedBy { it.title }
}
