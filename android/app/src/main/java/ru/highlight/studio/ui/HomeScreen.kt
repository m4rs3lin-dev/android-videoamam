package ru.highlight.studio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.highlight.studio.core.formatTime
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.dao

@Composable
fun HomeScreen(nav: Nav) {
    val context = LocalContext.current
    val projects by remember { context.dao.projects() }.collectAsStateWithLifecycle(emptyList())
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ProjectEntity?>(null) }
    var deleteResults by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pick = rememberVideoImporter(nav, busy = { busy = it })

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF34206E), Color(0xFF6B1745), Color(0xFF15151F)))).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("ХАЙЛАЙТ", style = MaterialTheme.typography.headlineMedium, color = Accent)
                Text("Найдите лучшие моменты стрима и превратите их в Shorts и TikTok с субтитрами.")
                Button(pick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !busy) {
                    Icon(AppIcons.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("Выбрать видео с телефона")
                }
                OutlinedButton({ nav.tab("twitch") }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Icon(Icons.Default.Search, null); Spacer(Modifier.width(8.dp)); Text("Найти канал Twitch")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        item { SectionTitle("Мои проекты") }
        if (projects.isEmpty()) item {
            Panel { Text("Проектов пока нет"); Hint("Выберите видео — оно не копируется и не отправляется в интернет. Twitch для этого не нужен.") }
        }
        items(projects, key = { it.id }) { p ->
            Panel(onClick = { nav.open("project/${p.id}") }) {
                Box(Modifier.fillMaxWidth()) {
                    FrameImage(p.sourceUri, p.durationMs / 3, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)))
                    Text(formatTime(p.durationMs), Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color(0xCC000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Hint(listOf(p.channelName, p.vodTitle).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Локальный файл" })
                    }
                    IconButton({ deleting = p; deleteResults = false }) { Icon(Icons.Default.Delete, "Удалить проект ${p.title}") }
                }
            }
        }
    }

    deleting?.let { p ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить проект?") },
            text = {
                Column {
                    Text(if (p.ownsSource) "Скачанное приложением исходное видео будет удалено." else "Ваш исходный файл останется на телефоне — удаляются только проект и данные анализа.")
                    SwitchRow("Удалить и готовые ролики", deleteResults) { deleteResults = it }
                }
            },
            confirmButton = {
                Button({
                    deleting = null
                    scope.launch {
                        ru.highlight.studio.work.AnalyzeWorker.cancel(context, p.id)
                        MediaTools.deleteProject(context, p, deleteResults)
                    }
                }) { Text("Удалить") }
            },
            dismissButton = { androidx.compose.material3.TextButton({ deleting = null }) { Text("Отмена") } },
        )
    }
}
