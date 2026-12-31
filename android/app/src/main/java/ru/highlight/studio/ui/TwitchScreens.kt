package ru.highlight.studio.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.highlight.studio.core.formatTime
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.twitch.Channel
import ru.highlight.studio.twitch.DeviceCode
import ru.highlight.studio.twitch.TwitchClient
import ru.highlight.studio.twitch.TwitchClip
import ru.highlight.studio.twitch.TwitchParse
import ru.highlight.studio.twitch.Vod
import ru.highlight.studio.twitch.VodSort
import java.io.File

class TwitchVm(app: Application) : AndroidViewModel(app) {
    private val client = TwitchClient(app)
    val prefs = Prefs(app)
    var query by mutableStateOf("")
    var channels by mutableStateOf<List<Channel>?>(null)
    var channel by mutableStateOf<Channel?>(null)
    var vods by mutableStateOf<List<Vod>>(emptyList())
    var cursor by mutableStateOf<String?>(null)
    var vod by mutableStateOf<Vod?>(null)
    var clips by mutableStateOf<List<TwitchClip>?>(null)
    var error by mutableStateOf("")
    var info by mutableStateOf("")
    var loading by mutableStateOf(false)
    var device by mutableStateOf<DeviceCode?>(null)
    var download by mutableFloatStateOf(-1f)
    var openProject by mutableStateOf<Long?>(null)
    private var authJob: Job? = null
    private var downloadJob: Job? = null

    private fun run(block: suspend () -> Unit): Job = viewModelScope.launch {
        loading = true
        error = ""
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Неизвестная ошибка"
        } finally {
            loading = false
        }
    }

    fun login(clipAccess: Boolean) {
        authJob?.cancel()
        authJob = run {
            try {
                val d = client.startDevice(clipAccess)
                device = d
                loading = false
                client.awaitDevice(d, clipAccess)
            } finally {
                device = null
            }
        }
    }

    fun cancelLogin() { authJob?.cancel(); device = null }
    fun logout() = run { client.logout(); channels = null; channel = null }
    fun search() { if (query.isNotBlank()) run { channel = null; channels = client.searchChannels(query) } }

    fun open(c: Channel) {
        channel = c
        vods = emptyList()
        cursor = null
        loadMore()
    }

    fun loadMore() {
        val c = channel ?: return
        run {
            val (list, next) = client.vods(c.id, cursor)
            vods = (vods + list).distinctBy { it.id }
            cursor = next
        }
    }

    fun select(v: Vod) { vod = v; clips = null; error = ""; info = "" }

    fun loadClips() {
        val v = vod ?: return
        run { clips = client.clipsOfVod(v.userId, v) }
    }

    fun createClip(endSec: Int, duration: Int, title: String) {
        val v = vod ?: return
        run {
            info = "Twitch создаёт клип…"
            try {
                val id = client.createClipFromVod(v, endSec, duration, title)
                info = "Клип создан. Скачиваю…"
                importClip(TwitchClip(id, title, duration.toFloat(), "", v.id, endSec - duration, "", ""))
            } catch (e: Exception) {
                info = ""
                throw e
            }
        }
    }

    fun importClip(clip: TwitchClip) {
        val v = vod ?: return
        val app = getApplication<Application>()
        downloadJob?.cancel()
        downloadJob = run {
            val file = File(app.filesDir, "downloads/${clip.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}.mp4")
            file.parentFile!!.mkdirs()
            try {
                download = 0f
                client.downloadClip(v.userId, clip.id, file) { download = it }
                openProject = MediaTools.importVideo(
                    app, Uri.fromFile(file), true,
                    template(v).copy(title = clip.title.ifBlank { v.title }, language = prefs.current().language),
                )
                info = ""
            } catch (e: Exception) {
                file.delete()
                info = ""
                throw e
            } finally {
                download = -1f
            }
        }
    }

    fun cancelDownload() { downloadJob?.cancel(); download = -1f; info = "Загрузка отменена" }

    fun template(v: Vod) = ProjectEntity(
        title = "", sourceUri = "", ownsSource = false, durationMs = 0, width = 0, height = 0, hasAudio = false,
        channelName = v.userName, vodId = v.id, vodTitle = v.title, vodUrl = v.url,
    )
}

@Composable
private fun activityVm(): TwitchVm = viewModel(LocalContext.current as androidx.activity.ComponentActivity)

private fun openUrl(context: android.content.Context, url: String, nav: Nav) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { nav.message("Нет браузера для открытия ссылки") }
}

@Composable
fun TwitchScreen(nav: Nav) {
    val vm = activityVm()
    val context = LocalContext.current
    val settings by vm.prefs.settings.collectAsStateWithLifecycle(null)
    val tokens by vm.prefs.tokens.collectAsStateWithLifecycle(null)
    var clipAccess by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(VodSort.NEWEST) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Twitch", style = MaterialTheme.typography.headlineMedium) }
        val s = settings ?: return@LazyColumn
        if (s.twitchClientId.isBlank()) {
            item {
                Panel {
                    Text("Нужен Client ID", style = MaterialTheme.typography.titleMedium)
                    Hint("Зарегистрируйте приложение на dev.twitch.tv/console (тип клиента — Public, секрет не нужен) и вставьте Client ID в настройках.")
                    Button({ nav.tab("settings") }) { Text("Открыть настройки") }
                    TextButton({ openUrl(context, "https://dev.twitch.tv/console/apps", nav) }) { Text("Открыть консоль Twitch") }
                }
            }
            return@LazyColumn
        }
        val t = tokens
        if (t == null) {
            item {
                Panel {
                    val d = vm.device
                    if (d == null) {
                        Text("Вход в Twitch", style = MaterialTheme.typography.titleMedium)
                        Hint("Официальный вход: вы подтверждаете код на сайте Twitch, пароль приложение не видит.")
                        SwitchRow("Доступ к клипам", clipAccess, "Только если вы владелец или редактор канала: создавать и скачивать клипы из VOD.") { clipAccess = it }
                        Button({ vm.login(clipAccess) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !vm.loading) { Text("Подключить Twitch") }
                    } else {
                        Text("Введите код на Twitch")
                        Text(d.userCode, style = MaterialTheme.typography.headlineMedium, color = Accent)
                        Button({ openUrl(context, d.uri, nav) }, Modifier.fillMaxWidth()) { Text("Открыть twitch.tv/activate") }
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Hint("Ожидаю подтверждения…")
                        TextButton({ vm.cancelLogin() }) { Text("Отмена") }
                    }
                    ErrorText(vm.error)
                }
            }
            return@LazyColumn
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint("Вы вошли как ${t.login}" + if (t.scopes.contains("manage:clips")) " · доступ к клипам" else "", Modifier.weight(1f))
                TextButton({ vm.logout() }) { Text("Выйти") }
            }
        }
        item {
            OutlinedTextField(
                vm.query, { vm.query = it }, Modifier.fillMaxWidth(), label = { Text("Название канала") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { vm.search() }),
                trailingIcon = { IconButton({ vm.search() }) { Icon(Icons.Default.Search, "Искать") } },
            )
        }
        if (vm.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (vm.error.isNotBlank()) item { Panel { ErrorText(vm.error); OutlinedButton({ if (vm.channel != null) vm.loadMore() else vm.search() }) { Text("Повторить") } } }
        val ch = vm.channel
        if (ch == null) {
            vm.channels?.let { list ->
                if (list.isEmpty()) item { Hint("Ничего не найдено") }
                items(list, key = { it.id }) { c ->
                    Panel(onClick = { vm.open(c) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RemoteImage(c.avatar, "Аватар ${c.name}", Modifier.size(56.dp).clip(CircleShape))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, style = MaterialTheme.typography.titleMedium)
                                Hint(if (c.live) "● В эфире · ${c.game}" else c.login)
                            }
                        }
                    }
                }
            }
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ vm.channel = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад к каналам") }
                    Text("VOD канала ${ch.name}", style = MaterialTheme.typography.titleMedium)
                }
            }
            item {
                Column {
                    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Фильтр по названию") }, singleLine = true)
                    Chips(listOf("", "archive", "highlight", "upload"), type, { mapOf("" to "Все", "archive" to "Трансляции", "highlight" to "Хайлайты", "upload" to "Загрузки")[it]!! }) { type = it }
                    Chips(VodSort.entries, sort, { it.title }) { sort = it }
                }
            }
            val shown = TwitchParse.filterSort(vm.vods, filter, type.ifBlank { null }, sort)
            if (shown.isEmpty() && !vm.loading) item { Hint("Доступных VOD нет (Twitch хранит записи ограниченное время).") }
            items(shown, key = { it.id }) { v ->
                Panel(onClick = { vm.select(v); nav.open("vod") }) {
                    RemoteImage(v.thumbnail, "Превью: ${v.title}", Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)))
                    Text(v.title, style = MaterialTheme.typography.titleMedium)
                    Hint("${v.createdAt.take(10)} · ${formatTime(v.durationSec * 1000L)} · ${v.views} просмотров")
                }
            }
            if (vm.cursor != null) item { OutlinedButton({ vm.loadMore() }, Modifier.fillMaxWidth(), enabled = !vm.loading) { Text("Загрузить ещё") } }
        }
    }
}

@Composable
fun VodScreen(nav: Nav) {
    val vm = activityVm()
    val v = vm.vod
    val context = LocalContext.current
    val tokens by vm.prefs.tokens.collectAsStateWithLifecycle(null)
    var position by rememberSaveable { mutableStateOf("") }
    var duration by rememberSaveable { mutableStateOf(45f) }
    var confirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pick = rememberVideoImporter(nav, template = { v?.let { vm.template(it) } })
    LaunchedEffect(v) { if (v == null) nav.back() }
    LaunchedEffect(vm.openProject) {
        vm.openProject?.let { vm.openProject = null; nav.open("project/$it") }
    }
    if (v == null) return

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                Text(v.userName, style = MaterialTheme.typography.titleLarge)
            }
        }
        item {
            Panel {
                RemoteImage(v.thumbnail, "Превью VOD", Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)))
                Text(v.title, style = MaterialTheme.typography.titleMedium)
                Hint("${v.createdAt.take(10)} · ${formatTime(v.durationSec * 1000L)}")
                TextButton({ openUrl(context, v.url, nav) }) { Text("Посмотреть на Twitch") }
            }
        }
        item {
            Panel {
                Text("Почему нельзя импортировать VOD целиком", style = MaterialTheme.typography.titleMedium)
                Hint("Официальный Twitch API отдаёт только описание и ссылку на страницу VOD, но не видеофайл. Приложение не обходит это ограничение. Если это ваш стрим, скачайте запись в Видеопродюсере Twitch (Creator Dashboard → Content → Video Producer → Download) и выберите файл — связь с VOD сохранится.")
                Button(pick, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Выбрать файл этого VOD на телефоне") }
            }
        }
        item {
            Panel {
                Text("Официальные клипы (владелец или редактор)", style = MaterialTheme.typography.titleMedium)
                if (tokens?.scopes?.contains("manage:clips") != true) {
                    Hint("Чтобы скачивать клипы, выйдите из Twitch и войдите снова, включив «Доступ к клипам».")
                } else {
                    Hint("Twitch разрешает скачать MP4 клипа длиной 5–60 секунд. Можно взять готовый клип или создать новый из этого VOD (он появится на канале).")
                    OutlinedButton({ vm.loadClips() }, Modifier.fillMaxWidth(), enabled = !vm.loading) { Text("Показать клипы этого VOD") }
                    OutlinedTextField(position, { position = it }, Modifier.fillMaxWidth(), label = { Text("Конец фрагмента, ч:мм:сс") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
                    LabeledSlider("Длительность", duration, 5f..60f, "${duration.toInt()} с") { duration = it }
                    Button({
                        val parts = position.trim().split(':').map { it.toIntOrNull() }
                        val sec = if (parts.isEmpty() || parts.any { it == null }) -1 else parts.fold(0) { a, b -> a * 60 + b!! }
                        if (sec < duration.toInt() || sec > v.durationSec) vm.error = "Укажите позицию от ${duration.toInt()} с до конца VOD (${formatTime(v.durationSec * 1000L)})."
                        else confirm = { vm.createClip(sec, duration.toInt(), v.title.take(80).ifBlank { "Highlight" }) }
                    }, Modifier.fillMaxWidth(), enabled = !vm.loading) { Text("Создать клип и импортировать") }
                }
                if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (vm.download >= 0) {
                    LinearProgressIndicator({ vm.download }, Modifier.fillMaxWidth())
                    TextButton({ vm.cancelDownload() }) { Text("Отменить загрузку") }
                }
                if (vm.info.isNotBlank()) Hint(vm.info)
                ErrorText(vm.error)
            }
        }
        vm.clips?.let { list ->
            if (list.isEmpty()) item { Hint("У этого VOD пока нет клипов.") }
            items(list, key = { it.id }) { c ->
                Panel {
                    RemoteImage(c.thumbnail, "Превью клипа", Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)))
                    Text(c.title, style = MaterialTheme.typography.titleMedium)
                    Hint("${c.durationSec.toInt()} с" + (c.vodOffset?.let { " · с ${formatTime(it * 1000L)} в VOD" } ?: ""))
                    Button({ confirm = { vm.importClip(c) } }, enabled = !vm.loading) { Text("Скачать и открыть") }
                }
            }
        }
    }
    confirm?.let { action -> RightsDialog({ confirm = null }) { action() } }
}
