package ru.highlight.studio.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.JobStatus
import ru.highlight.studio.core.QueueLogic
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.RenderJobEntity
import ru.highlight.studio.data.dao
import ru.highlight.studio.work.RenderQueue

@Composable
fun QueueScreen(nav: Nav) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by remember { context.dao.jobs() }.collectAsStateWithLifecycle(emptyList())
    var playing by remember { mutableStateOf<RenderJobEntity?>(null) }
    var deleting by remember { mutableStateOf<RenderJobEntity?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Очередь и готовые ролики", style = MaterialTheme.typography.headlineMedium) }
        if (jobs.isEmpty()) item { Panel { Text("Пока пусто"); Hint("Откройте клип и нажмите «Создать ролик».") } }
        items(jobs, key = { it.id }) { j ->
            val status = runCatching { JobStatus.valueOf(j.status) }.getOrDefault(JobStatus.ERROR)
            val s = remember(j.settingsJson) { ClipSettings.parse(j.settingsJson) }
            val text = listOf(s.description, s.hashtags).filter { it.isNotBlank() }.joinToString("\n")
            Panel {
                if (j.coverUri.isNotBlank()) RemoteCover(j.coverUri, "Обложка: ${j.title}",
                    Modifier.fillMaxWidth().aspectRatio(1.2f).clip(RoundedCornerShape(14.dp)))
                Text(j.title, style = MaterialTheme.typography.titleMedium)
                Text("${status.title} · ${j.stage}", color = if (status == JobStatus.DONE) Accent else Muted)
                if (status == JobStatus.RUNNING) LinearProgressIndicator({ j.progress }, Modifier.fillMaxWidth())
                if (status == JobStatus.QUEUED) LinearProgressIndicator(Modifier.fillMaxWidth())
                ErrorText(j.error)
                if (status == JobStatus.DONE) {
                    Button({ runCatching { MediaTools.share(context, j.outputUri, text) }.onFailure { nav.message("Не удалось открыть меню") } },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(Icons.Default.Share, null); Text("  Поделиться") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ playing = j }) { Icon(Icons.Default.PlayArrow, null); Text("Смотреть") }
                        OutlinedButton({
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Описание", text))
                            nav.message("Описание и хештеги скопированы")
                        }) { Text("Копировать описание") }
                    }
                    if (j.srtUri.isNotBlank()) Hint("SRT сохранён в «Загрузки/Highlight».")
                }
                Row {
                    if (QueueLogic.canCancel(status)) TextButton({ scope.launch { RenderQueue.cancel(context, j.id) } }) { Text("Отменить") }
                    if (QueueLogic.canRetry(status)) TextButton({ scope.launch { RenderQueue.retry(context.applicationContext, j.id) } }) { Text("Повторить") }
                    if (status != JobStatus.RUNNING) TextButton({ deleting = j }) { Text("Удалить") }
                }
            }
        }
    }
    playing?.let { VideoDialog(it.outputUri, 0, 0, it.title) { playing = null } }
    deleting?.let { j ->
        ConfirmDialog("Удалить ролик?", "Видео, обложка и SRT этого задания будут удалены из памяти телефона.", "Удалить", { deleting = null }) {
            scope.launch {
                MediaTools.delete(context, j.outputUri); MediaTools.delete(context, j.srtUri); MediaTools.delete(context, j.coverUri)
                context.dao.deleteJob(j.id)
            }
        }
    }
}

@Composable
private fun RemoteCover(uri: String, description: String, modifier: Modifier) {
    val context = LocalContext.current
    val bitmap by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, uri) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use {
                    android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })
                }
            }.getOrNull()
        }
    }
    bitmap?.let {
        androidx.compose.foundation.Image(it.asImageBitmap(), description, modifier,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}
