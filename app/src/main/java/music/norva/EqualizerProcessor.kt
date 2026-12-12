package music.norva

import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

// Keep the first five preference keys and the old preset layout intact.
internal val eqCenters = listOf(60, 230, 910, 3600, 14000, 31, 120, 460, 1800, 7200)
internal fun expandPreset(raw: List<Int>): List<Int>? = when (raw.size) {
    8 -> raw.take(5) + List(5) { 0 } + raw.drop(5) + 10
    14 -> raw
    else -> null
}

@OptIn(UnstableApi::class)
class EqualizerProcessor : BaseAudioProcessor() {
    private val frequencies = eqCenters + listOf(85, 110, 11000)
    @Volatile private var gains = List(13) { 0.0 } + 1.0
    @Volatile private var normalize = false
    private var averagePower = .024
    private var automaticGain = 1.0
    private var applied = emptyList<Double>()
    private var filters = emptyList<Band>()
    private var headroom = 1.0

    fun configure(preferences: SharedPreferences) {
        val enabled = preferences.getBoolean("eqEnabled", false)
        val eq = List(eqCenters.size) { if (enabled) preferences.getInt("eq$it", 0).coerceIn(-10, 10).toDouble() else 0.0 }
        gains = eq + listOf(preferences.getInt("bass", 0).coerceIn(0, 100) * .10,
            preferences.getInt("lowTone", 0).coerceIn(-8, 8).toDouble(),
            preferences.getInt("highTone", 0).coerceIn(-8, 8).toDouble(),
            preferences.getInt("eqQ", 10).coerceIn(5, 35) / 10.0)
        normalize = preferences.getBoolean("normalize", false)
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun onFlush() {
        applied = emptyList()
        filters = emptyList()
        averagePower = .024
        automaticGain = 1.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val requested = gains
        val channels = inputAudioFormat.channelCount
        if (requested != applied) {
            val rate = inputAudioFormat.sampleRate
            filters = frequencies.mapIndexedNotNull { i, frequency ->
                val gain = requested[i]
                if (gain == 0.0 || frequency >= rate * .48) null
                else Band(frequency, gain, rate, channels, when (i) { 10 -> .55; in eqCenters.indices -> requested.last(); else -> 1.0 })
            }
            headroom = 10.0.pow(-requested.dropLast(1).filter { it > 0 }.sum().coerceAtMost(18.0) / 20.0)
            applied = requested
        }
        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.LITTLE_ENDIAN)
        val auto = normalize
        if (filters.isEmpty() && !auto) {
            output.put(inputBuffer)
        } else {
            inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
            var power = 0.0
            var samples = 0
            while (inputBuffer.remaining() >= channels * 2) {
                for (channel in 0 until channels) {
                    val sample = inputBuffer.short.toDouble()
                    if (auto) {
                        val unit = sample / 32768.0
                        power += unit * unit
                        samples++
                    }
                    var value = sample * headroom * if (auto) automaticGain else 1.0
                    for (i in filters.indices) value = filters[i].process(value, channel)
                    output.putShort(value.coerceIn(-32768.0, 32767.0).roundToInt().toShort())
                }
            }
            output.put(inputBuffer)
            if (auto && samples > 0) {
                val measured = power / samples
                averagePower = averagePower * .96 + measured * .04
                val desired = sqrt(.024 / averagePower.coerceAtLeast(.0001)).coerceIn(.50, 1.75)
                automaticGain += (desired - automaticGain) * .06
            }
        }
        output.flip()
    }

    private class Band(frequency: Int, gain: Double, rate: Int, channels: Int, q: Double) {
        private val a = 10.0.pow(gain / 40.0)
        private val omega = 2 * PI * frequency / rate
        private val alpha = sin(omega) / (2 * q)
        private val a0 = 1 + alpha / a
        private val b0 = (1 + alpha * a) / a0
        private val b1 = -2 * cos(omega) / a0
        private val b2 = (1 - alpha * a) / a0
        private val a2 = (1 - alpha / a) / a0
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        fun process(input: Double, channel: Int): Double {
            val output = b0 * input + z1[channel]
            z1[channel] = b1 * (input - output) + z2[channel]
            z2[channel] = b2 * input - a2 * output
            return output
        }
    }
}
