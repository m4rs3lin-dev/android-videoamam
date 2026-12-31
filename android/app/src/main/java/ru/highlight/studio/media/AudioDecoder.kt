package ru.highlight.studio.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.nio.ByteOrder

object AudioDecoder {
    const val RATE = 16_000

    /**
     * Потоково декодирует звук в 16 кГц моно и отдаёт блоками — весь файл в памяти не держится.
     * onPcm возвращает false, чтобы остановить. timeMs — позиция начала блока в исходнике.
     */
    fun decode(context: Context, uri: Uri, startMs: Long, endMs: Long, onPcm: (ShortArray, Int, Long) -> Boolean): Boolean {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            val format = ex.getTrackFormat(track)
            ex.selectTrack(track)
            ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var out = ShortArray(RATE / 10)
            var outN = 0
            var blockStart = -1L
            var emitted = 0L
            var baseMs = -1L
            var phase = 0.0
            var acc = 0f
            var accN = 0
            var idle = 0

            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > endMs * 1000 + 500_000) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    continue
                }
                if (o < 0) {
                    if (inputDone && ++idle > 200) break
                    continue
                }
                idle = 0
                if (info.size > 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val data = buf.slice().order(ByteOrder.nativeOrder())
                    val bytes = if (floatPcm) 4 else 2
                    val frames = info.size / bytes / channels
                    val ptsMs = info.presentationTimeUs / 1000.0
                    val step = rate.toDouble() / RATE
                    for (fr in 0 until frames) {
                        var v = 0f
                        for (ch in 0 until channels) {
                            val idx = (fr * channels + ch) * bytes
                            v += if (floatPcm) data.getFloat(idx) * 32767f else data.getShort(idx).toFloat()
                        }
                        v /= channels
                        val t = ptsMs + fr * 1000.0 / rate
                        if (t < startMs || t >= endMs) continue
                        if (baseMs < 0) baseMs = t.toLong()
                        // Усредняющий ресэмплинг до 16 кГц (работает и для частот ниже 16 кГц).
                        acc += v
                        accN++
                        phase += 1.0
                        while (phase >= step) {
                            phase -= step
                            val s = if (accN > 0) acc / accN else v
                            if (step >= 1.0) { acc = 0f; accN = 0 }
                            if (outN == 0) blockStart = baseMs + emitted * 1000 / RATE
                            out[outN++] = s.coerceIn(-32768f, 32767f).toInt().toShort()
                            emitted++
                            if (outN == out.size) {
                                if (!onPcm(out, outN, blockStart)) return true
                                out = ShortArray(RATE / 10)
                                outN = 0
                            }
                        }
                        if (step < 1.0) { acc = 0f; accN = 0 }
                    }
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (outN > 0) onPcm(out, outN, blockStart)
            return true
        } catch (e: MediaCodec.CodecException) {
            throw IOException("Не удалось декодировать звук: ${e.diagnosticInfo}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** RMS и пик блока в дБ относительно полной шкалы. */
    fun levels(pcm: ShortArray, n: Int): Pair<Float, Float> {
        var sum = 0.0
        var peak = 0
        for (i in 0 until n) {
            val v = pcm[i].toInt()
            sum += v.toDouble() * v
            peak = maxOf(peak, kotlin.math.abs(v))
        }
        fun db(x: Double) = (20 * kotlin.math.log10(maxOf(x / 32768.0, 0.00003))).toFloat()
        return db(kotlin.math.sqrt(sum / maxOf(1, n))) to db(peak.toDouble())
    }
}
