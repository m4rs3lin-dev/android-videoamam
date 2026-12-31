package ru.highlight.studio.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.Aspect
import ru.highlight.studio.core.AudioMath
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.ImportRules
import ru.highlight.studio.core.LayoutMath
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.Subtitles
import ru.highlight.studio.core.TimeMap
import ru.highlight.studio.core.Word
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object ClipPlanner {
    /** Фразы клипа: отредактированные пользователем или собранные из распознавания. Без обработки. */
    fun rawPhrases(settings: ClipSettings, words: List<Word>, clip: Bounds): List<Phrase> =
        settings.phrases?.filter { it.endMs > clip.startMs && it.startMs < clip.endMs }
            ?: Subtitles.group(
                words.filter { it.endMs > clip.startMs && it.startMs < clip.endMs },
                settings.subtitles.maxChars, settings.subtitles.maxLines,
            )

    fun phrases(settings: ClipSettings, words: List<Word>, clip: Bounds): List<Phrase> =
        rawPhrases(settings, words, clip).map { Subtitles.process(it, settings.text) }

    /** Уровни клипа окнами по 100 мс: из результатов анализа или прямым декодированием отрезка. */
    fun levels(c: Context, project: ProjectEntity, clip: Bounds): List<Pair<Float, Float>> {
        if (!project.hasAudio) return emptyList()
        val all = ProjectFiles.readLevels(c, project.id)
        val from = (clip.startMs / 100).toInt()
        val to = (clip.endMs / 100).toInt()
        if (all.size >= to) return all.subList(from, to)
        val out = ArrayList<Pair<Float, Float>>()
        AudioDecoder.decode(c, Uri.parse(project.sourceUri), clip.startMs, clip.endMs) { pcm, n, t ->
            while ((out.size * 100L) + clip.startMs + 100 <= t) out.add(-90f to -90f)
            out.add(AudioDecoder.levels(pcm, n))
            true
        }
        return out
    }

    fun timeMap(settings: ClipSettings, clip: Bounds, levels: List<Pair<Float, Float>>, words: List<Word>): TimeMap =
        if (!settings.audio.removeSilence || levels.isEmpty()) TimeMap(listOf(clip))
        else TimeMap.withoutSilence(clip, levels.map { it.first }, 100, words, settings.audio.minSilenceMs)
}

object Encoders {
    /** Разрешения (меньшая сторона), которые действительно поддерживает H.264-кодер устройства. */
    fun supportedShortSides(aspect: Aspect): List<Int> {
        val all = listOf(1440, 1080, 720, 540)
        val caps = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
                .filter { info -> info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .mapNotNull { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
        }.getOrDefault(emptyList())
        val ok = all.filter { s -> val (w, h) = aspect.size(s); caps.any { it.isSizeSupported(w, h) } }
        return ok.ifEmpty { listOf(720, 540) }
    }

    /** Частоты кадров: «как в исходнике» и понижения (повышать кадры монтаж не умеет). */
    fun fpsOptions(sourceFps: Int): List<Int> = listOf(0) + listOf(30, 24).filter { sourceFps == 0 || it < sourceFps }
}

data class RenderOutput(val video: File, val srt: File?, val cover: File)

@OptIn(UnstableApi::class)
class Renderer(private val context: Context) {

    suspend fun render(
        project: ProjectEntity, clip: Bounds, settings: ClipSettings, baseName: String,
        onStage: suspend (String, Float) -> Unit,
    ): RenderOutput {
        onStage("Подготовка", 0f)
        val uri = Uri.parse(project.sourceUri)
        val export = settings.export
        val shorts = Encoders.supportedShortSides(export.aspectValue)
        val shortSide = shorts.firstOrNull { it <= export.shortSide } ?: shorts.last()
        val (outW, outH) = export.aspectValue.size(shortSide)

        val words = withContext(Dispatchers.IO) { ProjectFiles.readWords(context, project.id) }
        val phrases = ClipPlanner.phrases(settings, words, clip)
        val levels = if (settings.audio.removeSilence || settings.audio.normalize) {
            onStage("Анализ звука клипа", 0.02f)
            withContext(Dispatchers.Default) { ClipPlanner.levels(context, project, clip) }
        } else emptyList()
        val map = ClipPlanner.timeMap(settings, clip, levels, words)

        val cacheDir = File(context.cacheDir, "render").apply { mkdirs() }
        val needed = ImportRules.estimateOutputBytes(map.outputMs, outW, outH) * 2
        if (!ImportRules.hasSpace(MediaTools.freeBytes(context), needed)) {
            throw IOException("Недостаточно места: нужно около ${needed / 1_000_000 + 150} МБ свободной памяти.")
        }
        val out = File(cacheDir, "$baseName.mp4")
        out.delete()

        val audio = settings.audio
        val gain = audio.volume * if (audio.normalize) AudioMath.normalizeGain(levels) else 1f
        val mutes = Subtitles.muteIntervals(ClipPlanner.rawPhrases(settings, words, clip), settings.text)
        val painter = OverlayPainter(context, settings.subtitles, settings.subtitlesEnabled && export.burnSubtitles, settings.brand, phrases)

        val items = map.segments.mapIndexed { index, seg ->
            val offset = map.offsetOf(index)
            val video = ArrayList<Effect>()
            if (export.fps > 0 && project.fps > export.fps) video.add(FrameDropEffect.createDefaultFrameDropEffect(export.fps.toFloat()))
            video.add(LayoutEffect(outW, outH) { settings.layout })
            video.add(OverlayEffect(ImmutableList.of<TextureOverlay>(Overlay(painter, outW, outH, seg.startMs, offset))))
            val localMutes = mutes.mapNotNull { m ->
                val a = maxOf(m.first, seg.startMs)
                val b = minOf(m.last, seg.endMs)
                if (b > a) (a - seg.startMs)..(b - seg.startMs) else null
            }
            val processors = baseProcessors() + GainProcessor(
                gain, offset, map.outputMs, audio.fadeInMs, audio.fadeOutMs, localMutes,
            )
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(seg.startMs).setEndPositionMs(seg.endMs).build()
                ).build()
            ).setEffects(Effects(processors, video)).build()
        }

        val hasMusic = audio.musicUri.isNotBlank()
        val videoSequence = EditedMediaItemSequence.Builder(items).apply {
            if (hasMusic && !project.hasAudio) experimentalSetForceAudioTrack(true)
        }.build()
        val sequences = arrayListOf(videoSequence)
        if (hasMusic) {
            val music = EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(audio.musicUri)))
                .setRemoveVideo(true)
                .setEffects(Effects(baseProcessors() + GainProcessor(audio.musicVolume, 0, map.outputMs, 500, 900, resetOnFlush = false), emptyList()))
                .build()
            sequences.add(EditedMediaItemSequence.Builder(music).setIsLooping(true).build())
        }
        val composition = Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        export(composition, out, ImportRules.bitrate(outW, outH), onStage)

        onStage("Обложка и субтитры", 0.97f)
        return withContext(Dispatchers.IO) {
            val srt = if (export.exportSrt && phrases.any { it.text.isNotBlank() }) {
                File(cacheDir, "$baseName.srt").apply { writeText(Subtitles.toSrt(phrases, map, settings.subtitles.showSpeakers)) }
            } else null
            val cover = File(cacheDir, "$baseName.jpg")
            cover.outputStream().use { cover(project, clip, settings, outW, outH).compress(Bitmap.CompressFormat.JPEG, 92, it) }
            RenderOutput(out, srt, cover)
        }
    }

    private fun baseProcessors(): List<AudioProcessor> {
        val mixer = ChannelMixingAudioProcessor()
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2))
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2))
        for (ch in listOf(6, 8)) {
            // Многоканальный звук сводится в стерео.
            val m = FloatArray(ch * 2)
            for (i in 0 until ch) {
                m[i * 2] = if (i == 0) 0.7f else if (i == 2) 0.5f else if (i > 3 && i % 2 == 0) 0.3f else 0f
                m[i * 2 + 1] = if (i == 1) 0.7f else if (i == 2) 0.5f else if (i > 3 && i % 2 == 1) 0.3f else 0f
            }
            mixer.putChannelMixingMatrix(ChannelMixingMatrix(ch, 2, m))
        }
        val sonic = SonicAudioProcessor()
        sonic.setOutputSampleRateHz(48_000)
        return listOf(mixer, sonic)
    }

    private suspend fun export(composition: Composition, out: File, bitrate: Int, onStage: suspend (String, Float) -> Unit) =
        withContext(Dispatchers.Main) {
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                // На слабых устройствах кадр может кодироваться дольше стандартных 10 секунд.
                .setMaxDelayBetweenMuxerSamplesMs(120_000)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                        .build()
                )
                .build()
            val progress = launch {
                val holder = ProgressHolder()
                while (isActive) {
                    delay(500)
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onStage("Рендеринг видео", 0.05f + holder.progress / 100f * 0.9f)
                    }
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { cont ->
                    transformer.addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = cont.resume(Unit)
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                            cont.resumeWithException(IOException("Ошибка рендера (${exportException.errorCodeName}). Попробуйте меньшее разрешение.", exportException))
                    })
                    cont.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() } }
                    transformer.start(composition, out.absolutePath)
                }
            } catch (e: Throwable) {
                out.delete()
                throw e
            } finally {
                progress.cancel()
            }
        }

    /** Обложка: кадр из клипа (в выбранной компоновке) или своя картинка, плюс текст. */
    fun cover(project: ProjectEntity, clip: Bounds, settings: ClipSettings, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF0B0B12.toInt())
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val custom = settings.cover.imageUri.takeIf { it.isNotBlank() }?.let { s ->
            runCatching {
                context.contentResolver.openInputStream(Uri.parse(s))?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })
                }
            }.getOrNull()
        }
        if (custom != null) {
            val k = maxOf(w.toFloat() / custom.width, h.toFloat() / custom.height)
            val dw = custom.width * k
            val dh = custom.height * k
            canvas.drawBitmap(custom, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
        } else {
            val at = settings.cover.frameMs.takeIf { it in clip.startMs..clip.endMs } ?: (clip.startMs + clip.durationMs / 3)
            val r = android.media.MediaMetadataRetriever()
            val frame = try {
                r.setDataSource(context, Uri.parse(project.sourceUri))
                MediaTools.scaled(r, at, 1920, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
            } finally {
                r.release()
            }
            if (frame != null) drawLayout(canvas, frame, settings, w, h, paint)
        }
        if (settings.cover.text.isNotBlank()) OverlayPainter.drawBanner(context, canvas, w, h, settings.cover.text, 0.5f, 0.085f)
        return bmp
    }

    companion object {
        /** Та же компоновка, что и в GL-эффекте, но на Canvas (для обложек и превью кадров). */
        fun drawLayout(canvas: Canvas, frame: Bitmap, settings: ClipSettings, w: Int, h: Int, paint: Paint) {
            val plan = LayoutMath.plan(settings.layout, frame.width, frame.height, w, h)
            fun src(r: ru.highlight.studio.core.NRect) = Rect(
                (r.x * frame.width).toInt(), (r.y * frame.height).toInt(), ((r.x + r.w) * frame.width).toInt(), ((r.y + r.h) * frame.height).toInt(),
            )
            fun dst(r: ru.highlight.studio.core.NRect) = RectF(r.x * w, r.y * h, (r.x + r.w) * w, (r.y + r.h) * h)
            if (plan.blurBackground) {
                val bg = LayoutMath.cover(ru.highlight.studio.core.NRect(0f, 0f, 1f, 1f), frame.width, frame.height, w.toFloat() / h, 0.5f, 0.5f)
                val s = src(bg)
                val small = Bitmap.createScaledBitmap(Bitmap.createBitmap(frame, s.left, s.top, s.width(), s.height()), maxOf(2, w / 60), maxOf(2, h / 60), true)
                canvas.drawBitmap(small, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
                canvas.drawColor(0x66000000)
            }
            canvas.drawBitmap(frame, src(plan.main.src), dst(plan.main.dst), paint)
            plan.overlay?.let { canvas.drawBitmap(frame, src(it.src), dst(it.dst), paint) }
        }
    }

    /** Покадровый оверлей. Время элемента нормализуется по первому кадру, поэтому не зависит от смещений. */
    private class Overlay(private val painter: OverlayPainter, w: Int, h: Int, private val sourceStartMs: Long, private val outputOffsetMs: Long) : BitmapOverlay() {
        private val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private var firstUs = Long.MIN_VALUE
        private var lastKey: Int? = null

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (firstUs == Long.MIN_VALUE) firstUs = presentationTimeUs
            val local = (presentationTimeUs - firstUs) / 1000
            val src = sourceStartMs + local
            val out = outputOffsetMs + local
            val key = painter.key(src, out)
            if (key != lastKey) {
                lastKey = key
                bitmap.eraseColor(0)
                painter.draw(canvas, bitmap.width, bitmap.height, src, out)
            }
            return bitmap
        }
    }
}
