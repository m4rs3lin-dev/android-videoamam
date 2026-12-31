package ru.highlight.studio.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import ru.highlight.studio.core.LayoutSettings
import ru.highlight.studio.core.Subtitles
import ru.highlight.studio.core.TimeMap
import ru.highlight.studio.core.formatTime
import ru.highlight.studio.media.ClipPlanner
import ru.highlight.studio.media.LayoutEffect
import ru.highlight.studio.media.OverlayPainter
import java.util.concurrent.atomic.AtomicReference

private val Tabs = listOf("Обрезка", "Кадр", "Субтитры", "Расшифровка", "Звук", "Бренд", "Экспорт")

@OptIn(UnstableApi::class)
@Composable
fun EditorScreen(nav: Nav, clipId: Long) {
    val vm: EditorVm = viewModel(key = "editor-$clipId")
    LaunchedEffect(clipId) { vm.load(clipId) }
    val clip = vm.clip
    val project = vm.project
    if (clip == null || project == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    DisposableEffect(Unit) { onDispose { vm.flush() } }
    val context = LocalContext.current
    val settings = vm.settings
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var safeZones by rememberSaveable { mutableStateOf(true) }
    var dragTarget by rememberSaveable { mutableStateOf("Субтитры") }
    var position by rememberSaveable { mutableLongStateOf(clip.startMs) }
    var playing by remember { mutableStateOf(false) }
    var effectsFailed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val aspect = settings.export.aspectValue
    val (pw, ph) = aspect.size(540)
    val layoutRef = remember { AtomicReference<LayoutSettings>() }
    layoutRef.set(settings.layout)

    val player = remember(aspect, effectsFailed, project.sourceUri) {
        ExoPlayer.Builder(context).build().apply {
            if (!effectsFailed) setVideoEffects(listOf(LayoutEffect(pw, ph) { layoutRef.get() }))
            setSeekParameters(SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(Uri.parse(project.sourceUri)))
            seekTo(position)
            prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                if (!effectsFailed) effectsFailed = true else error = "Не удалось воспроизвести видео: ${e.errorCodeName}"
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, player) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) player.pause() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    val bounds = vm.bounds
    val rawPhrases = vm.rawPhrases()
    val phrases = remember(rawPhrases, settings.text) { rawPhrases.map { Subtitles.process(it, settings.text) } }
    val timeMap: TimeMap = remember(bounds, settings.audio.removeSilence, settings.audio.minSilenceMs, vm.levels, vm.words) {
        ClipPlanner.timeMap(settings, bounds, vm.levels, vm.words)
    }
    val mutes = remember(rawPhrases, settings.text) { Subtitles.muteIntervals(rawPhrases, settings.text) }
    val painter = remember(phrases, settings.subtitles, settings.subtitlesEnabled, settings.brand) {
        OverlayPainter(context, settings.subtitles, settings.subtitlesEnabled, settings.brand, phrases)
    }

    // Перерисовать кадр на паузе после изменения компоновки.
    LaunchedEffect(settings.layout) { if (!player.isPlaying) player.seekTo(player.currentPosition) }

    val latestMap by rememberUpdatedState(timeMap)
    val latestMutes by rememberUpdatedState(mutes)
    val volume by rememberUpdatedState(settings.audio.volume)
    // Покадровое обновление только во время воспроизведения.
    LaunchedEffect(player, playing) {
        while (playing) {
            withFrameMillis { }
            val now = player.currentPosition
            if (player.isPlaying) {
                val segs = latestMap.segments
                // Зацикливаем клип и пропускаем вырезаемые паузы — так виден результат.
                if (segs.isNotEmpty() && segs.none { now >= it.startMs - 80 && now < it.endMs }) {
                    player.seekTo(segs.firstOrNull { it.startMs > now }?.startMs ?: segs.first().startMs)
                }
                player.volume = if (latestMutes.any { now in it }) 0f else volume.coerceIn(0f, 1f)
                position = now
            }
        }
    }
    fun seek(ms: Long) { position = ms; player.seekTo(ms) }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад к проекту") }
            Text(clip.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().height(330.dp).background(Color.Black), contentAlignment = Alignment.Center) {
            val wide = maxWidth / maxHeight < aspect.w.toFloat() / aspect.h
            Box((if (wide) Modifier.fillMaxWidth() else Modifier.fillMaxHeight()).aspectRatio(aspect.w.toFloat() / aspect.h, !wide)) {
                AndroidView(
                    factory = { PlayerView(it).apply { useController = false } },
                    update = { it.player = player },
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(
                    Modifier.fillMaxSize()
                        .semantics { contentDescription = "Предпросмотр. Перетаскивайте, чтобы передвинуть: $dragTarget" }
                        .pointerInput(dragTarget) {
                            detectDragGestures { change, d ->
                                change.consume()
                                val dx = d.x / size.width
                                val dy = d.y / size.height
                                vm.update { s ->
                                    when (dragTarget) {
                                        "Субтитры" -> s.copy(subtitles = s.subtitles.copy(
                                            posX = (s.subtitles.posX + dx).coerceIn(0.05f, 0.95f), posY = (s.subtitles.posY + dy).coerceIn(0.05f, 0.95f)))
                                        "Кадр" -> s.copy(layout = s.layout.copy(
                                            offsetX = (s.layout.offsetX - dx).coerceIn(0f, 1f), offsetY = (s.layout.offsetY - dy).coerceIn(0f, 1f)))
                                        else -> s.copy(layout = s.layout.copy(
                                            pipX = (s.layout.pipX + dx).coerceIn(0f, 1f), pipY = (s.layout.pipY + dy).coerceIn(0f, 1f)))
                                    }
                                }
                            }
                        }
                ) {
                    val src = position
                    val out = timeMap.toOutput(src) ?: 0L
                    drawIntoCanvas { canvas ->
                        val native = canvas.nativeCanvas
                        native.save()
                        // Рисуем в координатах 540p, затем масштабируем под размер предпросмотра.
                        native.scale(size.width / pw, size.height / ph)
                        painter.draw(native, pw, ph, src, out)
                        native.restore()
                    }
                    if (safeZones && aspect.name == "VERTICAL") {
                        // Приблизительные зоны интерфейса TikTok и Shorts.
                        val c = Color(0x33FF4D8D)
                        drawRect(c, Offset.Zero, Size(size.width, size.height * 0.09f))
                        drawRect(c, Offset(0f, size.height * 0.78f), Size(size.width, size.height * 0.22f))
                        drawRect(c, Offset(size.width * 0.85f, size.height * 0.4f), Size(size.width * 0.15f, size.height * 0.38f))
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({
                if (player.isPlaying) player.pause() else {
                    if (position >= bounds.endMs - 100 || position < bounds.startMs) seek(bounds.startMs)
                    player.play()
                }
            }) { Icon(if (playing) AppIcons.Pause else Icons.Default.PlayArrow, if (playing) "Пауза" else "Смотреть") }
            Text("${formatTime((timeMap.toOutput(position) ?: 0))} / ${formatTime(timeMap.outputMs)}", Modifier.weight(1f))
            Chips(listOf("Субтитры", "Кадр", "Вебка"), dragTarget, { it }) { dragTarget = it }
        }
        if (effectsFailed) Hint("Предпросмотр компоновки недоступен на этом устройстве — показан исходный кадр. Экспорт использует настройки.", Modifier.padding(horizontal = 16.dp))
        ErrorText(error)
        PrimaryScrollableTabRow(tab, edgePadding = 8.dp) {
            Tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> TrimTab(vm, timeMap, position, ::seek)
                1 -> FrameTab(vm, position)
                2 -> SubtitleTab(vm, safeZones) { safeZones = it }
                3 -> TranscriptTab(vm, ::seek)
                4 -> SoundTab(vm, timeMap)
                5 -> BrandTab(vm, position)
                else -> ExportTab(vm, nav)
            }
        }
    }
}
