package ru.highlight.studio.core

/** Слой кадра: область исходника -> область результата (доли, начало слева сверху). */
data class Layer(val src: NRect, val dst: NRect)

data class LayoutPlan(val blurBackground: Boolean, val main: Layer, val overlay: Layer? = null)

object LayoutMath {
    /** Вырезает из region (доли исходника) прямоугольник с пропорцией targetAspect. */
    fun cover(region: NRect, srcW: Int, srcH: Int, targetAspect: Float, offX: Float, offY: Float, zoom: Float = 1f): NRect {
        val rw = region.w * srcW
        val rh = region.h * srcH
        var w = rw
        var h = rw / targetAspect
        if (h > rh) { h = rh; w = rh * targetAspect }
        w /= zoom.coerceAtLeast(1f)
        h /= zoom.coerceAtLeast(1f)
        val x = region.x * srcW + (rw - w) * offX.coerceIn(0f, 1f)
        val y = region.y * srcH + (rh - h) * offY.coerceIn(0f, 1f)
        return NRect(x / srcW, y / srcH, w / srcW, h / srcH)
    }

    /** Прямоугольник, в который целиком помещается кадр srcAspect. */
    fun contain(srcAspect: Float, outAspect: Float): NRect =
        if (srcAspect > outAspect) {
            val h = outAspect / srcAspect
            NRect(0f, (1 - h) / 2, 1f, h)
        } else {
            val w = srcAspect / outAspect
            NRect((1 - w) / 2, 0f, w, 1f)
        }

    fun plan(s: LayoutSettings, srcW: Int, srcH: Int, outW: Int, outH: Int): LayoutPlan {
        val sw = srcW.coerceAtLeast(1)
        val sh = srcH.coerceAtLeast(1)
        val out = outW.toFloat() / outH
        val full = NRect(0f, 0f, 1f, 1f)
        val cam = safe(s.webcam)
        return when (s.layoutMode) {
            LayoutMode.FILL -> LayoutPlan(false, Layer(cover(full, sw, sh, out, s.offsetX, s.offsetY, s.zoom), full))
            LayoutMode.FIT -> LayoutPlan(false, Layer(full, contain(sw.toFloat() / sh, out)))
            LayoutMode.FIT_BLUR -> LayoutPlan(true, Layer(full, contain(sw.toFloat() / sh, out)))
            LayoutMode.SPLIT -> {
                val r = s.splitRatio.coerceIn(0.2f, 0.6f)
                val top = NRect(0f, 0f, 1f, r)
                val bottom = NRect(0f, r, 1f, 1 - r)
                LayoutPlan(
                    false,
                    Layer(cover(full, sw, sh, out / (1 - r), s.offsetX, s.offsetY, s.zoom), bottom),
                    Layer(cover(cam, sw, sh, out / r, 0.5f, 0.5f), top),
                )
            }
            LayoutMode.PIP -> {
                val w = s.pipWidth.coerceIn(0.2f, 0.9f)
                val camAspect = (cam.w * sw) / (cam.h * sh)
                val h = (w * out / camAspect).coerceAtMost(0.6f)
                val x = (s.pipX - w / 2).coerceIn(0f, 1 - w)
                val y = (s.pipY - h / 2).coerceIn(0f, 1 - h)
                LayoutPlan(
                    false,
                    Layer(cover(full, sw, sh, out, s.offsetX, s.offsetY, s.zoom), full),
                    Layer(cover(cam, sw, sh, w * out / h, 0.5f, 0.5f), NRect(x, y, w, h)),
                )
            }
        }
    }

    fun safe(r: NRect): NRect {
        val w = r.w.coerceIn(0.05f, 1f)
        val h = r.h.coerceIn(0.05f, 1f)
        return NRect(r.x.coerceIn(0f, 1 - w), r.y.coerceIn(0f, 1 - h), w, h)
    }
}
