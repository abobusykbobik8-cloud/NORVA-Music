package music.norva

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class EngineTest {
    private fun tone(hertz: Int, frames: Int, channels: Int = 1): ByteBuffer =
        ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (i in 0 until frames) {
                val value = (8000 * sin(2 * PI * hertz * i / 48000)).toInt().toShort()
                repeat(channels) { putShort(value) }
            }
            flip()
        }

    @Test fun fftSeparatesBassMidAndTreble() {
        Waveform.visible = true
        try {
            for ((frequency, expected) in listOf(94 to 0, 1000 to 1, 6000 to 2)) {
                Waveform.flush(48000, 1, C.ENCODING_PCM_16BIT)
                Waveform.handleBuffer(tone(frequency, 2048))
                val spectrum = Waveform.spectrum
                val bands = listOf(spectrum.bass, spectrum.mid, spectrum.treble)
                assertEquals(expected, bands.indices.maxBy { bands[it] })
                assertTrue(bands[expected] > .15f)
            }
        } finally {
            Waveform.visible = false
        }
    }

    @Test fun tasteRanksAffinityAndPenalizesSkips() {
        val known = OnlineTrack("a", "One", "Pulse", 120_000L, null, genre = "Electronic")
        val related = OnlineTrack("b", "Two", "New artist", 120_000L, null, genre = "Electronic")
        val unrelated = OnlineTrack("c", "Three", "Folk artist", 120_000L, null, genre = "Folk")
        val profile = mapOf(known.key to Taste("Pulse", "Electronic", 250f, 3),
            unrelated.key to Taste("Folk artist", "Folk", skips = 4))
        val ranked = TasteRanker.rank(listOf(unrelated, related, known), profile, setOf(known.key))
        assertEquals(unrelated, ranked.last())
        assertTrue(TasteRanker.seeds(profile, setOf(known.key)).contains("Electronic"))
        assertEquals(ranked, TasteRanker.rank(listOf(unrelated, related, known), profile, setOf(known.key)))
    }

    @Test fun pcmIgnoresEmptyInputAndBoostsBass() {
        fun amplitude(hz: Int, bass: Int): Double {
            val preferences = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "getBoolean" -> false
                    "getInt" -> if (args[0] == "bass") bass else 0
                    else -> throw UnsupportedOperationException()
                }
            } as SharedPreferences
            val dsp = EqualizerProcessor()
            dsp.configure(preferences)
            dsp.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
            dsp.flush()
            dsp.queueInput(AudioProcessor.EMPTY_BUFFER)
            assertFalse(dsp.output.hasRemaining())
            dsp.queueInput(tone(hz, 8192, 2))
            val output = dsp.output.order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(8192 * 4, output.remaining())
            var sum = 0.0
            repeat(8192) { index ->
                val left = output.short
                assertEquals(left, output.short)
                if (index >= 4096) sum += left.toDouble() * left
            }
            return sqrt(sum / 4096)
        }
        assertTrue(amplitude(85, 65) / amplitude(4000, 65) > 1.8)
        assertEquals(amplitude(85, 0), amplitude(4000, 0), 55.0)
    }

    @Test fun oldPresetsKeepToneControlsAndOriginalBands() {
        val old = listOf(1,2,3,4,5,60,7,-2)
        val current = expandPreset(old)!!
        assertEquals(listOf(1,2,3,4,5,0,0,0,0,0,60,7,-2,10), current)
        assertEquals(current, expandPreset(current))
        assertNull(expandPreset(emptyList()))
    }

    @Test fun heatNeverRaisesRequestedQuality() {
        for (mode in GraphicsMode.entries) {
            assertEquals(mode, thermalMode(mode, 0))
            assertEquals(minOf(mode, GraphicsMode.Balanced), thermalMode(mode, 2))
            for (status in 3..6) assertEquals(GraphicsMode.Eco, thermalMode(mode, status))
        }
    }

    @Test fun recentInterestOutranksOldGenre() {
        val now = System.currentTimeMillis()
        val a = OnlineTrack("1","One","a",5000,null,genre="Folk")
        val b = OnlineTrack("2","Two","b",5000,null,genre="Jazz")
        val profile = mapOf("old" to Taste("x","Folk",400f,last=now-180L*86400000),
            "new" to Taste("y","Jazz",120f,last=now))
        assertEquals(b, TasteRanker.rank(listOf(a,b),profile,emptySet()).first())
        assertEquals(a, TasteRanker.rank(listOf(a,b),profile,setOf("old")).first())
    }

    @Test fun measureStereoDspAndSpectrum() {
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> true
                "getInt" -> when(args[0]) { "eqQ" -> 14; "bass" -> 40; else -> 2 }
                else -> error(method.name)
            }
        } as SharedPreferences
        val dsp = EqualizerProcessor()
        dsp.configure(prefs)
        dsp.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        dsp.flush()
        val input = tone(120, 2048, 2)
        Waveform.visible = true
        Waveform.flush(48000, 2, C.ENCODING_PCM_16BIT)
        try {
            fun process() {
                input.rewind()
                dsp.queueInput(input)
                val result = dsp.output
                assertEquals(8192, result.remaining())
                Waveform.handleBuffer(result)
            }
            repeat(50) { process() }
            val start = System.nanoTime()
            repeat(750) { process() }
            println("32 seconds stereo DSP + FFT in ${(System.nanoTime()-start)/1000000} ms")
            assertTrue(Waveform.spectrum.bass > Waveform.spectrum.treble)
        } finally { Waveform.visible = false }
    }
    @Test fun streamHeadersRejectMetadataAndHtml() {
        assertFalse(audioHeader("<html>error</html>".toByteArray()))
        assertFalse(audioHeader("""{"title":"not audio"}""".toByteArray()))
        assertTrue(audioHeader("fLaC12345678".toByteArray()))
        assertTrue(audioHeader("OggS12345678".toByteArray()))
        assertTrue(audioHeader("ID3\u000412345678".toByteArray()))
    }

    @Test fun refuseShortenedAudioButAllowShortOriginals() {
        assertTrue(truncated(184000, 30000))
        assertTrue(truncated(42000, 30000))
        assertFalse(truncated(15000, 14580))
        assertFalse(truncated(220000, 219640))
        assertFalse(truncated(0, 90000))
    }
    @Test fun russianAndLatinSearch() {
        assertTrue("ne mogla ya" in SearchTerms.queries("Не могла я"))
        assertTrue(SearchTerms.score("Не могла я", "Ne Mogla Ya", "Artist") > 0)
        assertEquals(0, SearchTerms.score("Не могла я", "Здесь могла быть", "Artist"))
        assertTrue(SearchTerms.score("Земфира", "Земфира - Жить в твоей голове cover", "Дарья") > 0)
        assertTrue(SearchTerms.score("кино", "Группа крови", "КИНО") > 0)
    }

    @Test fun rankExactSongsAboveRemixes() {
        val q = "The Weeknd – Blinding Lights"
        assertTrue("Blinding Lights" in SearchTerms.queries(q))
        assertTrue(SearchTerms.score(q,"Blinding Lights","The Weeknd") >
            SearchTerms.score(q,"The Weeknd Blinding Lights Remix","DJ"))
        assertEquals("cover", SearchTerms.variant("Last Christmas (Cover)"))
    }
}
