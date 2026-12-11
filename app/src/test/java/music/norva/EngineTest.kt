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
}
