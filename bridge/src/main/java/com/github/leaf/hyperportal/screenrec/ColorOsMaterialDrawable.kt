// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.min

/**
 * ColorOS 17 liquid-glass button/pill surface derived from `dexsql` inspection of
 * `小布识屏-17.8.2(1708002).apk` (`COUIShadowEdgeDrawable` / `ShadowEdgeShader`):
 * - Uses frosted base fills (`#E8F0F3F8` light / `#D6343842` dark) so pure-white directional
 *   specular edges and top inner sheen visibly pop without a flat grey border ring.
 * - API 33+ hardware-accelerated canvas draws a static AGSL `RuntimeShader` with wider
 *   specular rim + soft top inner highlight + whisper-fine refractive hairline.
 * - Sets `outline.setAlpha(1.0f)` in [getOutline] so RenderThread casts full-strength shadows
 *   even for translucent fills.
 * - Intentionally ripple-free per ColorOS 17 button interaction design.
 */
class ColorOsMaterialDrawable(
    private val density: Float,
    private val isNight: Boolean,
    private val isOval: Boolean = false,
    private val cornerRadiusPx: Float = 0f,
    private val fillColor: Int = if (isNight) DEFAULT_DARK_FILL else DEFAULT_LIGHT_FILL,
) : Drawable() {

    private val rectF = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fillColor
    }
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).coerceAtLeast(1.5f)
    }
    private var alphaValue = 255

    private var runtimeShader: Any? = null
    private var lastW = -1
    private var lastH = -1
    private var lastLeft = 0
    private var lastTop = 0

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rectF.set(bounds)
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return

        val radius = resolveRadius(w.toFloat(), h.toFloat())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            updateRuntimeShader(bounds.left.toFloat(), bounds.top.toFloat(), w.toFloat(), h.toFloat(), radius)
        }
        updateFallbackStroke(bounds, w.toFloat(), h.toFloat())
        lastW = w
        lastH = h
        lastLeft = bounds.left
        lastTop = bounds.top
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun updateRuntimeShader(left: Float, top: Float, w: Float, h: Float, radius: Float) {
        val shader = (runtimeShader as? RuntimeShader) ?: run {
            try {
                RuntimeShader(SHADOW_EDGE_AGSL).also { runtimeShader = it }
            } catch (_: Throwable) {
                runtimeShader = null
                return
            }
        }
        val scale = (density / 3.0f).coerceAtLeast(0.5f)
        shader.setFloatUniform("u_origin", left, top)
        shader.setFloatUniform("u_resolution", w, h)
        shader.setFloatUniform("u_corner", radius)

        // Subtle top-glass inner luminous sheen (SHADOW_STYLE_LIGHT_0 / DARK_0)
        shader.setFloatUniform("u_fadeColor", 1.0f, 1.0f, 1.0f)
        shader.setFloatUniform("u_fadeAlpha", if (isNight) 0.18f else 0.38f, 0.0f, 0.0f)
        shader.setFloatUniform("u_fadeOffset", 0.0f, 8.0f * density)
        shader.setFloatUniform("u_fadeScale", 1.30f, 1.15f)
        shader.setFloatUniform("u_fadeIn", min(w, h) * 0.65f)
        shader.setFloatUniform("u_fadeInPara1", 4.0f)
        shader.setFloatUniform("u_fadeInPara2", 0.90f)

        // Wider, higher-contrast directional pure-white specular rim (EDGE_STYLE_LIGHT_0 / DARK_0)
        shader.setFloatUniform("u_edgeColor", 1.0f, 1.0f, 1.0f)
        if (isNight) {
            shader.setFloatUniform("u_edgeNear", 0.4f * scale, 4.8f * scale)
            shader.setFloatUniform("u_edgeFar", 0.4f * scale, 3.4f * scale)
            shader.setFloatUniform("u_edgeAlpha", 0.55f, 0.72f)
        } else {
            shader.setFloatUniform("u_edgeNear", 0.4f * scale, 5.2f * scale)
            shader.setFloatUniform("u_edgeFar", 0.4f * scale, 3.6f * scale)
            shader.setFloatUniform("u_edgeAlpha", 0.95f, 1.0f)
        }
        shader.setFloatUniform("u_edgeFade", 0.20f, 0.40f, 0.15f, 0.35f)
        shader.setFloatUniform("u_edgeAngle", 0.0f)
        shader.setFloatUniform("u_edgePara1", 2.4f)
        shader.setFloatUniform("u_edgePara2", 0.72f)

        // Whisper-fine refractive hairline along non-specular perimeter segments
        shader.setFloatUniform("u_hairline", scale, if (isNight) 0.28f else 0.09f)
        shaderPaint.shader = shader
    }

    private fun updateFallbackStroke(bounds: Rect, w: Float, h: Float) {
        val startColor = if (isNight) Color.argb(148, 255, 255, 255) else Color.argb(245, 255, 255, 255)
        val midColor = if (isNight) Color.argb(46, 255, 255, 255) else Color.argb(120, 255, 255, 255)
        val endColor = if (isNight) Color.argb(96, 255, 255, 255) else Color.argb(215, 255, 255, 255)
        fallbackStrokePaint.shader = LinearGradient(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.left + w,
            bounds.top + h,
            intArrayOf(startColor, midColor, endColor),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) return

        val radius = resolveRadius(w.toFloat(), h.toFloat())
        rectF.set(b)
        fillPaint.color = fillColor
        fillPaint.alpha = (Color.alpha(fillColor) * alphaValue) / 255

        if (isOval && w == h) {
            canvas.drawOval(rectF, fillPaint)
        } else {
            canvas.drawRoundRect(rectF, radius, radius, fillPaint)
        }

        val shader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (lastW != w || lastH != h || lastLeft != b.left || lastTop != b.top) {
                updateRuntimeShader(b.left.toFloat(), b.top.toFloat(), w.toFloat(), h.toFloat(), radius)
                lastW = w
                lastH = h
                lastLeft = b.left
                lastTop = b.top
            }
            runtimeShader as? RuntimeShader
        } else {
            null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null && canvas.isHardwareAccelerated) {
            shaderPaint.alpha = alphaValue
            canvas.drawRect(rectF, shaderPaint)
        } else {
            val inset = fallbackStrokePaint.strokeWidth * 0.5f
            rectF.inset(inset, inset)
            fallbackStrokePaint.alpha = alphaValue
            if (isOval && w == h) {
                canvas.drawOval(rectF, fallbackStrokePaint)
            } else {
                val innerR = (radius - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(rectF, innerR, innerR, fallbackStrokePaint)
            }
        }
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) {
            outline.setEmpty()
            return
        }
        val radius = resolveRadius(w.toFloat(), h.toFloat())
        if (isOval && w == h) {
            outline.setOval(b)
        } else {
            outline.setRoundRect(b, radius)
        }
        // Force full-strength RenderThread shadow casting even though fillColor is translucent.
        outline.alpha = 1.0f
    }

    override fun setAlpha(alpha: Int) {
        if (alphaValue != alpha) {
            alphaValue = alpha.coerceIn(0, 255)
            invalidateSelf()
        }
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        shaderPaint.colorFilter = colorFilter
        fallbackStrokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun resolveRadius(w: Float, h: Float): Float {
        val maxR = min(w, h) * 0.5f
        return if (isOval) maxR else cornerRadiusPx.coerceIn(0f, maxR)
    }

    companion object {
        // Frosted alabaster (light) & smoked glass (dark) for crisp white specular contrast.
        val DEFAULT_LIGHT_FILL: Int = Color.argb(232, 240, 243, 248) // #E8F0F3F8
        val DEFAULT_DARK_FILL: Int = Color.argb(214, 52, 56, 66) // #D6343842

        // Static AGSL port of ColorOS 17 `com.coui.appcompat.shadowedge.ShadowEdgeShader`.
        // No time uniform is needed (pure view-space SDF geometry).
        private const val SHADOW_EDGE_AGSL = """
            uniform float2 u_origin;
            uniform float2 u_resolution;
            uniform float u_corner;

            uniform float3 u_fadeColor;
            uniform float3 u_fadeAlpha;
            uniform float2 u_fadeOffset;
            uniform float2 u_fadeScale;
            uniform float u_fadeIn;
            uniform float u_fadeInPara1;
            uniform float u_fadeInPara2;

            uniform float3 u_edgeColor;
            uniform float2 u_edgeNear;
            uniform float2 u_edgeFar;
            uniform float2 u_edgeAlpha;
            uniform float4 u_edgeFade;
            uniform float u_edgeAngle;
            uniform float u_edgePara1;
            uniform float u_edgePara2;
            uniform float2 u_hairline;

            const float THRESHOLD = 0.001;

            float RBoxConer(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + r;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            float noise(vec2 p) {
                return fract(sin(dot(p.yx, vec2(79.1214, 78.233))) * 43760.5453);
            }

            float softLight(float A, float B) {
                float safeB = clamp(B, 0.0, 1.0);
                float l = safeB - (1.0 - 2.0 * A) * safeB * (1.0 - safeB);
                float h = safeB + (2.0 * A - 1.0) * (sqrt(safeB) - safeB);
                return mix(l, h, step(0.5, A));
            }

            float getDis(vec2 pos, vec2 halfsize) {
                vec2 rect = abs(pos - halfsize);
                return rect.x + rect.y;
            }

            vec4 blendShadowColor(vec2 pos, vec2 halfSize, float coner, vec4 color, vec2 localCoord) {
                float fadeAlpha = 0.0;
                if (any(greaterThan(u_fadeAlpha.xy, vec2(THRESHOLD)))) {
                    vec2 pos_new = pos - u_fadeOffset;
                    float fadeLine = -max(u_fadeIn, 1.0);
                    vec2 halfSizeFade = halfSize * u_fadeScale;
                    float fadeConer = min(min(halfSizeFade.x, halfSizeFade.y), max(u_fadeIn * 1.2, coner));
                    if (any(greaterThan(abs(pos_new), halfSizeFade - vec2(fadeConer)))) {
                        float fadeSdf = RBoxConer(pos_new, halfSizeFade, fadeConer);
                        float alpha = clamp(smoothstep(fadeLine, 0.0, fadeSdf), 0.0, 1.0);
                        if (u_fadeInPara2 > THRESHOLD) {
                            alpha = pow(max(alpha, 0.0), u_fadeInPara1) * u_fadeInPara2 + (1.0 - u_fadeInPara2) * alpha;
                        }
                        fadeAlpha = alpha * (u_fadeAlpha.x - u_fadeAlpha.y) + u_fadeAlpha.y;
                    } else {
                        fadeAlpha = u_fadeAlpha.y;
                    }
                }
                vec2 uv_pos = localCoord * 0.013;
                float n = clamp((noise(uv_pos) - 0.5) * 0.01 + 0.5, 0.0, 1.0);
                fadeAlpha = clamp(softLight(n, fadeAlpha), 0.0, 1.0);

                vec4 fadeColor = vec4(u_fadeColor, fadeAlpha);
                fadeColor.rgb *= fadeColor.a;
                vec4 reColor = vec4(0.0);
                reColor.rgb = color.rgb * (1.0 - fadeColor.a) + fadeColor.rgb;
                reColor.a = color.a * (1.0 - fadeColor.a) + fadeColor.a;
                return reColor;
            }

            vec4 blendEdgeAndHairline(vec2 pos, vec2 halfSize, vec4 color, float d) {
                float edgeBand = max(max(u_edgeNear.y, u_edgeFar.y), 1.6 * u_hairline.x);
                if (d < -edgeBand) {
                    return color;
                }
                float distanceAll = max((halfSize.x + halfSize.y) * 2.0, THRESHOLD);
                float ratio = mod(u_edgeAngle + halfSize.x / distanceAll * 0.5 + 0.5, 1.0);
                float posLen = length(pos);
                vec2 dir_pos = posLen > THRESHOLD ? (pos / posLen) : vec2(1.0, 0.0);
                vec2 dirAbs_pos = abs(dir_pos);
                vec2 pos_n = min(vec2(dirAbs_pos.xy * halfSize.yx / max(vec2(THRESHOLD), dirAbs_pos.yx)), halfSize) * sign(dir_pos);
                vec2 halfSize_symobol = vec2(-halfSize.y, halfSize.x);
                float flag = mix(-1.0, 1.0, step(ratio, 0.5)) * dot(halfSize_symobol, pos_n);
                float dis_point = distanceAll * min(ratio, 1.0 - ratio) * 2.0;
                float dis_pos = getDis(pos_n, halfSize);
                float distance_near = mix(dis_point + dis_pos, abs(dis_point - dis_pos), step(0.0, flag));
                distance_near = min(2.0 * distanceAll - distance_near, distance_near);

                float lineNearAlpha = u_edgeAlpha.x * smoothstep(u_edgeFade.y * distanceAll, u_edgeFade.x * distanceAll, distance_near);
                float lineFarAlpha = u_edgeAlpha.y * smoothstep(u_edgeFade.w * distanceAll, u_edgeFade.z * distanceAll, distanceAll - distance_near);

                float lineNearSdf = clamp(smoothstep(-u_edgeNear.y, -u_edgeNear.x, d), 0.0, 1.0);
                float lineFarSdf = clamp(smoothstep(-u_edgeFar.y, -u_edgeFar.x, d), 0.0, 1.0);
                if (u_edgePara2 > THRESHOLD) {
                    lineNearSdf = pow(max(lineNearSdf, 0.0), u_edgePara1) * u_edgePara2 + (1.0 - u_edgePara2) * lineNearSdf;
                    lineFarSdf = pow(max(lineFarSdf, 0.0), u_edgePara1) * u_edgePara2 + (1.0 - u_edgePara2) * lineFarSdf;
                }
                lineNearAlpha *= lineNearSdf;
                lineFarAlpha *= lineFarSdf;
                float lineAlpha = clamp(lineNearAlpha + lineFarAlpha, 0.0, 1.0);

                // Subtle cool outer hairline along non-specular perimeter segments.
                float rimMask = smoothstep(-1.6 * u_hairline.x, 0.0, d) * (1.0 - lineAlpha * 0.85);
                float hairAlpha = clamp(rimMask * u_hairline.y, 0.0, 1.0);
                vec4 hairColor = vec4(0.06, 0.09, 0.16, hairAlpha);
                hairColor.rgb *= hairColor.a;
                vec4 reColor = vec4(
                    color.rgb * (1.0 - hairColor.a) + hairColor.rgb,
                    color.a * (1.0 - hairColor.a) + hairColor.a
                );

                // Pure-white directional specular rim on top of the hairline.
                vec4 rectLineColor = vec4(u_edgeColor, lineAlpha);
                rectLineColor.rgb *= rectLineColor.a;
                reColor.rgb = reColor.rgb * (1.0 - rectLineColor.a) + rectLineColor.rgb;
                reColor.a = reColor.a * (1.0 - rectLineColor.a) + rectLineColor.a;
                return reColor;
            }

            half4 main(float2 fragCoord) {
                vec2 localCoord = fragCoord - u_origin;
                vec2 halfSize = u_resolution * 0.5;
                vec2 pos = vec2(localCoord.x, u_resolution.y - localCoord.y) - halfSize;
                float coner = min(u_corner, min(halfSize.x, halfSize.y));

                float d = RBoxConer(pos, halfSize, coner);
                float shape = 1.0 - smoothstep(-1.0, 1.0, d);
                if (shape < THRESHOLD) {
                    return half4(0.0);
                }

                vec4 color = vec4(0.0);
                color = blendShadowColor(pos, halfSize, coner, color, localCoord);
                color = blendEdgeAndHairline(pos, halfSize, color, d);
                return half4(color * shape);
            }
        """
    }
}
