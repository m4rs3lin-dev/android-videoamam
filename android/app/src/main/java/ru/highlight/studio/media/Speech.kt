package ru.highlight.studio.media

import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import ru.highlight.studio.core.AppJson
import ru.highlight.studio.core.Word
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

data class SpeechModel(val lang: String, val title: String, val folder: String, val sizeMb: Int) {
    val url get() = "https://alphacephei.com/vosk/models/$folder.zip"
}

/** Открытые офлайн-модели Vosk (Apache 2.0). Работают на телефоне, звук никуда не отправляется. */
object SpeechModels {
    val all = listOf(
        SpeechModel("ru", "Русский", "vosk-model-small-ru-0.22", 45),
        SpeechModel("en", "English", "vosk-model-small-en-us-0.15", 41),
        SpeechModel("uk", "Українська", "vosk-model-small-uk-v3-nano", 75),
        SpeechModel("de", "Deutsch", "vosk-model-small-de-0.15", 45),
        SpeechModel("es", "Español", "vosk-model-small-es-0.42", 39),
        SpeechModel("fr", "Français", "vosk-model-small-fr-0.22", 41),
        SpeechModel("kz", "Қазақша", "vosk-model-small-kz-0.15", 42),
    )

    fun byLang(lang: String) = all.firstOrNull { it.lang == lang } ?: all[0]
    fun dir(c: Context, m: SpeechModel) = File(c.filesDir, "models/${m.lang}")
    fun installed(c: Context, lang: String) = File(dir(c, byLang(lang)), ".ready").exists()
    fun delete(c: Context, m: SpeechModel) { dir(c, m).deleteRecursively() }

    /** Распаковка zip с защитой от выхода за пределы папки; верхняя папка архива отбрасывается. */
    fun unzip(input: InputStream, target: File, checkCancelled: () -> Unit = {}) {
        val tmp = File(target.path + ".tmp").apply { deleteRecursively(); mkdirs() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                var total = 0L
                while (true) {
                    val e = zip.nextEntry ?: break
                    checkCancelled()
                    val name = e.name.substringAfter('/', "")
                    if (name.isEmpty()) continue
                    val f = File(tmp, name)
                    if (!f.canonicalPath.startsWith(tmp.canonicalPath + File.separator)) throw IOException("Некорректный архив")
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { out -> total += zip.copyTo(out) }
                        if (total > 600_000_000) throw IOException("Модель слишком большая для телефона")
                    }
                }
            }
            if (!File(tmp, "am").exists() && !File(tmp, "final.mdl").exists()) throw IOException("Это не модель Vosk")
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Не удалось сохранить модель")
            File(target, ".ready").writeText("ok")
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun importZip(c: Context, uri: Uri, m: SpeechModel) {
        c.contentResolver.openInputStream(uri)?.use { unzip(it, dir(c, m)) } ?: throw IOException("Не удалось открыть файл")
    }
}

/** Обёртка над распознавателем Vosk. Время слов переводится в шкалу исходника. */
class VoskSession(context: Context, lang: String) : AutoCloseable {
    private val model: Model
    private var recognizer: Recognizer? = null
    private var offsetMs = 0L

    init {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(SpeechModels.dir(context, SpeechModels.byLang(lang)).absolutePath)
    }

    /** Возвращает слова, когда распознана законченная реплика, иначе null. */
    fun feed(pcm: ShortArray, n: Int, timeMs: Long): List<Word>? {
        val r = recognizer ?: Recognizer(model, AudioDecoder.RATE.toFloat()).also {
            it.setWords(true); recognizer = it; offsetMs = timeMs
        }
        return if (r.acceptWaveForm(pcm, n)) parse(r.result) else null
    }

    /** Принудительно завершает реплику; следующий вызов feed начнёт новую. */
    fun finish(): List<Word> {
        val r = recognizer ?: return emptyList()
        val words = parse(r.finalResult)
        r.close()
        recognizer = null
        return words
    }

    private fun parse(json: String): List<Word> {
        val arr = AppJson.parseToJsonElement(json).jsonObject["result"]?.jsonArray ?: return emptyList()
        return arr.map {
            val o = it.jsonObject
            fun d(k: String) = o[k]!!.jsonPrimitive.content.toDouble()
            Word(o["word"]!!.jsonPrimitive.content, offsetMs + (d("start") * 1000).toLong(), offsetMs + (d("end") * 1000).toLong(), d("conf").toFloat())
        }
    }

    override fun close() {
        recognizer?.close()
        model.close()
    }
}

/** Клиент собственного сервера распознавания (папка server/). Отправляется только звук и только с согласия. */
object RemoteTranscriber {
    fun wav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(AudioDecoder.RATE).putInt(AudioDecoder.RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    fun parse(body: String, offsetMs: Long): List<Word> =
        AppJson.parseToJsonElement(body).jsonObject["words"]?.jsonArray?.map {
            val o = it.jsonObject
            fun s(k: String) = o[k]!!.jsonPrimitive.content
            Word(s("w").trim(), offsetMs + (s("s").toDouble() * 1000).toLong(), offsetMs + (s("e").toDouble() * 1000).toLong(),
                o["p"]?.jsonPrimitive?.content?.toFloatOrNull() ?: 1f)
        }.orEmpty()

    fun transcribe(baseUrl: String, token: String, lang: String, pcm: ByteArray, offsetMs: Long): List<Word> {
        if (!baseUrl.startsWith("https://")) throw IOException("Адрес сервера должен начинаться с https://")
        val c = URL(baseUrl.trimEnd('/') + "/transcribe?language=$lang").openConnection() as HttpURLConnection
        try {
            val data = wav(pcm)
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 20_000
            c.readTimeout = 600_000
            c.setRequestProperty("Content-Type", "audio/wav")
            if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
            c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use { it.write(data) }
            if (c.responseCode != 200) throw IOException("Сервер распознавания ответил ${c.responseCode}")
            return parse(c.inputStream.bufferedReader().readText(), offsetMs)
        } finally {
            c.disconnect()
        }
    }
}
