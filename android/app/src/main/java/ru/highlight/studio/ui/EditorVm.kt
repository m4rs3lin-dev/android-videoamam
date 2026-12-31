package ru.highlight.studio.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.ClipBounds
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.DraftText
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.SearchStyle
import ru.highlight.studio.core.SubtitleStyle
import ru.highlight.studio.core.Subtitles
import ru.highlight.studio.core.Word
import ru.highlight.studio.core.parseStyle
import ru.highlight.studio.core.toJson
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.data.PresetEntity
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import ru.highlight.studio.data.dao
import ru.highlight.studio.media.AudioDecoder
import ru.highlight.studio.media.ClipPlanner
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.media.VoskSession

/** Состояние редактора: переживает поворот экрана и сразу сохраняется в Room. */
class EditorVm(app: Application) : AndroidViewModel(app) {
    private val dao = app.dao
    var clip by mutableStateOf<ClipEntity?>(null)
        private set
    var project by mutableStateOf<ProjectEntity?>(null)
        private set
    var settings by mutableStateOf(ClipSettings())
        private set
    var words by mutableStateOf<List<Word>>(emptyList())
        private set
    var levels by mutableStateOf<List<Pair<Float, Float>>>(emptyList())
        private set
    var recognizing by mutableStateOf("")
        private set
    val presets = dao.presets()
    private var saveJob: Job? = null
    private var levelsJob: Job? = null

    val bounds: Bounds get() = clip?.let { Bounds(it.startMs, it.endMs) } ?: Bounds(0, 0)

    fun load(clipId: Long) {
        // Всегда перечитываем из базы: настройки могли измениться («применить ко всем»).
        viewModelScope.launch {
            if (saveJob?.isActive == true) { saveJob?.cancel(); persist() }
            val c = dao.clip(clipId) ?: return@launch
            val p = dao.project(c.projectId) ?: return@launch
            var s = ClipSettings.parse(c.settingsJson)
            if (s.description.isBlank()) {
                val style = runCatching { SearchStyle.valueOf(p.searchStyle) }.getOrDefault(SearchStyle.MIXED)
                s = s.copy(description = DraftText.description(c.title, p.channelName), hashtags = DraftText.hashtags(p.channelName, style))
            }
            words = withContext(Dispatchers.IO) { ProjectFiles.readWords(getApplication(), p.id) }
            settings = s
            project = p
            clip = c
            refreshLevels()
        }
    }

    fun update(change: (ClipSettings) -> ClipSettings) {
        val before = settings.audio.removeSilence
        settings = change(settings)
        if (!before && settings.audio.removeSilence) refreshLevels()
        scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(350)
            persist()
        }
    }

    private suspend fun persist() {
        val c = clip ?: return
        dao.updateClip(c.copy(settingsJson = settings.toJson()).also { clip = it })
    }

    /** Сохранить немедленно (уход с экрана, постановка в очередь). */
    fun flush(then: (suspend (ClipEntity) -> Unit)? = null) {
        saveJob?.cancel()
        viewModelScope.launch {
            withContext(NonCancellable) {
                persist()
                clip?.let { then?.invoke(it) }
            }
        }
    }

    fun confirmRights(then: () -> Unit) = viewModelScope.launch {
        val id = project?.id ?: return@launch
        val updated = dao.project(id)?.copy(rightsConfirmed = true) ?: return@launch
        dao.updateProject(updated)
        project = updated
        then()
    }

    fun setTitle(t: String) { clip = clip?.copy(title = t); scheduleSave() }

    fun setBounds(start: Long, end: Long) {
        val p = project ?: return
        val b = ClipBounds.clamp(start, end, p.durationMs)
        clip = clip?.copy(startMs = b.startMs, endMs = b.endMs)
        refreshLevels()
        scheduleSave()
    }

    fun snap() {
        val p = project ?: return
        val b = ClipBounds.extendToPause(ClipBounds.snapToWords(bounds, words, p.durationMs), words, p.durationMs)
        setBounds(b.startMs, b.endMs)
    }

    private fun refreshLevels() {
        if (!settings.audio.removeSilence) return
        val p = project ?: return
        val b = bounds
        levelsJob?.cancel()
        levelsJob = viewModelScope.launch {
            delay(300)
            levels = withContext(Dispatchers.Default) { runCatching { ClipPlanner.levels(getApplication(), p, b) }.getOrDefault(emptyList()) }
        }
    }

    // ---- Расшифровка ----
    fun rawPhrases(): List<Phrase> = ClipPlanner.rawPhrases(settings, words, bounds)

    fun setPhrases(list: List<Phrase>?) = update { it.copy(phrases = list?.sortedBy { p -> p.startMs }) }

    fun editPhrase(index: Int, change: (Phrase) -> Phrase) {
        val list = rawPhrases().toMutableList()
        if (index !in list.indices) return
        val p = change(list[index])
        // Тайминги слов пересчитываются под новый текст и границы.
        list[index] = p.copy(words = Subtitles.retime(p))
        update { it.copy(phrases = list) }
    }

    fun recognizeClip() {
        val p = project ?: return
        val b = bounds
        viewModelScope.launch {
            recognizing = "Распознаю речь клипа…"
            try {
                val found = withContext(Dispatchers.Default) {
                    val out = ArrayList<Word>()
                    VoskSession(getApplication(), p.language).use { v ->
                        AudioDecoder.decode(getApplication(), Uri.parse(p.sourceUri), b.startMs, b.endMs) { pcm, n, t ->
                            coroutineContext.ensureActive()
                            v.feed(pcm, n, t)?.let { out += it }
                            true
                        }
                        out += v.finish()
                    }
                    out
                }
                words = (words.filter { it.endMs <= b.startMs || it.startMs >= b.endMs } + found).sortedBy { it.startMs }
                setPhrases(null)
                recognizing = if (found.isEmpty()) "Речь в этом фрагменте не найдена." else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                recognizing = "Ошибка распознавания: ${e.message}"
            }
        }
    }

    fun modelInstalled() = project?.let { SpeechModels.installed(getApplication(), it.language) } == true

    // ---- Пресеты ----
    fun savePreset(name: String) = viewModelScope.launch { dao.savePreset(PresetEntity(name = name.trim(), styleJson = settings.subtitles.toJson())) }
    fun deletePreset(id: Long) = viewModelScope.launch { dao.deletePreset(id) }
    fun applyPreset(json: String) = update { it.copy(subtitles = parseStyle(json), subtitlesEnabled = true) }
    fun applyStyle(s: SubtitleStyle) = update { it.copy(subtitles = s.copy(keywords = it.subtitles.keywords), subtitlesEnabled = true) }

    fun saveAsDefault() = viewModelScope.launch {
        Prefs(getApplication()).setDefaultClip(templateSettings().toJson())
    }

    /** Оформление без данных конкретного клипа. */
    private fun templateSettings() = settings.copy(
        phrases = null, description = "", hashtags = "", cover = ru.highlight.studio.core.CoverSettings(),
        brand = settings.brand.copy(title = ""),
    )

    fun applyToAll(done: (Int) -> Unit) = viewModelScope.launch {
        val c = clip ?: return@launch
        val others = dao.clipList(c.projectId).filter { it.id != c.id }
        for (o in others) {
            val own = ClipSettings.parse(o.settingsJson)
            dao.updateClip(o.copy(settingsJson = templateSettings().copy(phrases = own.phrases, description = own.description,
                hashtags = own.hashtags, cover = own.cover, brand = settings.brand.copy(title = own.brand.title)).toJson()))
        }
        done(others.size)
    }
}
