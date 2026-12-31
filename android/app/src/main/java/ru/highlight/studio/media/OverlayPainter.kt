package ru.highlight.studio.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.core.content.res.ResourcesCompat
import ru.highlight.studio.R
import ru.highlight.studio.core.BrandSettings
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.SubAnimation
import ru.highlight.studio.core.SubtitleStyle
import ru.highlight.studio.core.Subtitles
import kotlin.math.cos
import kotlin.math.sin

object FontLoader {
    private val cache = HashMap<String, Typeface>()

    fun typeface(c: Context, font: String, weight: Int, italic: Boolean): Typeface = synchronized(cache) {
        val res = when (font) {
            "rubik" -> R.font.rubik
            "oswald" -> R.font.oswald
            "russo_one" -> R.font.russo_one
            "pt_serif" -> if (weight >= 600) R.font.pt_serif_bold else R.font.pt_serif
            "comfortaa" -> R.font.comfortaa
            "pacifico" -> R.font.pacifico
            else -> if (italic) R.font.montserrat_italic else R.font.montserrat
        }
        cache.getOrPut("$res") { runCatching { ResourcesCompat.getFont(c, res) }.getOrNull() ?: Typeface.DEFAULT_BOLD }
    }

    fun apply(c: Context, p: Paint, s: SubtitleStyle) {
        p.typeface = typeface(c, s.font, s.weight, s.italic)
        if (s.font in listOf("montserrat", "rubik", "oswald", "comfortaa")) p.fontVariationSettings = "'wght' ${s.weight}"
        // У Montserrat есть настоящий курсив, остальные шрифты наклоняются синтетически.
        p.textSkewX = if (s.italic && s.font != "montserrat") -0.22f else 0f
        p.letterSpacing = s.letterSpacing
    }
}

/**
 * Рисует субтитры, заголовок и водяной знак. Используется и в предпросмотре, и при рендере,
 * поэтому результат совпадает.
 */
class OverlayPainter(
    private val context: Context,
    private val style: SubtitleStyle,
    private val subtitlesEnabled: Boolean,
    private val brand: BrandSettings,
    phrases: List<Phrase>,
) {
    private val phrases = phrases.sortedBy { it.startMs }
    private val keywords = Subtitles.wordList(style.keywords)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val logo: Bitmap? = if (brand.logoUri.isBlank()) null else runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(Uri.parse(brand.logoUri))?.use { BitmapFactory.decodeStream(it, null, opts) }
        opts.inSampleSize = maxOf(1, maxOf(opts.outWidth, opts.outHeight) / 512)
        opts.inJustDecodeBounds = false
        context.contentResolver.openInputStream(Uri.parse(brand.logoUri))?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()

    private fun phraseAt(t: Long): Phrase? = phrases.lastOrNull { t >= it.startMs && t <= it.endMs + 250 && it.text.isNotBlank() }

    private data class Frame(val phrase: Phrase?, val active: Int, val anim: Float, val title: Boolean)

    private fun frame(srcMs: Long, outMs: Long): Frame {
        val p = if (subtitlesEnabled) phraseAt(srcMs) else null
        var active = -1
        var anim = 1f
        if (p != null) {
            active = p.words.indexOfLast { srcMs >= it.startMs }.coerceAtLeast(0)
            val from = if (style.wordByWord) p.words.getOrNull(active)?.startMs ?: p.startMs else p.startMs
            anim = if (style.animation == SubAnimation.NONE.name) 1f else ((srcMs - from) / 180f).coerceIn(0f, 1f)
        }
        return Frame(p, if (style.karaoke || style.wordByWord) active else -1, (anim * 10).toInt() / 10f,
            brand.title.isNotBlank() && outMs < brand.titleSeconds * 1000)
    }

    /** Меняется только когда меняется картинка — позволяет не перерисовывать каждый кадр. */
    fun key(srcMs: Long, outMs: Long): Int = frame(srcMs, outMs).let {
        var k = it.phrase?.let { p -> System.identityHashCode(p) } ?: 0
        k = 31 * k + it.active
        k = 31 * k + (it.anim * 10).toInt()
        31 * k + if (it.title) 1 else 0
    }

    /** Возвращает область субтитров (для перетаскивания в редакторе). */
    fun draw(canvas: Canvas, w: Int, h: Int, srcMs: Long, outMs: Long): RectF? {
        val f = frame(srcMs, outMs)
        drawWatermark(canvas, w, h)
        if (f.title) drawTitle(canvas, w, h)
        val p = f.phrase ?: return null
        return drawSubtitle(canvas, w, h, p, f.active, f.anim)
    }

    private fun drawSubtitle(canvas: Canvas, w: Int, h: Int, p: Phrase, active: Int, anim: Float): RectF? {
        val s = style
        val words = p.words.ifEmpty { return null }
        val shown = if (s.wordByWord) listOf(words[active.coerceIn(0, words.lastIndex)]) else words
        val activeInShown = if (s.wordByWord) 0 else active
        val tokens = shown.map { if (s.uppercase) it.text.uppercase() else it.text }
        FontLoader.apply(context, paint, s)
        var size = minOf(w, h) * s.sizePct / 100f
        paint.textSize = size
        val lines = Subtitles.wrap(tokens, s.maxChars, s.maxLines)
        val maxWidth = w * (1 - 2 * s.sideMargin.coerceIn(0f, 0.3f))
        fun lineWidth(r: IntRange) = paint.measureText(r.joinToString(" ") { tokens[it] })
        val widest = lines.maxOf { lineWidth(it) }
        if (widest > maxWidth) { size *= maxWidth / widest; paint.textSize = size }

        val lineH = size * 1.22f
        val speaker = if (s.showSpeakers) p.speaker else ""
        val blockH = lineH * lines.size + if (speaker.isNotBlank()) size * 0.8f else 0f
        val blockW = lines.maxOf { lineWidth(it) }
        val cx = (w * s.posX).coerceIn(blockW / 2, maxOf(blockW / 2, w - blockW / 2))
        val cy = (h * s.posY).coerceIn(blockH / 2, maxOf(blockH / 2, h - blockH / 2))
        val top = cy - blockH / 2
        val pad = size * s.bgPadding
        val bounds = RectF(cx - blockW / 2 - pad, top - pad / 2, cx + blockW / 2 + pad, top + blockH + pad / 2)

        val anim2 = SubAnimation.entries.firstOrNull { it.name == s.animation } ?: SubAnimation.NONE
        val alpha = if (anim2 == SubAnimation.FADE || anim2 == SubAnimation.FLY) anim else 1f
        canvas.save()
        if (anim2 == SubAnimation.SCALE) canvas.scale(0.7f + 0.3f * anim, 0.7f + 0.3f * anim, cx, cy)
        if (anim2 == SubAnimation.FLY) canvas.translate(0f, (1 - anim) * size)

        if (s.bgAlpha > 0f) {
            paint.clearShadowLayer()
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(s.bgColor, s.bgAlpha * alpha)
            canvas.drawRoundRect(bounds, size * s.bgCorner, size * s.bgCorner, paint)
        }

        var y = top
        if (speaker.isNotBlank()) {
            paint.textSize = size * 0.55f
            drawText(canvas, speaker, cx - paint.measureText(speaker) / 2, y + size * 0.55f, s.activeColor, size * 0.55f, alpha, 0f)
            paint.textSize = size
            y += size * 0.8f
        }
        val space = paint.measureText(" ")
        for (line in lines) {
            var x = cx - lineWidth(line) / 2
            val base = y + size
            for (i in line) {
                val t = tokens[i]
                val isActive = s.karaoke && i == activeInShown
                val color = when {
                    isActive -> s.activeColor
                    Subtitles.matches(t, keywords) -> s.keywordColor
                    else -> s.textColor
                }
                val glow = if (anim2 == SubAnimation.GLOW && (isActive || !s.karaoke)) size * 0.35f * anim else 0f
                drawText(canvas, t, x, base, color, size, alpha, glow)
                x += paint.measureText(t) + space
            }
            y += lineH
        }
        canvas.restore()
        return bounds
    }

    private fun drawText(c: Canvas, t: String, x: Float, y: Float, color: Long, size: Float, alpha: Float, glow: Float) {
        val s = style
        val rad = Math.toRadians(s.shadowAngle.toDouble())
        val dist = size * s.shadowStrength
        if (s.outlineWidth > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = size * s.outlineWidth
            paint.color = withAlpha(s.outlineColor, alpha)
            if (dist > 0) paint.setShadowLayer(dist * 0.6f, (cos(rad) * dist).toFloat(), (sin(rad) * dist).toFloat(), withAlpha(s.shadowColor, alpha * 0.8f))
            c.drawText(t, x, y, paint)
            paint.clearShadowLayer()
        }
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(color, alpha)
        if (glow > 0) paint.setShadowLayer(glow, 0f, 0f, withAlpha(color, alpha))
        else if (s.outlineWidth <= 0f && dist > 0) paint.setShadowLayer(dist * 0.6f, (cos(rad) * dist).toFloat(), (sin(rad) * dist).toFloat(), withAlpha(s.shadowColor, alpha * 0.8f))
        c.drawText(t, x, y, paint)
        paint.clearShadowLayer()
    }

    private fun drawTitle(canvas: Canvas, w: Int, h: Int) = drawBanner(context, canvas, w, h, brand.title, 0.14f, 0.065f)

    private fun drawWatermark(canvas: Canvas, w: Int, h: Int) {
        if (brand.watermark.isBlank() && logo == null) return
        val unit = minOf(w, h)
        val m = unit * 0.04f
        val right = brand.corner == 1 || brand.corner == 3
        val bottom = brand.corner >= 2
        var y = if (bottom) h - m else m
        val alpha = (brand.opacity * 255).toInt().coerceIn(0, 255)
        logo?.let {
            val lw = unit * 0.14f
            val lh = lw * it.height / it.width
            val x = if (right) w - m - lw else m
            val top = if (bottom) y - lh else y
            paint.alpha = alpha
            canvas.drawBitmap(it, null, RectF(x, top, x + lw, top + lh), paint)
            y = if (bottom) top - m / 3 else top + lh + m / 3
        }
        if (brand.watermark.isNotBlank()) {
            paint.typeface = FontLoader.typeface(context, "montserrat", 700, false)
            paint.fontVariationSettings = "'wght' 700"
            paint.textSkewX = 0f
            paint.letterSpacing = 0f
            paint.textSize = unit * 0.032f
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(0xFFFFFFFF, brand.opacity)
            paint.setShadowLayer(unit * 0.006f, 0f, 2f, withAlpha(0xFF000000, brand.opacity))
            val x = if (right) w - m - paint.measureText(brand.watermark) else m
            canvas.drawText(brand.watermark, x, if (bottom) y else y + paint.textSize, paint)
            paint.clearShadowLayer()
        }
    }

    companion object {
        fun withAlpha(color: Long, alpha: Float): Int {
            val a = ((color shr 24 and 255) * alpha.coerceIn(0f, 1f)).toInt()
            return ((a shl 24) or (color and 0xFFFFFF).toInt())
        }

        /** Заголовок клипа / текст обложки: крупный текст на плашке, до трёх строк. */
        fun drawBanner(context: Context, canvas: Canvas, w: Int, h: Int, text: String, centerY: Float, sizeK: Float) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.typeface = FontLoader.typeface(context, "montserrat", 900, false)
            p.fontVariationSettings = "'wght' 900"
            p.textSize = minOf(w, h) * sizeK
            val lines = ArrayList<String>()
            var cur = ""
            for (word in text.split(' ').filter { it.isNotBlank() }) {
                val next = if (cur.isEmpty()) word else "$cur $word"
                if (p.measureText(next) > w * 0.82f && cur.isNotEmpty()) { lines.add(cur); cur = word } else cur = next
            }
            if (cur.isNotEmpty()) lines.add(cur)
            val shown = lines.take(3)
            val lh = p.textSize * 1.35f
            var y = h * centerY - lh * shown.size / 2
            for (line in shown) {
                val tw = minOf(p.measureText(line), w * 0.92f)
                p.textScaleX = 1f
                if (p.measureText(line) > w * 0.9f) p.textScaleX = w * 0.9f / p.measureText(line)
                p.color = 0xF0FFFFFF.toInt()
                canvas.drawRoundRect(RectF(w / 2f - tw / 2 - p.textSize * 0.35f, y, w / 2f + tw / 2 + p.textSize * 0.35f, y + lh * 0.96f), p.textSize * 0.25f, p.textSize * 0.25f, p)
                p.color = 0xFF111118.toInt()
                canvas.drawText(line, w / 2f - p.measureText(line) / 2, y + p.textSize * 1.02f, p)
                y += lh
            }
        }
    }
}
