package ru.highlight.studio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.media.SpeechModel
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.twitch.TwitchClient
import ru.highlight.studio.work.ModelWorker

@Composable
private fun ModelRow(m: SpeechModel, nav: Nav) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var changes by remember { mutableIntStateOf(0) }
    val work by remember(m.lang) { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ModelWorker.name(m.lang)) }
        .collectAsStateWithLifecycle(emptyList())
    val active = work.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    val installed = remember(work, changes) { SpeechModels.installed(context, m.lang) }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            nav.message("Распаковываю модель…")
            val r = withContext(Dispatchers.IO) { runCatching { SpeechModels.importZip(context, uri, m) } }
            changes++
            nav.message(r.exceptionOrNull()?.message ?: "Модель установлена")
        }
    }
    Panel {
        Text("${m.title} · ~${m.sizeMb} МБ" + if (installed) " · ✓ установлена" else "", style = MaterialTheme.typography.titleMedium)
        if (active != null) {
            LinearProgressIndicator({ active.progress.getFloat("progress", 0f) }, Modifier.fillMaxWidth())
            TextButton({ WorkManager.getInstance(context).cancelUniqueWork(ModelWorker.name(m.lang)) }) { Text("Отменить") }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (installed) OutlinedButton({ SpeechModels.delete(context, m); changes++ }) { Text("Удалить") }
            else {
                Button({ ModelWorker.start(context, m.lang) }) { Text("Скачать") }
                TextButton({ import.safeLaunch(context, arrayOf("application/zip", "application/octet-stream")) }) { Text("Из zip-файла") }
            }
        }
        work.firstOrNull { it.state == WorkInfo.State.FAILED }?.outputData?.getString("error")?.let { if (!installed) ErrorText(it) }
    }
}

@Composable
fun SettingsScreen(nav: Nav) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context) }
    val tokens by prefs.tokens.collectAsStateWithLifecycle(null)
    var clientId by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var licenses by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        if (!loaded) prefs.current().let { clientId = it.twitchClientId; url = it.serverUrl; token = it.serverToken; loaded = true }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Настройки", style = MaterialTheme.typography.headlineMedium) }
        item {
            Panel {
                Text("Twitch", style = MaterialTheme.typography.titleMedium)
                Hint("Client ID приложения типа Public из dev.twitch.tv/console. Client Secret не нужен и не должен вводиться.")
                OutlinedTextField(clientId, { clientId = it }, Modifier.fillMaxWidth(), label = { Text("Client ID") }, singleLine = true)
                Button({ scope.launch { prefs.setClientId(clientId); nav.message("Сохранено") } }) { Text("Сохранить Client ID") }
                tokens?.let { t ->
                    Hint("Аккаунт: ${t.login}")
                    OutlinedButton({ scope.launch { TwitchClient(context.applicationContext).runCatching { logout() }.onFailure { prefs.clearTokens() } } }) { Text("Выйти и отозвать токен") }
                }
            }
        }
        item { SectionTitle("Модели распознавания речи (на устройстве)") }
        item { Hint("Vosk, лицензия Apache 2.0. Загружаются с alphacephei.com по вашему запросу. Звук никуда не отправляется.") }
        items(SpeechModels.all, key = { it.lang }) { ModelRow(it, nav) }
        item {
            Panel {
                Text("Свой сервер распознавания (необязательно)", style = MaterialTheme.typography.titleMedium)
                Hint("Даёт пунктуацию и более высокое качество. Инструкция — в README, папка server/. Только HTTPS; отправка включается отдельно в каждом проекте.")
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("https://адрес-сервера") }, singleLine = true)
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("Токен доступа") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Button({
                    if (url.isNotBlank() && !url.startsWith("https://")) nav.message("Нужен адрес, начинающийся с https://")
                    else scope.launch { prefs.setServer(url, token); nav.message("Сохранено") }
                }) { Text("Сохранить сервер") }
            }
        }
        item {
            Panel {
                Text("Приватность", style = MaterialTheme.typography.titleMedium)
                Hint("Нет рекламы и аналитики. Видео остаются на телефоне. В сеть приложение обращается только к Twitch, за моделями речи и — с вашего согласия — к вашему серверу.")
                TextButton({
                    licenses = if (licenses.isNotBlank()) "" else context.assets.list("licenses").orEmpty().joinToString("\n\n") { f ->
                        context.assets.open("licenses/$f").bufferedReader().use { it.readText() }.take(1500) + "…"
                    }
                }) { Text("Лицензии шрифтов (SIL OFL 1.1)") }
                if (licenses.isNotBlank()) Hint(licenses)
            }
        }
    }
}
