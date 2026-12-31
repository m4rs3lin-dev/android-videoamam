package ru.highlight.studio.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.JobStatus
import ru.highlight.studio.core.QueueItem
import ru.highlight.studio.core.QueueLogic
import ru.highlight.studio.data.AppDao
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.RenderJobEntity
import ru.highlight.studio.data.dao
import ru.highlight.studio.media.Renderer

object RenderQueue {
    const val WORK = "render-queue"

    private fun RenderJobEntity.item() = QueueItem(id, runCatching { JobStatus.valueOf(status) }.getOrDefault(JobStatus.ERROR), createdAt)

    suspend fun nextJob(dao: AppDao): RenderJobEntity? {
        val jobs = dao.jobList()
        val next = QueueLogic.next(jobs.map { it.item() }) ?: return null
        return jobs.first { it.id == next.id }
    }

    /** Возвращает в очередь задачи, прерванные закрытием приложения. */
    suspend fun recover(dao: AppDao, workerAlive: Boolean): Int {
        val jobs = dao.jobList()
        val fixed = QueueLogic.recover(jobs.map { it.item() }, workerAlive)
        var pending = 0
        for ((job, item) in jobs.zip(fixed)) {
            if (job.status != item.status.name) dao.setJob(job.id, item.status.name, "Восстановлено после перезапуска", 0f)
            if (item.status == JobStatus.QUEUED) pending++
        }
        return pending
    }

    suspend fun add(context: Context, project: ProjectEntity, clip: ClipEntity) {
        context.dao.insertJob(
            RenderJobEntity(projectId = project.id, clipId = clip.id, title = clip.title, startMs = clip.startMs, endMs = clip.endMs,
                settingsJson = clip.settingsJson, stage = "Ожидает")
        )
        kick(context)
    }

    fun kick(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<RenderWorker>().build())
    }

    suspend fun retry(context: Context, id: Long) {
        context.dao.setJob(id, JobStatus.QUEUED.name, "Повтор", 0f)
        kick(context)
    }

    suspend fun cancel(context: Context, id: Long) {
        context.dao.setJob(id, JobStatus.CANCELLED.name, "Отменено", 0f)
    }

    suspend fun onAppStart(context: Context) = withContext(Dispatchers.IO) {
        val alive = runCatching {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(WORK).get().any { it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(false)
        if (recover(context.dao, alive) > 0) kick(context)
    }
}

class RenderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val dao = applicationContext.dao
        // Одновременно работает только один обработчик, поэтому RUNNING здесь — прерванные задачи.
        RenderQueue.recover(dao, false)
        while (true) {
            val job = RenderQueue.nextJob(dao) ?: break
            process(job)
        }
        return Result.success()
    }

    private suspend fun process(job: RenderJobEntity) {
        val c = applicationContext
        val dao = c.dao
        dao.setJob(job.id, JobStatus.RUNNING.name, "Подготовка", 0f)
        try {
            coroutineScope {
                val work = async {
                    val project = dao.project(job.projectId) ?: throw java.io.IOException("Проект удалён")
                    var last = 0L
                    val out = Renderer(c).render(
                        project, Bounds(job.startMs, job.endMs), ClipSettings.parse(job.settingsJson),
                        "${MediaTools.safeName(job.title)}_${job.id}_${System.currentTimeMillis() % 100000}",
                    ) { stage, p ->
                        val now = System.currentTimeMillis()
                        if (now - last > 600 || p == 0f) {
                            last = now
                            if (dao.job(job.id)?.status == JobStatus.RUNNING.name) dao.setJob(job.id, JobStatus.RUNNING.name, stage, p)
                            showProgress(3000, "Рендеринг: ${job.title}", stage, p)
                        }
                    }
                    withContext(Dispatchers.IO + NonCancellable) {
                        dao.setJob(job.id, JobStatus.RUNNING.name, "Сохранение в галерею", 0.99f)
                        val video = MediaTools.publish(c, out.video, out.video.name, "video/mp4").toString()
                        val srt = out.srt?.let { runCatching { MediaTools.publish(c, it, it.name, "application/x-subrip").toString() }.getOrDefault("") }.orEmpty()
                        val cover = runCatching { MediaTools.publish(c, out.cover, out.cover.name, "image/jpeg").toString() }.getOrDefault("")
                        listOfNotNull(out.video, out.srt, out.cover).forEach { it.delete() }
                        dao.job(job.id)?.let {
                            dao.updateJob(it.copy(status = JobStatus.DONE.name, stage = "Сохранено в галерею (Movies/Highlight)", progress = 1f,
                                error = "", outputUri = video, srtUri = srt, coverUri = cover))
                        }
                    }
                }
                val watcher = launch {
                    while (isActive) {
                        delay(500)
                        val s = dao.job(job.id)?.status
                        if (s == null || s == JobStatus.CANCELLED.name) work.cancel()
                    }
                }
                try {
                    work.await()
                } finally {
                    watcher.cancel()
                }
            }
        } catch (e: CancellationException) {
            // Отмена пользователем — идём к следующей задаче; остановка системой — выходим, задача восстановится.
            if (isStopped) throw e
        } catch (e: Throwable) {
            val msg = if (e is OutOfMemoryError) "Не хватило памяти. Выберите меньшее разрешение." else e.message ?: e.javaClass.simpleName
            dao.setJob(job.id, JobStatus.ERROR.name, "Ошибка", 0f, msg)
        }
    }
}
