package ru.highlight.studio.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.Aspect
import ru.highlight.studio.core.BuiltInPresets
import ru.highlight.studio.core.CensorMode
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.Fonts
import ru.highlight.studio.core.LayoutMath
import ru.highlight.studio.core.LayoutMode
import ru.highlight.studio.core.NRect
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.SubAnimation
import ru.highlight.studio.core.SubtitleStyle
import ru.highlight.studio.core.TimeMap
import ru.highlight.studio.core.formatTime
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.media.Encoders
import ru.highlight.studio.media.Renderer
import ru.highlight.studio.work.RenderQueue

@Composable
private fun TabColumn(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

private fun sec(ms: Long) = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms % 1000 / 100)

/** Выбор файла с постоянным разрешением на чтение. */
@Composable
private fun rememberFilePicker(onPicked: (Uri) -> Unit): androidx.activity.result.ActivityResultLauncher<Array<String>> {
    val context = LocalContext.current
    return rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            onPicked(uri)
        }
    }
}

@Composable
fun TrimTab(vm: EditorVm, map: TimeMap, position: Long, seek: (Long) -> Unit) = TabColumn {
    val clip = vm.clip!!
    val duration = vm.project!!.durationMs
    var anchor by rememberSaveable(clip.id) { mutableStateOf(clip.startMs) }
    var anchorEnd by rememberSaveable(clip.id) { mutableStateOf(clip.endMs) }
    val from = (anchor - 60_000).coerceAtLeast(0)
    val to = (anchorEnd + 60_000).coerceAtMost(duration)
    OutlinedTextField(clip.title, { vm.setTitle(it) }, Modifier.fillMaxWidth(), label = { Text("Название клипа") }, singleLine = true)
    Text("Начало ${sec(clip.startMs)} · конец ${sec(clip.endMs)} · длина ${(clip.endMs - clip.startMs) / 1000.0} с", color = Accent)
    RangeSlider(
        value = clip.startMs.coerceIn(from, to).toFloat()..clip.endMs.coerceIn(from, to).toFloat(),
        onValueChange = { vm.setBounds(it.start.toLong(), it.endInclusive.toLong()) },
        onValueChangeFinished = { seek(vm.bounds.startMs) },
        valueRange = from.toFloat()..to.toFloat().coerceAtLeast(from + 1f),
        modifier = Modifier.semantics { contentDescription = "Временная шкала клипа" },
    )
    Hint("Шкала: ${formatTime(from)} – ${formatTime(to)}")
    listOf("Начало" to true, "Конец" to false).forEach { (label, isStart) ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, Modifier.weight(1f).padding(top = 12.dp))
            listOf(-1000L, -100L, 100L, 1000L).forEach { d ->
                OutlinedButton({
                    if (isStart) vm.setBounds(clip.startMs + d, clip.endMs) else vm.setBounds(clip.startMs, clip.endMs + d)
                    seek(if (isStart) vm.bounds.startMs else (vm.bounds.endMs - 2000).coerceAtLeast(vm.bounds.startMs))
                }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text((if (d > 0) "+" else "") + d / 1000.0) }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ vm.setBounds(position, clip.endMs) }) { Text("Начать отсюда") }
        OutlinedButton({ vm.setBounds(clip.startMs, position) }) { Text("Закончить здесь") }
    }
    Button({ vm.snap(); seek(vm.bounds.startMs) }, enabled = vm.words.isNotEmpty()) { Text("Не обрезать слова и концовку") }
    if (vm.words.isEmpty()) Hint("Доступно после распознавания речи.")
    OutlinedButton({ anchor = clip.startMs; anchorEnd = clip.endMs }) { Text("Центрировать шкалу на клипе") }
    if (vm.settings.audio.removeSilence) Hint("Вырезание тишины: ${map.segments.size} фрагм., итог ${formatTime(map.outputMs)}")
}

/** Выделение области веб-камеры на исходном кадре. */
@Composable
private fun WebcamPicker(vm: EditorVm, position: Long) {
    val context = LocalContext.current
    val p = vm.project!!
    var frame by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    androidx.compose.runtime.LaunchedEffect(p.sourceUri, position / 5000) {
        frame = withContext(Dispatchers.IO) { MediaTools.frame(context, Uri.parse(p.sourceUri), position, 640) }
    }
    val cam = vm.settings.layout.webcam
    fun set(r: NRect) = vm.update { it.copy(layout = it.layout.copy(webcam = LayoutMath.safe(r))) }
    Text("Где на исходном кадре веб-камера (перетащите рамку)")
    Box(Modifier.fillMaxWidth().aspectRatio(p.width.toFloat() / p.height.coerceAtLeast(1))) {
        frame?.let { Image(it.asImageBitmap(), "Исходный кадр", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
        Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
            detectDragGestures { change, d ->
                change.consume()
                val c = vm.settings.layout.webcam
                set(c.copy(x = c.x + d.x / size.width, y = c.y + d.y / size.height))
            }
        }) {
            drawRect(Pink, Offset(cam.x * size.width, cam.y * size.height), Size(cam.w * size.width, cam.h * size.height), style = Stroke(4.dp.toPx()))
        }
    }
    LabeledSlider("Ширина области", cam.w, 0.05f..1f, "${(cam.w * 100).toInt()}%") { set(cam.copy(w = it)) }
    LabeledSlider("Высота области", cam.h, 0.05f..1f, "${(cam.h * 100).toInt()}%") { set(cam.copy(h = it)) }
    LabeledSlider("Положение по горизонтали", cam.x, 0f..1f, "${(cam.x * 100).toInt()}%") { set(cam.copy(x = it)) }
    LabeledSlider("Положение по вертикали", cam.y, 0f..1f, "${(cam.y * 100).toInt()}%") { set(cam.copy(y = it)) }
}

@Composable
fun FrameTab(vm: EditorVm, position: Long) = TabColumn {
    val l = vm.settings.layout
    fun set(change: (ru.highlight.studio.core.LayoutSettings) -> ru.highlight.studio.core.LayoutSettings) = vm.update { it.copy(layout = change(it.layout)) }
    SectionTitle("Формат")
    Chips(Aspect.entries, vm.settings.export.aspectValue, { it.title }) { a -> vm.update { it.copy(export = it.export.copy(aspect = a.name)) } }
    SectionTitle("Компоновка")
    Chips(LayoutMode.entries, l.layoutMode, { it.title }) { m -> set { it.copy(mode = m.name) } }
    val crop = l.layoutMode == LayoutMode.FILL || l.layoutMode == LayoutMode.SPLIT || l.layoutMode == LayoutMode.PIP
    if (crop) {
        LabeledSlider("Смещение по горизонтали", l.offsetX, 0f..1f, "${(l.offsetX * 100).toInt()}%") { v -> set { it.copy(offsetX = v) } }
        LabeledSlider("Смещение по вертикали", l.offsetY, 0f..1f, "${(l.offsetY * 100).toInt()}%") { v -> set { it.copy(offsetY = v) } }
        LabeledSlider("Увеличение", l.zoom, 1f..3f, "%.2f×".format(l.zoom)) { v -> set { it.copy(zoom = v) } }
    }
    if (l.layoutMode == LayoutMode.SPLIT) LabeledSlider("Доля веб-камеры", l.splitRatio, 0.2f..0.6f, "${(l.splitRatio * 100).toInt()}%") { v -> set { it.copy(splitRatio = v) } }
    if (l.layoutMode == LayoutMode.PIP) {
        LabeledSlider("Размер окна камеры", l.pipWidth, 0.2f..0.9f, "${(l.pipWidth * 100).toInt()}%") { v -> set { it.copy(pipWidth = v) } }
        LabeledSlider("Окно: по горизонтали", l.pipX, 0f..1f, "${(l.pipX * 100).toInt()}%") { v -> set { it.copy(pipX = v) } }
        LabeledSlider("Окно: по вертикали", l.pipY, 0f..1f, "${(l.pipY * 100).toInt()}%") { v -> set { it.copy(pipY = v) } }
    }
    if (l.layoutMode == LayoutMode.SPLIT || l.layoutMode == LayoutMode.PIP) WebcamPicker(vm, position)
}

@Composable
fun SubtitleTab(vm: EditorVm, safeZones: Boolean, onSafeZones: (Boolean) -> Unit) = TabColumn {
    val s = vm.settings.subtitles
    fun set(change: (SubtitleStyle) -> SubtitleStyle) = vm.update { it.copy(subtitles = change(it.subtitles)) }
    val presets by vm.presets.collectAsStateWithLifecycle(emptyList())
    var naming by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }

    SwitchRow("Субтитры включены", vm.settings.subtitlesEnabled) { v -> vm.update { it.copy(subtitlesEnabled = v) } }
    SwitchRow("Показывать безопасные зоны", safeZones, "Розовым — примерные области кнопок и подписей TikTok и Shorts. В ролик не попадают.", onChange = onSafeZones)
    SectionTitle("Готовые стили")
    Chips(BuiltInPresets.map { it.first }, "", { it }) { n -> vm.applyStyle(BuiltInPresets.first { it.first == n }.second) }
    SectionTitle("Мои пресеты")
    presets.forEach { p ->
        InputChip(false, { vm.applyPreset(p.styleJson) }, { Text(p.name) }, trailingIcon = { TextButton({ vm.deletePreset(p.id) }) { Text("Удалить") } },
            modifier = Modifier.heightIn(min = 48.dp))
    }
    OutlinedButton({ naming = true }) { Text("Сохранить текущий как пресет") }

    SectionTitle("Шрифт")
    Chips(Fonts.keys.toList(), s.font, { Fonts[it]!! }) { f -> set { it.copy(font = f) } }
    LabeledSlider("Размер", s.sizePct, 3f..12f, "%.1f".format(s.sizePct)) { v -> set { it.copy(sizePct = v) } }
    LabeledSlider("Жирность", s.weight.toFloat(), 300f..900f, "${s.weight}") { v -> set { it.copy(weight = (v / 100).toInt() * 100) } }
    if (s.font == "russo_one" || s.font == "pacifico") Hint("У этого шрифта одно начертание — жирность не меняется.")
    SwitchRow("Курсив", s.italic) { v -> set { it.copy(italic = v) } }
    SwitchRow("ВСЕ ЗАГЛАВНЫЕ", s.uppercase) { v -> set { it.copy(uppercase = v) } }
    LabeledSlider("Расстояние между буквами", s.letterSpacing, -0.05f..0.2f, "%.2f".format(s.letterSpacing)) { v -> set { it.copy(letterSpacing = v) } }

    SectionTitle("Цвета")
    ColorRow("Цвет текста", s.textColor) { v -> set { it.copy(textColor = v) } }
    ColorRow("Активное слово", s.activeColor) { v -> set { it.copy(activeColor = v) } }
    ColorRow("Ключевые слова", s.keywordColor) { v -> set { it.copy(keywordColor = v) } }
    OutlinedTextField(s.keywords, { v -> set { it.copy(keywords = v) } }, Modifier.fillMaxWidth(), label = { Text("Ключевые слова через запятую (побед* — по началу)") })

    SectionTitle("Обводка и тень")
    LabeledSlider("Толщина обводки", s.outlineWidth, 0f..0.35f, "${(s.outlineWidth * 100).toInt()}%") { v -> set { it.copy(outlineWidth = v) } }
    ColorRow("Цвет обводки", s.outlineColor) { v -> set { it.copy(outlineColor = v) } }
    LabeledSlider("Сила тени", s.shadowStrength, 0f..0.3f, "${(s.shadowStrength * 100).toInt()}%") { v -> set { it.copy(shadowStrength = v) } }
    LabeledSlider("Направление тени", s.shadowAngle, 0f..360f, "${s.shadowAngle.toInt()}°") { v -> set { it.copy(shadowAngle = v) } }
    ColorRow("Цвет тени", s.shadowColor) { v -> set { it.copy(shadowColor = v) } }

    SectionTitle("Фон")
    LabeledSlider("Непрозрачность фона", s.bgAlpha, 0f..1f, "${(s.bgAlpha * 100).toInt()}%") { v -> set { it.copy(bgAlpha = v) } }
    ColorRow("Цвет фона", s.bgColor) { v -> set { it.copy(bgColor = v) } }
    LabeledSlider("Скругление", s.bgCorner, 0f..1f, "${(s.bgCorner * 100).toInt()}%") { v -> set { it.copy(bgCorner = v) } }
    LabeledSlider("Отступы фона", s.bgPadding, 0f..1f, "${(s.bgPadding * 100).toInt()}%") { v -> set { it.copy(bgPadding = v) } }

    SectionTitle("Расположение")
    Chips(listOf(0.2f, 0.5f, 0.68f, 0.76f), s.posY, { mapOf(0.2f to "Сверху", 0.5f to "Центр", 0.68f to "Над кнопками", 0.76f to "Низ")[it]!! }) { v -> set { it.copy(posY = v, posX = 0.5f) } }
    LabeledSlider("По горизонтали", s.posX, 0.05f..0.95f, "${(s.posX * 100).toInt()}%") { v -> set { it.copy(posX = v) } }
    LabeledSlider("По вертикали", s.posY, 0.05f..0.95f, "${(s.posY * 100).toInt()}%") { v -> set { it.copy(posY = v) } }
    LabeledSlider("Боковые поля", s.sideMargin, 0f..0.25f, "${(s.sideMargin * 100).toInt()}%") { v -> set { it.copy(sideMargin = v) } }

    SectionTitle("Показ")
    Chips(listOf(1, 2), s.maxLines, { if (it == 1) "Одна строка" else "Две строки" }) { v -> set { it.copy(maxLines = v) } }
    LabeledSlider("Символов в строке", s.maxChars.toFloat(), 8f..42f, "${s.maxChars}") { v -> set { it.copy(maxChars = v.toInt()) } }
    SwitchRow("По одному слову", s.wordByWord) { v -> set { it.copy(wordByWord = v) } }
    SwitchRow("Караоке: подсветка текущего слова", s.karaoke) { v -> set { it.copy(karaoke = v) } }
    Text("Анимация появления")
    Chips(SubAnimation.entries, SubAnimation.entries.firstOrNull { it.name == s.animation } ?: SubAnimation.NONE, { it.title }) { a -> set { it.copy(animation = a.name) } }
    SwitchRow("Подписи говорящих", s.showSpeakers, "Имена задаются вручную во вкладке «Расшифровка».") { v -> set { it.copy(showSpeakers = v) } }
    if (vm.settings.phrases != null) Hint("Длина строки перегруппирует фразы только после «Вернуть распознанное».")

    if (naming) AlertDialog(
        onDismissRequest = { naming = false },
        title = { Text("Название пресета") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true) },
        confirmButton = { Button({ vm.savePreset(name); naming = false; name = "" }, enabled = name.isNotBlank()) { Text("Сохранить") } },
        dismissButton = { TextButton({ naming = false }) { Text("Отмена") } },
    )
}

@Composable
fun TranscriptTab(vm: EditorVm, seek: (Long) -> Unit) = TabColumn {
    val phrases = vm.rawPhrases()
    if (phrases.isEmpty()) Hint("Для этого фрагмента нет текста.")
    if (vm.project!!.hasAudio && vm.modelInstalled()) {
        Button({ vm.recognizeClip() }, enabled = vm.recognizing != "Распознаю речь клипа…") { Text(if (phrases.isEmpty()) "Распознать речь клипа" else "Распознать клип заново") }
    } else if (phrases.isEmpty()) Hint("Скачайте модель речи на экране проекта или в настройках — или добавьте фразы вручную.")
    if (vm.recognizing.isNotBlank()) Hint(vm.recognizing)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({
            val b = vm.bounds
            val start = (phrases.lastOrNull()?.endMs ?: b.startMs).coerceIn(b.startMs, (b.endMs - 500).coerceAtLeast(b.startMs))
            vm.setPhrases(phrases + Phrase(start, (start + 2000).coerceAtMost(b.endMs), "Новая фраза"))
        }) { Text("Добавить фразу") }
        if (vm.settings.phrases != null) OutlinedButton({ vm.setPhrases(null) }) { Text("Вернуть распознанное") }
    }
    phrases.forEachIndexed { i, p ->
        Panel {
            TextButton({ seek(p.startMs) }) { Text("▶ ${sec(p.startMs - vm.bounds.startMs)} – ${sec(p.endMs - vm.bounds.startMs)}") }
            var text by remember(p.startMs, i) { mutableStateOf(p.text) }
            if (text.trim() != p.text.trim()) text = p.text
            OutlinedTextField(text, { v -> text = v; vm.editPhrase(i) { it.copy(text = v) } }, Modifier.fillMaxWidth(), label = { Text("Текст и пунктуация") })
            if (vm.settings.subtitles.showSpeakers) OutlinedTextField(p.speaker, { v -> vm.editPhrase(i) { it.copy(speaker = v) } }, Modifier.fillMaxWidth(), label = { Text("Говорящий") }, singleLine = true)
            listOf("Появление" to true, "Исчезновение" to false).forEach { (label, isStart) ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.weight(1f).padding(top = 12.dp))
                    listOf(-100L, 100L).forEach { d ->
                        OutlinedButton({
                            vm.editPhrase(i) {
                                if (isStart) it.copy(startMs = (it.startMs + d).coerceIn(0, it.endMs - 100), words = emptyList())
                                else it.copy(endMs = (it.endMs + d).coerceAtLeast(it.startMs + 100), words = emptyList())
                            }
                        }) { Text(if (d > 0) "+0.1" else "−0.1") }
                    }
                }
            }
            TextButton({ vm.setPhrases(phrases.filterIndexed { j, _ -> j != i }) }) { Text("Удалить фразу") }
        }
    }
    val t = vm.settings.text
    SectionTitle("Словарь имён и терминов")
    OutlinedTextField(t.dictionary, { v -> vm.update { it.copy(text = it.text.copy(dictionary = v)) } }, Modifier.fillMaxWidth(), minLines = 3,
        label = { Text("По строке: ошибка=Правильно") })
    SectionTitle("Цензура")
    Chips(CensorMode.entries, t.mode, { it.title }) { m -> vm.update { it.copy(text = it.text.copy(censorMode = m.name)) } }
    OutlinedTextField(t.censorWords, { v -> vm.update { it.copy(text = it.text.copy(censorWords = v)) } }, Modifier.fillMaxWidth(),
        label = { Text("Слова через запятую (блин* — по началу)") })
}

@Composable
fun SoundTab(vm: EditorVm, map: TimeMap) = TabColumn {
    val a = vm.settings.audio
    fun set(change: (ru.highlight.studio.core.AudioSettings) -> ru.highlight.studio.core.AudioSettings) = vm.update { it.copy(audio = change(it.audio)) }
    val context = LocalContext.current
    val music = rememberFilePicker { uri -> set { it.copy(musicUri = uri.toString(), musicName = MediaTools.displayName(context, uri)) } }
    LabeledSlider("Громкость видео", a.volume, 0f..2f, "${(a.volume * 100).toInt()}%") { v -> set { it.copy(volume = v) } }
    SwitchRow("Нормализация звука", a.normalize, "Выравнивает громкость при экспорте без клиппинга.") { v -> set { it.copy(normalize = v) } }
    LabeledSlider("Плавное появление", a.fadeInMs / 1000f, 0f..2f, "%.1f с".format(a.fadeInMs / 1000f)) { v -> set { it.copy(fadeInMs = (v * 1000).toLong()) } }
    LabeledSlider("Плавное затухание", a.fadeOutMs / 1000f, 0f..3f, "%.1f с".format(a.fadeOutMs / 1000f)) { v -> set { it.copy(fadeOutMs = (v * 1000).toLong()) } }
    SwitchRow("Удалять длинные паузы", a.removeSilence, "Предпросмотр сразу пропускает вырезаемые места.") { v -> set { it.copy(removeSilence = v) } }
    if (a.removeSilence) {
        LabeledSlider("Минимальная пауза", a.minSilenceMs / 1000f, 0.4f..3f, "%.1f с".format(a.minSilenceMs / 1000f)) { v -> set { it.copy(minSilenceMs = (v * 1000).toLong()) } }
        val cut = vm.bounds.durationMs - map.outputMs
        Hint("Будет вырезано %.1f с, склеек: ${map.segments.size - 1}".format(cut / 1000f))
        map.segments.zipWithNext().forEach { (x, y) -> Hint("Пауза ${sec(x.endMs - vm.bounds.startMs)} – ${sec(y.startMs - vm.bounds.startMs)}") }
    }
    SectionTitle("Музыка")
    Hint("Только ваш файл или трек, на который у вас есть разрешение. Музыка слышна в готовом ролике, в предпросмотре — только звук видео.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ music.safeLaunch(context, arrayOf("audio/*")) }) { Text(if (a.musicUri.isBlank()) "Выбрать музыку" else "Заменить") }
        if (a.musicUri.isNotBlank()) TextButton({ set { it.copy(musicUri = "", musicName = "") } }) { Text("Убрать") }
    }
    if (a.musicUri.isNotBlank()) {
        Text(a.musicName)
        LabeledSlider("Громкость музыки относительно речи", a.musicVolume, 0f..1f, "${(a.musicVolume * 100).toInt()}%") { v -> set { it.copy(musicVolume = v) } }
    }
}

@Composable
fun BrandTab(vm: EditorVm, position: Long) = TabColumn {
    val s = vm.settings
    val b = s.brand
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var coverPreview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var error by remember { mutableStateOf("") }
    fun set(change: (ru.highlight.studio.core.BrandSettings) -> ru.highlight.studio.core.BrandSettings) = vm.update { it.copy(brand = change(it.brand)) }
    val logo = rememberFilePicker { uri -> set { it.copy(logoUri = uri.toString()) } }
    val coverImage = rememberFilePicker { uri -> vm.update { it.copy(cover = it.cover.copy(imageUri = uri.toString())) } }

    OutlinedTextField(b.title, { v -> set { it.copy(title = v) } }, Modifier.fillMaxWidth(), label = { Text("Заголовок в начале клипа") })
    LabeledSlider("Показывать заголовок", b.titleSeconds, 1f..10f, "${b.titleSeconds.toInt()} с") { v -> set { it.copy(titleSeconds = v) } }
    OutlinedTextField(b.watermark, { v -> set { it.copy(watermark = v) } }, Modifier.fillMaxWidth(), label = { Text("Водяной знак / никнейм") }, singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ logo.safeLaunch(context, arrayOf("image/*")) }) { Text(if (b.logoUri.isBlank()) "Добавить логотип" else "Заменить логотип") }
        if (b.logoUri.isNotBlank()) TextButton({ set { it.copy(logoUri = "") } }) { Text("Убрать") }
    }
    Chips(listOf(0, 1, 2, 3), b.corner, { listOf("↖ Слева сверху", "↗ Справа сверху", "↙ Слева снизу", "↘ Справа снизу")[it] }) { v -> set { it.copy(corner = v) } }
    LabeledSlider("Непрозрачность знака", b.opacity, 0.2f..1f, "${(b.opacity * 100).toInt()}%") { v -> set { it.copy(opacity = v) } }

    SectionTitle("Обложка")
    Hint("Сохраняется отдельной картинкой в галерею — выберите её при публикации.")
    OutlinedButton({ vm.update { it.copy(cover = it.cover.copy(frameMs = position, imageUri = "")) } }) { Text("Кадр из текущей позиции (${sec(position)})") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ coverImage.safeLaunch(context, arrayOf("image/*")) }) { Text("Своя картинка") }
        if (s.cover.imageUri.isNotBlank()) TextButton({ vm.update { it.copy(cover = it.cover.copy(imageUri = "")) } }) { Text("Убрать") }
    }
    OutlinedTextField(s.cover.text, { v -> vm.update { it.copy(cover = it.cover.copy(text = v)) } }, Modifier.fillMaxWidth(), label = { Text("Текст на обложке") })
    Button({
        scope.launch {
            error = ""
            coverPreview = withContext(Dispatchers.IO) {
                runCatching {
                    val (w, h) = s.export.aspectValue.size(540)
                    Renderer(context).cover(vm.project!!, vm.bounds, vm.settings, w, h)
                }.onFailure { error = it.message.orEmpty() }.getOrNull()
            }
        }
    }) { Text("Показать обложку") }
    ErrorText(error)
    coverPreview?.let { Image(it.asImageBitmap(), "Обложка клипа", Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height)) }
}

@Composable
fun ExportTab(vm: EditorVm, nav: Nav) = TabColumn {
    val s = vm.settings
    val e = s.export
    val context = LocalContext.current
    var rights by remember { mutableStateOf(false) }
    val sizes = remember(e.aspect) { Encoders.supportedShortSides(e.aspectValue) }
    fun set(change: (ru.highlight.studio.core.ExportSettings) -> ru.highlight.studio.core.ExportSettings) = vm.update { it.copy(export = change(it.export)) }

    SectionTitle("Формат")
    Chips(Aspect.entries, e.aspectValue, { it.title }) { a -> set { it.copy(aspect = a.name) } }
    SectionTitle("Разрешение (поддерживает это устройство)")
    Chips(sizes, sizes.firstOrNull { it <= e.shortSide } ?: sizes.last(), { val (w, h) = e.aspectValue.size(it); "$w×$h" }) { v -> set { it.copy(shortSide = v) } }
    SectionTitle("Частота кадров")
    Chips(Encoders.fpsOptions(vm.project!!.fps), e.fps, { if (it == 0) "Как в исходнике" else "$it к/с" }) { v -> set { it.copy(fps = v) } }
    SwitchRow("Вшить субтитры в видео", e.burnSubtitles) { v -> set { it.copy(burnSubtitles = v) } }
    SwitchRow("Сохранить SRT-файл", e.exportSrt, "В папку «Загрузки/Highlight».") { v -> set { it.copy(exportSrt = v) } }

    SectionTitle("Черновик для публикации")
    Hint("Ничего не публикуется автоматически.")
    OutlinedTextField(s.description, { v -> vm.update { it.copy(description = v) } }, Modifier.fillMaxWidth(), label = { Text("Название и описание") })
    OutlinedTextField(s.hashtags, { v -> vm.update { it.copy(hashtags = v) } }, Modifier.fillMaxWidth(), label = { Text("Хештеги") })

    fun enqueue() = vm.flush { clip ->
        RenderQueue.add(context.applicationContext, vm.project!!, clip)
        nav.tab("queue")
    }
    Button({ if (vm.project!!.rightsConfirmed) enqueue() else rights = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Создать ролик") }
    OutlinedButton({ vm.saveAsDefault(); nav.message("Оформление сохранено для новых клипов") }, Modifier.fillMaxWidth()) { Text("Использовать оформление по умолчанию") }
    OutlinedButton({ vm.applyToAll { nav.message("Оформление применено к клипам: $it") } }, Modifier.fillMaxWidth()) { Text("Применить ко всем клипам проекта") }

    if (rights) RightsDialog({ rights = false }) { vm.confirmRights { enqueue() } }
}
