package music.norva

import java.util.Locale

internal object SearchTerms {
    private val letters = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя".toList().zip(
        listOf("a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","kh","ts","ch","sh","shch","","y","","e","yu","ya")
    ).toMap()
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val version = Regex("""\b(remix|bootleg|cover|кавер|ремикс|mashup|tribute|karaoke|караоке|sped up|slowed|nightcore)\b""")
    fun clean(value: String) = value.lowercase(Locale.ROOT).replace('ё','е').replace(separators," ").trim()
    fun latin(value: String) = buildString {
        for (c in clean(value)) append(letters[c] ?: c.toString())
    }
    fun variant(value: String) = version.find(clean(value))?.value
    fun queries(input: String): List<String> {
        val q = clean(input)
        val options = linkedSetOf(input.trim())
        if (latin(q) != q) options += latin(q)
        val halves = input.split(Regex("""\s+[-–—]\s+"""))
        if (halves.size == 2) options.addAll(halves)
        else if (q.count { it == ' ' } >= 3) options += q.substringAfter(' ').substringAfter(' ')
        return options.filter { it.length >= 2 }.take(4).ifEmpty { listOf(input) }
    }
    fun score(input: String, title: String, artist: String): Int {
        val q = latin(input)
        if (q.isEmpty()) return 0
        val t = latin(title)
        val a = latin(artist)
        val tokens = "$t $a".split(' ').toSet()
        val words = q.split(' ')
        val score = when {
            q == t || q == "$t $a" || q == "$a $t" -> 150
            q == a -> 135
            words.all { it in tokens } -> 115
            q.length >= 4 && (t.contains(q) || a.contains(q)) -> 95
            words.size >= 4 && words.count { it in tokens } * 5 >= words.size * 4 -> 85
            else -> return 0
        }
        val penalty = if (variant(title) != null && variant(input) == null) 24 else 0
        return score - penalty
    }
}
