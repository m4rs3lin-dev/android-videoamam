package ru.highlight.studio.media

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import ru.highlight.studio.core.LayoutMath
import ru.highlight.studio.core.LayoutSettings
import ru.highlight.studio.core.NRect

private const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vUv;
void main() {
  gl_Position = aFramePosition;
  vUv = aFramePosition.xy * 0.5 + 0.5;
}
"""

private const val FRAGMENT = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTex;
uniform vec4 uSrcA;
uniform vec4 uDstA;
uniform vec4 uSrcB;
uniform vec4 uDstB;
uniform vec4 uBg;
uniform vec2 uFlags;
varying vec2 vUv;

vec4 sampleSrc(vec2 s) { return texture2D(uTex, vec2(s.x, 1.0 - s.y)); }
bool inside(vec2 p, vec4 r) { return p.x >= r.x && p.x <= r.x + r.z && p.y >= r.y && p.y <= r.y + r.w; }

void main() {
  vec2 p = vec2(vUv.x, 1.0 - vUv.y);
  vec4 color = vec4(0.0, 0.0, 0.0, 1.0);
  if (uFlags.x > 0.5) {
    vec3 sum = vec3(0.0);
    vec2 base = uBg.xy + p * uBg.zw;
    for (int i = -3; i <= 3; i++) {
      for (int j = -3; j <= 3; j++) {
        vec2 s = base + vec2(float(i), float(j)) * 0.008 * uBg.zw;
        sum += sampleSrc(clamp(s, 0.0, 1.0)).rgb;
      }
    }
    color.rgb = sum / 49.0 * 0.55;
  }
  if (inside(p, uDstA)) color = sampleSrc(uSrcA.xy + (p - uDstA.xy) / uDstA.zw * uSrcA.zw);
  if (uFlags.y > 0.5 && inside(p, uDstB)) color = sampleSrc(uSrcB.xy + (p - uDstB.xy) / uDstB.zw * uSrcB.zw);
  gl_FragColor = vec4(color.rgb, 1.0);
}
"""

/**
 * Один GL-проход: кадрирование 9:16/16:9/1:1, размытый фон, вебка сверху или поверх игры.
 * settings читается на каждом кадре, поэтому предпросмотр обновляется без пересоздания плеера.
 */
@OptIn(UnstableApi::class)
class LayoutEffect(private val outW: Int, private val outH: Int, private val settings: () -> LayoutSettings) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(useHdr)

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val program: GlProgram
        private var inW = 1
        private var inH = 1

        init {
            try {
                program = GlProgram(VERTEX, FRAGMENT)
                program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            inW = inputWidth
            inH = inputHeight
            return Size(outW, outH)
        }

        private fun NRect.array() = floatArrayOf(x, y, w, h)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                val plan = LayoutMath.plan(settings(), inW, inH, outW, outH)
                program.use()
                program.setSamplerTexIdUniform("uTex", inputTexId, 0)
                program.setFloatsUniform("uSrcA", plan.main.src.array())
                program.setFloatsUniform("uDstA", plan.main.dst.array())
                val o = plan.overlay
                program.setFloatsUniform("uSrcB", o?.src?.array() ?: floatArrayOf(0f, 0f, 1f, 1f))
                program.setFloatsUniform("uDstB", o?.dst?.array() ?: floatArrayOf(2f, 2f, 0.001f, 0.001f))
                program.setFloatsUniform("uBg", LayoutMath.cover(NRect(0f, 0f, 1f, 1f), inW, inH, outW.toFloat() / outH, 0.5f, 0.5f).array())
                program.setFloatsUniform("uFlags", floatArrayOf(if (plan.blurBackground) 1f else 0f, if (o != null) 1f else 0f))
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                program.delete()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }
}
