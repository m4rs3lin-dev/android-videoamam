package ru.highlight.studio.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import ru.highlight.studio.core.AppJson
import ru.highlight.studio.core.ImportRules
import ru.highlight.studio.core.ProbeResult
import ru.highlight.studio.core.SignalSecond
import ru.highlight.studio.core.Word
import java.io.File
import java.io.IOException

class ImportException(message: String) : IOException(message)

object ProjectFiles {
    fun dir(c: Context, id: Long) = File(c.filesDir, "projects/$id").apply { mkdirs() }
    fun words(c: Context, id: Long) = File(dir(c, id), "words.jsonl")
    fun audio(c: Context, id: Long) = File(dir(c, id), "audio.csv")
    fun video(c: Context, id: Long) = File(dir(c, id), "video.csv")
    fun chat(c: Context, id: Long) = File(dir(c, id), "chat.txt")
    fun checkpoint(c: Context, id: Long) = File(dir(c, id), "checkpoint.txt")

    fun readWords(c: Context, id: Long): List<Word> {
        val f = words(c, id)
        if (!f.exists()) return emptyList()
        return f.readLines().flatMap { line ->
            runCatching { AppJson.decodeFromString(ListSerializer(Word.serializer()), line) }.getOrDefault(emptyList())
        }.sortedBy { it.startMs }
    }

    fun appendWords(c: Context, id: Long, words: List<Word>) {
        if (words.isNotEmpty()) words(c, id).appendText(AppJson.encodeToString(ListSerializer(Word.serializer()), words) + "\n")
    }

    /** audio.csv: по строке на 100 мс «rmsDb;peakDb». */
    fun readLevels(c: Context, id: Long): List<Pair<Float, Float>> {
        val f = audio(c, id)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { l ->
            val p = l.split(';')
            if (p.size < 2) null else (p[0].toFloatOrNull() ?: return@mapNotNull null) to (p[1].toFloatOrNull() ?: -90f)
        }
    }

    /** Склеивает аудио-уровни, визуальную активность и чат в посекундные признаки. */
    fun signals(c: Context, id: Long, durationMs: Long): List<SignalSecond> {
        val n = ((durationMs + 999) / 1000).toInt()
        val rms = FloatArray(n) { -90f }
        val peak = FloatArray(n) { -90f }
        val power = DoubleArray(n)
        val count = IntArray(n)
        readLevels(c, id).forEachIndexed { i, (r, p) ->
            val s = i / 10
            if (s < n) { power[s] += Math.pow(10.0, r / 10.0); count[s]++; peak[s] = maxOf(peak[s], p) }
        }
        for (i in 0 until n) if (count[i] > 0) rms[i] = (10 * Math.log10(power[i] / count[i])).toFloat()
        val visual = FloatArray(n)
        val cuts = IntArray(n)
        val vf = video(c, id)
        if (vf.exists()) {
            val rows = vf.readLines().mapNotNull { l ->
                val p = l.split(';')
                val t = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                t to (p.getOrNull(1)?.toFloatOrNull() ?: 0f)
            }
            rows.forEachIndexed { i, (t, diff) ->
                val from = (t / 1000).toInt()
                val to = ((rows.getOrNull(i + 1)?.first ?: (t + 2000)) / 1000).toInt()
                for (s in from until maxOf(to, from + 1)) if (s in 0 until n) visual[s] = diff
                if (diff > 0.18f && from in 0 until n) cuts[from]++
            }
        }
        val chat = IntArray(n)
        val cf = chat(c, id)
        if (cf.exists()) ru.highlight.studio.core.ChatParser.parse(cf.readText()).forEach { if (it in 0 until n) chat[it]++ }
        return List(n) { SignalSecond(rms[it], peak[it], visual[it], cuts[it], chat[it]) }
    }

    fun clearAnalysis(c: Context, id: Long) {
        listOf(words(c, id), audio(c, id), video(c, id), checkpoint(c, id)).forEach { it.delete() }
    }
}

object MediaTools {
    fun displayName(c: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: "video"
        return runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: "Видео"
    }

    fun size(c: Context, uri: Uri): Long = runCatching {
        c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    }.getOrDefault(-1L)

    fun freeBytes(c: Context): Long = StatFs(c.filesDir.absolutePath).availableBytes

    fun probe(c: Context, uri: Uri): ProbeResult {
        val r = MediaMetadataRetriever()
        val ex = MediaExtractor()
        return try {
            r.setDataSource(c, uri)
            fun meta(k: Int) = r.extractMetadata(k)
            var w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) w = h.also { h = w }
            var fps = 0
            var audio = false
            var video = false
            ex.setDataSource(c, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) audio = true
                if (mime.startsWith("video/")) {
                    video = true
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) fps = runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE) }
                        .getOrElse { runCatching { f.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }.getOrDefault(0) }
                }
            }
            ProbeResult(video, meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0, w, h, audio, fps)
        } catch (e: Exception) {
            ProbeResult(false, 0, 0, 0, false, error = e.javaClass.simpleName)
        } finally {
            runCatching { r.release() }
            ex.release()
        }
    }

    /** Создаёт проект из выбранного файла. Файл не копируется: сохраняется постоянное разрешение на чтение. */
    suspend fun importVideo(c: Context, uri: Uri, owns: Boolean, template: ProjectEntity? = null): Long = withContext(Dispatchers.IO) {
        if (!owns) runCatching { c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val probe = probe(c, uri)
        val size = size(c, uri)
        ImportRules.validate(probe, size)?.let { throw ImportException(it) }
        val base = template ?: ProjectEntity(title = "", sourceUri = "", ownsSource = false, durationMs = 0, width = 0, height = 0, hasAudio = false)
        c.dao.insertProject(
            base.copy(
                title = base.title.ifBlank { displayName(c, uri).substringBeforeLast('.') },
                sourceUri = uri.toString(), ownsSource = owns, durationMs = probe.durationMs, width = probe.width,
                height = probe.height, fps = probe.fps, hasAudio = probe.hasAudio, sizeBytes = size,
            )
        )
    }

    fun frame(c: Context, uri: Uri, ms: Long, maxSide: Int = 480): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(c, uri)
            scaled(r, ms, maxSide, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    fun scaled(r: MediaMetadataRetriever, ms: Long, maxSide: Int, option: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 27) return r.getScaledFrameAtTime(ms * 1000, option, maxSide, maxSide)
        val b = r.getFrameAtTime(ms * 1000, option) ?: return null
        val k = maxSide.toFloat() / maxOf(b.width, b.height)
        return if (k >= 1) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true)
    }

    /** Сохраняет файл в общую галерею/загрузки и возвращает content URI. */
    fun publish(c: Context, file: File, name: String, mime: String): Uri {
        val (collection, folder) = when {
            mime.startsWith("video") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            mime.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            else -> (if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Files.getContentUri("external")) to Environment.DIRECTORY_DOWNLOADS
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Highlight")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(folder), "Highlight").apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, File(dir, name).absolutePath)
            }
        }
        val uri = c.contentResolver.insert(collection, values) ?: throw IOException("Не удалось создать файл в хранилище")
        try {
            c.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("Нет доступа к хранилищу")
        } catch (e: Exception) {
            c.contentResolver.delete(uri, null, null)
            throw e
        }
        if (Build.VERSION.SDK_INT >= 29) c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    fun safeName(s: String) = s.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "clip" }

    fun delete(c: Context, uri: String) {
        if (uri.isNotBlank()) runCatching {
            val u = Uri.parse(uri)
            if (u.scheme == "file") File(u.path!!).delete() else c.contentResolver.delete(u, null, null)
        }
    }

    fun share(c: Context, uri: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri("video", Uri.parse(uri))
        }
        c.startActivity(Intent.createChooser(intent, "Поделиться роликом").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Удаляет проект, его служебные файлы и, если файл принадлежит приложению, исходник. */
    suspend fun deleteProject(c: Context, p: ProjectEntity, deleteResults: Boolean) = withContext(Dispatchers.IO) {
        val jobs = c.dao.jobList().filter { it.projectId == p.id }
        for (j in jobs) {
            if (deleteResults) { delete(c, j.outputUri); delete(c, j.srtUri); delete(c, j.coverUri) }
            if (deleteResults || j.status != "DONE") c.dao.deleteJob(j.id)
        }
        if (p.ownsSource) delete(c, p.sourceUri)
        else runCatching { c.contentResolver.releasePersistableUriPermission(Uri.parse(p.sourceUri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        ProjectFiles.dir(c, p.id).deleteRecursively()
        c.dao.deleteProject(p.id)
    }
}
