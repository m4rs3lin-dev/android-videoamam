package ru.highlight.studio.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.media.SpeechModels
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Скачивает модель распознавания по явному запросу пользователя. */
class ModelWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        fun name(lang: String) = "model-$lang"
        fun start(c: Context, lang: String) {
            WorkManager.getInstance(c).enqueueUniqueWork(
                name(lang), ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ModelWorker>().setInputData(workDataOf("lang" to lang))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val m = SpeechModels.byLang(inputData.getString("lang") ?: "ru")
        val zip = File(applicationContext.cacheDir, "${m.folder}.zip")
        try {
            if (!MediaTools.freeBytes(applicationContext).let { it > m.sizeMb * 4L * 1024 * 1024 }) throw IOException("Недостаточно свободного места")
            showProgress(2000, "Модель «${m.title}»", "Загрузка", 0f)
            val c = URL(m.url).openConnection() as HttpURLConnection
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            try {
                if (c.responseCode != 200) throw IOException("Сервер моделей ответил ${c.responseCode}")
                val total = c.contentLengthLong
                var done = 0L
                var last = 0
                c.inputStream.use { input ->
                    zip.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            if (pct != last) {
                                last = pct
                                setProgress(workDataOf("progress" to pct / 100f))
                                if (pct % 5 == 0) showProgress(2000, "Модель «${m.title}»", "Загрузка $pct%", pct / 100f)
                            }
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
            showProgress(2000, "Модель «${m.title}»", "Распаковка", 0f)
            zip.inputStream().use { input -> SpeechModels.unzip(input, SpeechModels.dir(applicationContext, m)) { ensureActive() } }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("error" to (e.message ?: "Ошибка загрузки")))
        } finally {
            zip.delete()
        }
    }
}
