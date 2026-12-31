package ru.highlight.studio.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** Громкость, плавное появление/затухание и заглушение по времени (для цензуры). */
@OptIn(UnstableApi::class)
class GainProcessor(
    private val gain: Float,
    private val offsetMs: Long,
    private val totalMs: Long,
    private val fadeInMs: Long,
    private val fadeOutMs: Long,
    /** Интервалы в шкале этого элемента (мс от его начала). */
    private val mutes: List<LongRange> = emptyList(),
    private val resetOnFlush: Boolean = true,
) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(format: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (format.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(format)
        return format
    }

    fun factor(localMs: Long): Float {
        if (mutes.any { localMs in it }) return 0f
        val t = offsetMs + localMs
        var k = gain
        if (fadeInMs > 0 && t < fadeInMs) k *= t.toFloat() / fadeInMs
        if (fadeOutMs > 0 && t > totalMs - fadeOutMs) k *= ((totalMs - t).toFloat() / fadeOutMs).coerceIn(0f, 1f)
        return k
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val channels = inputAudioFormat.channelCount
        val count = inputBuffer.remaining() / (2 * channels)
        val out = replaceOutputBuffer(count * 2 * channels)
        var k = 1f
        for (i in 0 until count) {
            if (i % 128 == 0) k = factor(frames * 1000 / inputAudioFormat.sampleRate)
            for (ch in 0 until channels) out.putShort(limit(inputBuffer.short * k))
            frames++
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onFlush() { if (resetOnFlush) frames = 0 }
    override fun onReset() { frames = 0 }

    companion object {
        /** Мягкое ограничение пиков, чтобы усиление не давало треска. */
        fun limit(v: Float): Short {
            val knee = 29000f
            val a = kotlin.math.abs(v)
            val r = if (a <= knee) v else kotlin.math.sign(v) * (knee + (32767f - knee) * kotlin.math.tanh((a - knee) / (32767f - knee)))
            return r.toInt().coerceIn(-32768, 32767).toShort()
        }
    }
}
