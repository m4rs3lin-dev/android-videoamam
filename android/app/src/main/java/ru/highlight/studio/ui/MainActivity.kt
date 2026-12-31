package ru.highlight.studio.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.dao
import ru.highlight.studio.twitch.TwitchClient
import ru.highlight.studio.work.RenderQueue

/** Навигация: стек маршрутов, переживает поворот экрана и пересоздание процесса. */
class Nav(private val get: () -> List<String>, private val set: (List<String>) -> Unit, val message: (String) -> Unit) {
    fun open(route: String) = set(get() + route)
    fun tab(route: String) = set(listOf(route))
    fun back() { if (get().size > 1) set(get().dropLast(1)) }
    /** Заменяет текущий экран (после импорта). */
    fun replace(route: String) = set(get().dropLast(1) + route)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            runCatching { RenderQueue.onAppStart(applicationContext) }
            // Twitch требует проверять токен при запуске и затем раз в час.
            while (true) {
                runCatching { TwitchClient(applicationContext).validate() }
                kotlinx.coroutines.delay(3_600_000)
            }
        }
        setContent { MaterialTheme(colorScheme = Colors, typography = AppTypography) { AppRoot() } }
    }
}

@Composable
fun AppRoot() {
    var stack by rememberSaveable { mutableStateOf(arrayListOf("home")) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val nav = Nav({ stack }, { stack = ArrayList(it) }) { text -> scope.launch { snackbar.showSnackbar(text) } }
    val route = stack.last()
    val tabs = listOf(
        Triple("home", "Проекты", Icons.Default.Home), Triple("twitch", "Twitch", Icons.Default.Search),
        Triple("queue", "Ролики", AppIcons.Library), Triple("settings", "Настройки", Icons.Default.Settings),
    )
    val context = LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(route) {
        // Разрешения запрашиваются только тогда, когда они нужны: уведомления и (на Android 8–9) запись в галерею.
        if (route == "queue" || route.startsWith("project/")) {
            val needed = when {
                Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.POST_NOTIFICATIONS)
                Build.VERSION.SDK_INT <= 28 -> arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else -> emptyArray()
            }.filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) permissions.launch(needed.toTypedArray())
        }
    }
    BackHandler(stack.size > 1 || route != "home") { if (stack.size > 1) nav.back() else nav.tab("home") }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (tabs.any { it.first == route }) NavigationBar {
                tabs.forEach { (r, title, icon) ->
                    NavigationBarItem(selected = route == r, onClick = { nav.tab(r) }, icon = { Icon(icon, null) }, label = { Text(title, maxLines = 1) })
                }
            }
        },
    ) { padding ->
        val holder = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize().padding(padding)) {
            holder.SaveableStateProvider(route) {
                val parts = route.split('/', limit = 2)
                when (parts[0]) {
                    "home" -> HomeScreen(nav)
                    "twitch" -> TwitchScreen(nav)
                    "vod" -> VodScreen(nav)
                    "queue" -> QueueScreen(nav)
                    "settings" -> SettingsScreen(nav)
                    "project" -> ProjectScreen(nav, parts[1].toLong())
                    "editor" -> EditorScreen(nav, parts[1].toLong())
                }
            }
        }
    }
}

/** Выбор локального видео через системный диалог и создание проекта. */
@Composable
fun rememberVideoImporter(nav: Nav, template: () -> ProjectEntity? = { null }, busy: (Boolean) -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) {
            nav.message("Импорт отменён")
        } else scope.launch {
            busy(true)
            try {
                val defaults = ru.highlight.studio.data.Prefs(context).current()
                val base = template() ?: ProjectEntity(title = "", sourceUri = "", ownsSource = false, durationMs = 0, width = 0, height = 0, hasAudio = false)
                val id = MediaTools.importVideo(context.applicationContext, uri, false, base.copy(language = defaults.language))
                nav.open("project/$id")
            } catch (e: Exception) {
                nav.message(e.message ?: "Не удалось импортировать видео")
            } finally {
                busy(false)
            }
        }
    }
    return { launcher.safeLaunch(context, arrayOf("video/*")) }
}
