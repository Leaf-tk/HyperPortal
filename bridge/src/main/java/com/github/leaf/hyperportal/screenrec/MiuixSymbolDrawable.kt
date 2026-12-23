// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Renders official Miuix 0.9.5-rc06 [VariableSymbol] icons onto classic Android [Drawable] /
 * [android.widget.ImageView] surfaces with zero Compose runtime overhead per draw frame.
 * Outlines are extracted once via [toImageVector] and cached by `(symbol.name, weight)`.
 */
class MiuixSymbolDrawable(
    private val symbol: VariableSymbol,
    private val weight: Float = SymbolWeights.Medium,
    initialColor: Int = Color.BLACK,
    private val gradientColors: IntArray? = null,
) : Drawable() {

    private data class CachedVector(
        val path: Path,
        val viewportWidth: Float,
        val viewportHeight: Float,
    )

    private val cached = getOrCreateVector(symbol, weight)
    private val transformMatrix = Matrix()
    private val drawPath = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = initialColor
    }
    private var baseColor = initialColor
    private var alphaValue = 255

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f || cached.viewportWidth <= 0f || cached.viewportHeight <= 0f) {
            drawPath.reset()
            return
        }
        val scale = min(w / cached.viewportWidth, h / cached.viewportHeight)
        val dx = bounds.left + (w - cached.viewportWidth * scale) * 0.5f
        val dy = bounds.top + (h - cached.viewportHeight * scale) * 0.5f
        transformMatrix.reset()
        transformMatrix.setScale(scale, scale)
        transformMatrix.postTranslate(dx, dy)
        drawPath.reset()
        drawPath.set(cached.path)
        drawPath.transform(transformMatrix)

        if (gradientColors != null) {
            paint.shader = LinearGradient(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                gradientColors,
                null,
                Shader.TileMode.CLAMP,
            )
        } else {
            paint.shader = null
        }
    }

    override fun draw(canvas: Canvas) {
        if (drawPath.isEmpty || bounds.isEmpty) return
        if (gradientColors == null) {
            paint.color = baseColor
        }
        paint.alpha = if (gradientColors == null) {
            (Color.alpha(baseColor) * alphaValue) / 255
        } else {
            alphaValue
        }
        canvas.drawPath(drawPath, paint)
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (alphaValue != clamped) {
            alphaValue = clamped
            invalidateSelf()
        }
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun setTint(tintColor: Int) {
        if (gradientColors == null) {
            baseColor = tintColor
            invalidateSelf()
        }
    }

    override fun setTintList(tint: ColorStateList?) {
        if (gradientColors == null && tint != null) {
            baseColor = tint.getColorForState(state, tint.defaultColor)
            invalidateSelf()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = -1

    override fun getIntrinsicHeight(): Int = -1

    companion object {
        val SUPER_XIAOAI_GRADIENT: IntArray = intArrayOf(
            0xFF3B82F6.toInt(),
            0xFF7C3AED.toInt(),
            0xFFEC4899.toInt(),
            0xFFF97316.toInt(),
        )

        private val cache = ConcurrentHashMap<String, CachedVector>()

        private fun getOrCreateVector(symbol: VariableSymbol, weight: Float): CachedVector {
            val key = "${symbol.name}:$weight"
            cache[key]?.let { return it }
            val iv = symbol.toImageVector(weight = weight)
            val combined = Path()
            collectPaths(iv.root, combined)
            val entry = CachedVector(combined, iv.viewportWidth, iv.viewportHeight)
            cache[key] = entry
            return entry
        }

        private fun collectPaths(group: VectorGroup, out: Path) {
            for (i in 0 until group.size) {
                when (val node = group[i]) {
                    is VectorPath -> {
                        val composePath = node.pathData.toPath()
                        out.addPath(composePath.asAndroidPath())
                    }
                    is VectorGroup -> collectPaths(node, out)
                }
            }
        }
    }
}
