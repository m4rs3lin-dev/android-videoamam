package ru.highlight.studio.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

/** Распознанное слово. Время — в миллисекундах исходного видео. */
@Serializable
data class Word(val text: String, val startMs: Long, val endMs: Long, val conf: Float = 1f)

/** Фраза субтитров, редактируемая пользователем. */
@Serializable
data class Phrase(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<Word> = emptyList(),
    val speaker: String = "",
)

enum class SearchStyle(val title: String) {
    MIXED("Смешанный"),
    FUNNY("Смешные моменты"),
    REACTIONS("Яркие реакции"),
    DRAMA("Напряжённые"),
    GAMING("Игровые хайлайты"),
    EXPLAIN("Полезные объяснения"),
    DYNAMIC("Самые динамичные"),
}

enum class Aspect(val title: String, val w: Int, val h: Int) {
    VERTICAL("9:16", 9, 16), LANDSCAPE("16:9", 16, 9), SQUARE("1:1", 1, 1);

    /** shortSide — меньшая сторона кадра (1080, 720, 540). Размеры чётные. */
    fun size(shortSide: Int): Pair<Int, Int> = when (this) {
        VERTICAL -> shortSide to shortSide * 16 / 9
        LANDSCAPE -> shortSide * 16 / 9 to shortSide
        SQUARE -> shortSide to shortSide
    }.let { (a, b) -> (a / 2 * 2) to (b / 2 * 2) }
}

enum class LayoutMode(val title: String) {
    FILL("Кадрировать"),
    FIT_BLUR("Всё видео + размытый фон"),
    FIT("Всё видео целиком"),
    SPLIT("Вебка сверху, игра снизу"),
    PIP("Вебка поверх игры"),
}

/** Прямоугольник в долях (0..1) от кадра, начало координат — левый верхний угол. */
@Serializable
data class NRect(val x: Float, val y: Float, val w: Float, val h: Float)

@Serializable
data class LayoutSettings(
    val mode: String = LayoutMode.FILL.name,
    val offsetX: Float = 0.5f,
    val offsetY: Float = 0.5f,
    val zoom: Float = 1f,
    val webcam: NRect = NRect(0.72f, 0.02f, 0.26f, 0.3f),
    val splitRatio: Float = 0.36f,
    val pipX: Float = 0.5f,
    val pipY: Float = 0.16f,
    val pipWidth: Float = 0.5f,
) {
    val layoutMode: LayoutMode get() = runCatching { LayoutMode.valueOf(mode) }.getOrDefault(LayoutMode.FILL)
}

@Serializable
data class SubtitleStyle(
    val font: String = "montserrat",
    val sizePct: Float = 6.5f,
    val weight: Int = 800,
    val italic: Boolean = false,
    val uppercase: Boolean = false,
    val letterSpacing: Float = 0f,
    val textColor: Long = 0xFFFFFFFF,
    val activeColor: Long = 0xFFFFE14D,
    val keywordColor: Long = 0xFF4DFFB0,
    val outlineColor: Long = 0xFF000000,
    val outlineWidth: Float = 0.12f,
    val shadowColor: Long = 0xFF000000,
    val shadowStrength: Float = 0.1f,
    val shadowAngle: Float = 90f,
    val bgColor: Long = 0xFF000000,
    val bgAlpha: Float = 0f,
    val bgCorner: Float = 0.3f,
    val bgPadding: Float = 0.3f,
    val posX: Float = 0.5f,
    val posY: Float = 0.68f,
    val sideMargin: Float = 0.08f,
    val maxLines: Int = 2,
    val maxChars: Int = 20,
    val wordByWord: Boolean = false,
    val karaoke: Boolean = true,
    val animation: String = SubAnimation.SCALE.name,
    val keywords: String = "",
    val showSpeakers: Boolean = false,
)

enum class SubAnimation(val title: String) {
    NONE("Без анимации"), FADE("Плавно"), SCALE("Увеличение"), FLY("Вылет"), GLOW("Подсветка")
}

val Fonts = linkedMapOf(
    "montserrat" to "Montserrat",
    "rubik" to "Rubik",
    "oswald" to "Oswald",
    "russo_one" to "Russo One",
    "pt_serif" to "PT Serif",
    "comfortaa" to "Comfortaa",
    "pacifico" to "Pacifico",
)

val BuiltInPresets: List<Pair<String, SubtitleStyle>> = listOf(
    "Игровой" to SubtitleStyle(font = "russo_one", sizePct = 6.8f, uppercase = true, activeColor = 0xFF39FF88,
        outlineWidth = 0.16f, animation = SubAnimation.SCALE.name),
    "Яркий" to SubtitleStyle(font = "montserrat", weight = 900, sizePct = 7f, uppercase = true, activeColor = 0xFFFF3D81,
        keywordColor = 0xFF33E1FF, outlineWidth = 0.18f, animation = SubAnimation.FLY.name),
    "Кино" to SubtitleStyle(font = "pt_serif", weight = 400, italic = true, sizePct = 4.8f, textColor = 0xFFF5E9C8,
        activeColor = 0xFFFFFFFF, outlineWidth = 0.04f, shadowStrength = 0.14f, karaoke = false, maxChars = 34,
        posY = 0.78f, animation = SubAnimation.FADE.name),
    "Минималистичный" to SubtitleStyle(font = "rubik", weight = 500, sizePct = 4.8f, outlineWidth = 0f,
        shadowStrength = 0f, bgAlpha = 0.6f, karaoke = false, maxChars = 30, animation = SubAnimation.FADE.name),
    "Мемный" to SubtitleStyle(font = "oswald", weight = 700, sizePct = 8.5f, uppercase = true, outlineWidth = 0.22f,
        activeColor = 0xFFFFFFFF, karaoke = false, posY = 0.2f, animation = SubAnimation.NONE.name),
)

@Serializable
data class AudioSettings(
    val volume: Float = 1f,
    val normalize: Boolean = true,
    val fadeInMs: Long = 150,
    val fadeOutMs: Long = 500,
    val removeSilence: Boolean = false,
    val minSilenceMs: Long = 900,
    val musicUri: String = "",
    val musicName: String = "",
    val musicVolume: Float = 0.15f,
)

enum class CensorMode(val title: String) {
    OFF("Выключена"), REPLACE("Заменить ***"), HIDE("Скрыть слово"), MUTE("Заглушить звук")
}

@Serializable
data class TextSettings(
    val censorMode: String = CensorMode.OFF.name,
    val censorWords: String = "",
    /** Строки вида «ошибка=правильно». */
    val dictionary: String = "",
) {
    val mode: CensorMode get() = runCatching { CensorMode.valueOf(censorMode) }.getOrDefault(CensorMode.OFF)
}

@Serializable
data class BrandSettings(
    val title: String = "",
    val titleSeconds: Float = 3f,
    val watermark: String = "",
    val logoUri: String = "",
    val corner: Int = 1,
    val opacity: Float = 0.8f,
)

@Serializable
data class CoverSettings(val frameMs: Long = -1, val imageUri: String = "", val text: String = "")

@Serializable
data class ExportSettings(
    val aspect: String = Aspect.VERTICAL.name,
    val shortSide: Int = 1080,
    /** 0 — как в исходнике. */
    val fps: Int = 0,
    val burnSubtitles: Boolean = true,
    val exportSrt: Boolean = true,
) {
    val aspectValue: Aspect get() = runCatching { Aspect.valueOf(aspect) }.getOrDefault(Aspect.VERTICAL)
}

@Serializable
data class ClipSettings(
    val layout: LayoutSettings = LayoutSettings(),
    val subtitles: SubtitleStyle = SubtitleStyle(),
    val subtitlesEnabled: Boolean = true,
    val audio: AudioSettings = AudioSettings(),
    val text: TextSettings = TextSettings(),
    val brand: BrandSettings = BrandSettings(),
    val cover: CoverSettings = CoverSettings(),
    val export: ExportSettings = ExportSettings(),
    /** null — фразы берутся из распознавания; иначе отредактированные пользователем. */
    val phrases: List<Phrase>? = null,
    val description: String = "",
    val hashtags: String = "",
) {
    fun toJson(): String = AppJson.encodeToString(serializer(), this)

    companion object {
        fun parse(json: String?): ClipSettings =
            if (json.isNullOrBlank()) ClipSettings()
            else runCatching { AppJson.decodeFromString(serializer(), json) }.getOrDefault(ClipSettings())
    }
}

fun SubtitleStyle.toJson(): String = AppJson.encodeToString(SubtitleStyle.serializer(), this)
fun parseStyle(json: String): SubtitleStyle =
    runCatching { AppJson.decodeFromString(SubtitleStyle.serializer(), json) }.getOrDefault(SubtitleStyle())

fun formatTime(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
