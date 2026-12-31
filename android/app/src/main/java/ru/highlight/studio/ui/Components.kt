package ru.highlight.studio.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ru.highlight.studio.data.MediaTools
import java.net.URL

val Accent = Color(0xFFB8FF3D)
val Pink = Color(0xFFFF4D8D)
val Violet = Color(0xFF8B6CFF)
val Muted = Color(0xFFA9A9BC)

val Colors = darkColorScheme(
    primary = Accent, onPrimary = Color(0xFF101400), secondary = Violet, onSecondary = Color.White,
    tertiary = Pink, background = Color(0xFF0B0B12), onBackground = Color(0xFFF2F2F8),
    surface = Color(0xFF0B0B12), onSurface = Color(0xFFF2F2F8), surfaceVariant = Color(0xFF1C1C2A),
    onSurfaceVariant = Color(0xFFC4C4D6), surfaceContainer = Color(0xFF151520), surfaceContainerHigh = Color(0xFF1C1C2A),
    surfaceContainerHighest = Color(0xFF242436), surfaceContainerLow = Color(0xFF151520),
    secondaryContainer = Color(0xFF2E2756), onSecondaryContainer = Color(0xFFE6DFFF),
    primaryContainer = Color(0xFF2C3D0C), onPrimaryContainer = Color(0xFFDCFF9E), outline = Color(0xFF6C6C85),
    error = Color(0xFFFF7A7A), errorContainer = Color(0xFF4A1518), onErrorContainer = Color(0xFFFFDADA),
)

val AppTypography = Typography().let {
    it.copy(
        headlineMedium = it.headlineMedium.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) }
}

@Composable
fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = modifier)

@Composable
fun ErrorText(text: String) {
    if (text.isNotBlank()) Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) }, modifier = Modifier.heightIn(min = 40.dp))
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(display, style = MaterialTheme.typography.bodyMedium, color = Accent)
        }
        Slider(value.coerceIn(range.start, range.endInclusive), onChange, valueRange = range,
            modifier = Modifier.semantics { contentDescription = "$label: $display" })
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label)
            if (hint != null) Hint(hint)
        }
        Switch(checked, null, enabled = enabled)
    }
}

private val Palette = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFFFFE14D, 0xFFB8FF3D, 0xFF39FF88, 0xFF33E1FF, 0xFF4D7CFF, 0xFF8B6CFF,
    0xFFFF3D81, 0xFFFF4D4D, 0xFFFF8A1F, 0xFFF5E9C8, 0xFF7A7A8C,
)
private val ColorNames = listOf("белый", "чёрный", "жёлтый", "лайм", "зелёный", "голубой", "синий", "фиолетовый", "розовый", "красный", "оранжевый", "кремовый", "серый")

@Composable
fun ColorRow(label: String, value: Long, onChange: (Long) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Palette.forEachIndexed { i, c ->
                Box(
                    Modifier.size(48.dp).clip(CircleShape).clickable { onChange(c) }
                        .semantics { contentDescription = "$label: ${ColorNames[i]}" + if (c == value) ", выбран" else "" }
                        .padding(5.dp).clip(CircleShape).background(if (c == value) Accent else Color(0xFF45455A)).padding(if (c == value) 4.dp else 1.dp)
                        .clip(CircleShape).background(Color(c))
                )
            }
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { Button(onClick = { onDismiss(); onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
fun RightsDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) = ConfirmDialog(
    "Права на видео",
    "Подтвердите, что у вас есть право использовать это видео: вы автор, правообладатель или получили разрешение. Ответственность за публикацию несёте вы.",
    "Подтверждаю", onDismiss, onConfirm,
)

private object ImageCache {
    val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    val gate = Semaphore(3)
}

@Composable
private fun CachedImage(key: String, description: String, modifier: Modifier, load: () -> Bitmap?) {
    val bitmap by produceState(ImageCache.cache.get(key), key) {
        value = ImageCache.cache.get(key) ?: withContext(Dispatchers.IO) {
            ImageCache.gate.withPermit { runCatching(load).getOrNull()?.also { ImageCache.cache.put(key, it) } }
        }
    }
    Box(modifier.background(Color(0xFF242436)), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) Image(b.asImageBitmap(), description, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Icon(AppIcons.Movie, description, tint = Muted)
    }
}

@Composable
fun RemoteImage(url: String, description: String, modifier: Modifier) =
    CachedImage(url, description, modifier) {
        if (!url.startsWith("https://")) null else URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 15_000 }
            .getInputStream().use { BitmapFactory.decodeStream(it) }
    }

/** Превью кадра из исходного видео. */
@Composable
fun FrameImage(uri: String, ms: Long, modifier: Modifier, description: String = "Кадр из видео") {
    val context = LocalContext.current
    CachedImage("$uri@$ms", description, modifier) { MediaTools.frame(context, Uri.parse(uri), ms, 480) }
}

/** Не падает, если в прошивке нет системного приложения для выбора файла. */
fun <I> androidx.activity.result.ActivityResultLauncher<I>.safeLaunch(context: android.content.Context, input: I) {
    try {
        launch(input)
    } catch (e: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "На устройстве нет приложения для выбора файлов. Включите «Файлы» и повторите.", android.widget.Toast.LENGTH_LONG).show()
    }
}
