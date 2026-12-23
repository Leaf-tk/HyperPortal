// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.res.ColorStateList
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
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.graphics.drawable.shapes.RoundRectShape
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.min

/**
 * ColorOS 17 liquid-glass button/pill surface derived directly from `dexsql` inspection of
 * `小布识屏-17.8.2(1708002).apk`:
 * - Base fill matches `color/material_bg_color`: `#CCFFFFFF` (light) / `#CC424242` (dark),
 *   with zero flat grey border stroke.
 * - Hardware-accelerated API 33+ draws a static AGSL `RuntimeShader` port of
 *   `COUIShadowEdgeDrawable` / `ShadowEdgeShader` using `GradientStrokeStylePresets`
 *   (`EDGE_STYLE_LIGHT_0`/`DARK_0`) and `InnerShadowStylePresets` (`SHADOW_STYLE_LIGHT_0`/`DARK_0`).
 * - Overrides [getOutline] so RenderThread casts true circular/rounded ambient & spot shadows.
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
        strokeWidth = (1f * density).coerceAtLeast(1f)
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

        // Inner luminous sheen (SHADOW_STYLE_LIGHT_0 / SHADOW_STYLE_DARK_0)
        shader.setFloatUniform("u_fadeColor", 1.0f, 1.0f, 1.0f)
        shader.setFloatUniform("u_fadeAlpha", if (isNight) 0.12f else 0.34f, 0.0f, 0.0f)
        shader.setFloatUniform("u_fadeOffset", 0.0f, 6.0f * density)
        shader.setFloatUniform("u_fadeScale", 1.30f, 1.15f)
        shader.setFloatUniform("u_fadeIn", min(w, h) * 0.65f)
        shader.setFloatUniform("u_fadeInPara1", 4.0f)
        shader.setFloatUniform("u_fadeInPara2", 0.90f)

        // Directional pure-white specular rim (EDGE_STYLE_LIGHT_0 / EDGE_STYLE_DARK_0)
        shader.setFloatUniform("u_edgeColor", 1.0f, 1.0f, 1.0f)
        shader.setFloatUniform("u_edgeNear", 0.5f * scale, 3.2f * scale)
        shader.setFloatUniform("u_edgeFar", 0.5f * scale, 2.0f * scale)
        if (isNight) {
            shader.setFloatUniform("u_edgeAlpha", 0.24f, 0.38f)
        } else {
            shader.setFloatUniform("u_edgeAlpha", 0.72f, 0.96f)
        }
        shader.setFloatUniform("u_edgeFade", 0.20f, 0.40f, 0.15f, 0.35f)
        shader.setFloatUniform("u_edgeAngle", 0.0f)
        shader.setFloatUniform("u_edgePara1", 4.0f)
        shader.setFloatUniform("u_edgePara2", 0.80f)
        shaderPaint.shader = shader
    }

    private fun updateFallbackStroke(bounds: Rect, w: Float, h: Float) {
        val startColor = if (isNight) Color.argb(92, 255, 255, 255) else Color.argb(230, 255, 255, 255)
        val midColor = if (isNight) Color.argb(26, 255, 255, 255) else Color.argb(96, 255, 255, 255)
        val endColor = if (isNight) Color.argb(60, 255, 255, 255) else Color.argb(190, 255, 255, 255)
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
        // Exact ColorOS 17 `color/material_bg_color` (0x7f060c7a)
        val DEFAULT_LIGHT_FILL: Int = Color.argb(204, 255, 255, 255) // #CCFFFFFF
        val DEFAULT_DARK_FILL: Int = Color.argb(204, 66, 66, 66) // #CC424242

        fun withRipple(
            density: Float,
            isNight: Boolean,
            isOval: Boolean = false,
            cornerRadiusPx: Float = 0f,
            fillColor: Int = if (isNight) DEFAULT_DARK_FILL else DEFAULT_LIGHT_FILL,
        ): Drawable {
            val content = ColorOsMaterialDrawable(density, isNight, isOval, cornerRadiusPx, fillColor)
            val rippleColor = if (isNight) {
                Color.argb(38, 255, 255, 255)
            } else {
                Color.argb(26, 0, 0, 0)
            }
            val maskShape = if (isOval) {
                OvalShape()
            } else {
                val r = FloatArray(8) { cornerRadiusPx }
                RoundRectShape(r, null, null)
            }
            val mask = ShapeDrawable(maskShape).apply {
                paint.color = Color.WHITE
            }
            return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
        }

        fun iconRipple(isNight: Boolean, cornerRadiusPx: Float): Drawable {
            val rippleColor = if (isNight) {
                Color.argb(40, 255, 255, 255)
            } else {
                Color.argb(28, 0, 0, 0)
            }
            val r = FloatArray(8) { cornerRadiusPx }
            val mask = ShapeDrawable(RoundRectShape(r, null, null)).apply {
                paint.color = Color.WHITE
            }
            return RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)
        }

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

            vec4 blendEdge(vec2 pos, vec2 halfSize, vec4 color, float d) {
                if (d < -max(u_edgeNear.y, u_edgeFar.y)) {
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
                vec4 rectLineColor = vec4(u_edgeColor, lineAlpha);
                rectLineColor.rgb *= rectLineColor.a;

                vec4 reColor = vec4(0.0);
                reColor.rgb = color.rgb * (1.0 - rectLineColor.a) + rectLineColor.rgb;
                reColor.a = color.a * (1.0 - rectLineColor.a) + rectLineColor.a;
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
                color = blendEdge(pos, halfSize, color, d);
                return half4(color * shape);
            }
        """
    }
}
