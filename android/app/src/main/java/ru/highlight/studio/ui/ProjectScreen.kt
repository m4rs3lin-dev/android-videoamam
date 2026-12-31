package ru.highlight.studio.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.ChatParser
import ru.highlight.studio.core.ClipBounds
import ru.highlight.studio.core.SearchStyle
import ru.highlight.studio.core.formatTime
import ru.highlight.studio.data.AnalysisStatus
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import ru.highlight.studio.data.dao
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.work.AnalyzeWorker
import ru.highlight.studio.work.ModelWorker
import ru.highlight.studio.work.RenderQueue

/** Простой плеер отрезка: используется для просмотра момента до монтажа и готовых роликов. */
@Composable
fun VideoDialog(uri: String, startMs: Long, endMs: Long, title: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val player = remember(uri, startMs, endMs) {
        ExoPlayer.Builder(context).build().apply {
            val item = MediaItem.Builder().setUri(Uri.parse(uri))
            if (endMs > 0) item.setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build())
            setMediaItem(item.build())
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2) },
        text = { AndroidView({ PlayerView(it).apply { this.player = player } }, Modifier.fillMaxWidth().aspectRatio(3f / 4f)) },
        confirmButton = { TextButton(onDismiss) { Text("Закрыть") } },
    )
}

@Composable
fun ProjectScreen(nav: Nav, id: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = context.dao
    val project by remember(id) { dao.projectFlow(id) }.collectAsStateWithLifecycle(null)
    val clips by remember(id) { dao.clips(id) }.collectAsStateWithLifecycle(emptyList())
    val prefs = remember { Prefs(context) }
    val settings by prefs.settings.collectAsStateWithLifecycle(null)
    var preview by remember { mutableStateOf<ClipEntity?>(null) }
    var rightsFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmServer by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    val p = project ?: return
    fun update(change: (ProjectEntity) -> ProjectEntity) = scope.launch { dao.project(id)?.let { dao.updateProject(change(it)) } }
    fun withRights(action: () -> Unit) {
        if (p.rightsConfirmed) action() else rightsFor = { update { it.copy(rightsConfirmed = true) }; action() }
    }

    val model = SpeechModels.byLang(p.language)
    val modelWork by remember(p.language) { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ModelWorker.name(p.language)) }
        .collectAsStateWithLifecycle(emptyList())
    val downloading = modelWork.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    val installed = remember(p.language, modelWork) { SpeechModels.installed(context, p.language) }
    val running = p.analysisStatus == AnalysisStatus.RUNNING.name || p.analysisStatus == AnalysisStatus.QUEUED.name

    val chatPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching {
                    val size = ru.highlight.studio.data.MediaTools.size(context, uri)
                    require(size < 30_000_000) { "Файл чата больше 30 МБ" }
                    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                    val count = ChatParser.parse(text).size
                    require(count > 0) { "В файле не найдены сообщения с временем" }
                    ProjectFiles.chat(context, id).writeText(text)
                    dao.project(id)?.let { dao.updateProject(it.copy(chatImported = true)) }
                    "Импортировано сообщений: $count"
                }.getOrElse { it.message ?: "Не удалось прочитать чат" }
            }
            nav.message(message)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Text(p.title, style = MaterialTheme.typography.titleLarge, maxLines = 2)
            }
        }
        item {
            Panel {
                FrameImage(p.sourceUri, p.durationMs / 3, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)))
                Hint("${formatTime(p.durationMs)} · ${p.width}×${p.height}" + (if (p.fps > 0) " · ${p.fps} к/с" else "") + if (!p.hasAudio) " · без звука" else "")
                if (p.channelName.isNotBlank()) Hint("Twitch: ${p.channelName} — ${p.vodTitle}")
                OutlinedButton({ preview = ClipEntity(projectId = id, startMs = 0, endMs = 0, title = p.title) }) { Text("Смотреть исходное видео") }
            }
        }
        item {
            Panel {
                Text("Поиск лучших моментов", style = MaterialTheme.typography.titleMedium)
                val style = runCatching { SearchStyle.valueOf(p.searchStyle) }.getOrDefault(SearchStyle.MIXED)
                Chips(SearchStyle.entries, style, { it.title }) { s -> update { it.copy(searchStyle = s.name) } }
                Text("Длина клипа")
                Chips(listOf(15, 30, 45, 60, 90), p.clipSeconds, { "$it с" }) { s -> update { it.copy(clipSeconds = s) } }
                Text("Язык речи")
                Chips(SpeechModels.all, model, { it.title }) { m -> update { it.copy(language = m.lang) } }
                val serverReady = settings?.serverUrl?.startsWith("https://") == true
                if (serverReady) SwitchRow("Распознавать на моём сервере", p.useServer, "Звук (без видео) будет отправлен по HTTPS на ${settings?.serverUrl}") {
                    if (it) confirmServer = true else update { pr -> pr.copy(useServer = false) }
                }
                if (!p.useServer) {
                    if (installed) Hint("✓ Модель «${model.title}» установлена, распознавание работает без интернета.")
                    else {
                        Hint("Модель речи «${model.title}» не установлена. Без неё не будет субтитров из речи — поиск учтёт только громкость и кадры.")
                        if (downloading == null) OutlinedButton({ ModelWorker.start(context, p.language) }) { Text("Скачать модель (~${model.sizeMb} МБ)") }
                        else {
                            val pr = downloading.progress.getFloat("progress", 0f)
                            LinearProgressIndicator({ pr }, Modifier.fillMaxWidth())
                            Hint(if (downloading.state == WorkInfo.State.ENQUEUED) "Ожидаю сеть…" else "Загрузка модели ${(pr * 100).toInt()}%")
                            TextButton({ WorkManager.getInstance(context).cancelUniqueWork(ModelWorker.name(p.language)) }) { Text("Отменить загрузку") }
                        }
                        modelWork.firstOrNull { it.state == WorkInfo.State.FAILED }?.outputData?.getString("error")?.let { ErrorText(it) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ chatPicker.safeLaunch(context, arrayOf("*/*")) }) { Text(if (p.chatImported) "Заменить файл чата" else "Импортировать чат (необязательно)") }
                    if (p.chatImported) TextButton({ ProjectFiles.chat(context, id).delete(); update { it.copy(chatImported = false) } }) { Text("Убрать") }
                }
                if (running) {
                    LinearProgressIndicator({ p.analysisProgress }, Modifier.fillMaxWidth())
                    Text("${p.analysisStage} · ${(p.analysisProgress * 100).toInt()}%")
                    OutlinedButton({ scope.launch { AnalyzeWorker.cancel(context, id) } }, Modifier.fillMaxWidth()) { Text("Отменить анализ") }
                } else {
                    ErrorText(p.analysisError)
                    if (p.analysisStatus == AnalysisStatus.CANCELLED.name) Hint(p.analysisStage)
                    if (p.analysisNote.isNotBlank() && p.analysisStatus == AnalysisStatus.DONE.name) Hint(p.analysisNote)
                    val label = when (p.analysisStatus) {
                        AnalysisStatus.ERROR.name -> "Повторить (с места остановки)"
                        AnalysisStatus.CANCELLED.name -> "Продолжить анализ"
                        AnalysisStatus.DONE.name -> "Найти заново с этими настройками"
                        else -> "Найти лучшие моменты"
                    }
                    Button({ withRights { scope.launch { AnalyzeWorker.start(context.applicationContext, id) } } }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Icon(AppIcons.Sparkle, null); Spacer(Modifier.width(8.dp)); Text(label)
                    }
                    if (p.analysisStatus != AnalysisStatus.NONE.name) TextButton({ confirmReset = true }) { Text("Сбросить данные анализа и распознавания") }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Клипы (${clips.size})", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton({
                    scope.launch {
                        val len = p.clipSeconds * 1000L
                        val b = ClipBounds.clamp(0, len, p.durationMs)
                        val cid = dao.insertClip(ClipEntity(projectId = id, startMs = b.startMs, endMs = b.endMs,
                            title = "Мой клип ${clips.size + 1}", reason = "Выбран вручную", manual = true, settingsJson = prefs.current().defaultClipJson))
                        nav.open("editor/$cid")
                    }
                }) { Icon(Icons.Default.Add, null); Text("Вручную") }
            }
        }
        val selected = clips.filter { it.selected }
        if (selected.isNotEmpty()) item {
            Button({
                withRights {
                    scope.launch {
                        selected.forEach { RenderQueue.add(context.applicationContext, p, it); dao.updateClip(it.copy(selected = false)) }
                        nav.tab("queue")
                    }
                }
            }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Экспортировать выбранные (${selected.size})") }
        }
        if (clips.isEmpty()) item { Hint("Запустите поиск или добавьте клип вручную. Ручная нарезка работает без моделей и интернета.") }
        items(clips, key = { it.id }) { c ->
            Panel(onClick = { nav.open("editor/${c.id}") }) {
                FrameImage(p.sourceUri, c.startMs + (c.endMs - c.startMs) / 2,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)), "Превью клипа ${c.title}")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(c.selected, { v -> scope.launch { dao.updateClip(c.copy(selected = v)) } })
                    Text(c.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                }
                Text("${formatTime(c.startMs)} – ${formatTime(c.endMs)} · ${(c.endMs - c.startMs) / 1000} с", color = Accent)
                if (c.reason.isNotBlank()) Hint(c.reason)
                Row {
                    TextButton({ preview = c }) { Icon(Icons.Default.PlayArrow, null); Text("Смотреть") }
                    TextButton({ nav.open("editor/${c.id}") }) { Icon(Icons.Default.Edit, null); Text("Монтаж") }
                    Spacer(Modifier.weight(1f))
                    IconButton({ scope.launch { dao.deleteClip(c.id) } }) { Icon(Icons.Default.Delete, "Удалить клип ${c.title}") }
                }
            }
        }
    }

    preview?.let { VideoDialog(p.sourceUri, it.startMs, it.endMs, it.title) { preview = null } }
    rightsFor?.let { action -> RightsDialog({ rightsFor = null }) { action() } }
    if (confirmServer) ConfirmDialog(
        "Отправить звук на сервер?",
        "Звуковая дорожка этого видео будет отправлена частями на ${settings?.serverUrl} для распознавания. Видеоряд не отправляется. Эталонный сервер удаляет звук сразу после обработки.",
        "Согласен", { confirmServer = false },
    ) { update { it.copy(useServer = true) } }
    if (confirmReset) ConfirmDialog("Сбросить анализ?", "Распознанная речь и уровни будут удалены. Клипы останутся.", "Сбросить", { confirmReset = false }) {
        ProjectFiles.clearAnalysis(context, id)
        update { it.copy(analysisStatus = AnalysisStatus.NONE.name, analysisNote = "", analysisError = "", analysisProgress = 0f) }
    }
}
