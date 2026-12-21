package com.skyphone.overlay.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import androidx.core.graphics.PathParser
import kotlin.math.*
import kotlin.random.Random

/** Geometry and palette from app/ui/assets/logo.svg, in its 100-unit view box. */
class Brand @JvmOverloads constructor(context: Context, private val intro: Boolean = false) : View(context) {
    private val arc = PathParser.createPathFromPathData(
        "M86 22 Q75 18 65 22 Q62 23 58 23 H41 Q34 23 34 30 V60 Q34 65 30 67 " +
            "L19 70 Q14 72 12 66 C-5 42 13 6 48 5 C70 4 79 10 86 22Z",
    )
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(50f, 50f, 46f,
            intArrayOf(0xff000c64.toInt(), 0xff003f6c.toInt(), 0xff399cf3.toInt(),
                0xff5cd5fb.toInt(), 0xff4184f0.toInt()),
            floatArrayOf(0f, .27f, .58f, .78f, 1f), Shader.TileMode.CLAMP)
    }
    private val dust = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 1f
    private var animation: ValueAnimator? = null
    private var started = false
    private val particles = if (intro) makeParticles() else emptyArray()

    private class Dot(val x: Float, val y: Float, val dx: Float, val dy: Float,
                      val lag: Float, val radius: Float, val color: Int)

    private fun makeParticles(): Array<Dot> {
        val random = Random(19)
        val measure = PathMeasure(arc, true)
        val pos = FloatArray(2)
        val colors = intArrayOf(0xff4184f0.toInt(), 0xff51b6fa.toInt(),
            0xff97a6bd.toInt(), 0xffc0ccda.toInt())
        return Array(1350) { i ->
            measure.getPosTan(random.nextFloat() * measure.length, pos, null)
            val sign = if (i % 2 == 0) 1 else -1
            val x = (pos[0] - 50) * sign
            val y = (pos[1] - 50) * sign
            val angle = atan2(y, x) + random.nextFloat() * 1.6f - .35f
            val distance = 12f + random.nextFloat() * 78f
            Dot(50 + x, 50 + y, cos(angle) * distance, sin(angle) * distance,
                random.nextFloat() * .43f, .37f + random.nextFloat() * .64f, colors.random(random))
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            finishIntro()
        } else if (intro && !started && ValueAnimator.areAnimatorsEnabled()) {
            started = true
            progress = 0f
            animation = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1850
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun finishIntro() {
        animation?.cancel()
        animation = null
        progress = 1f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        finishIntro()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        val scale = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom) / (if (intro) 182f else 100f)
        canvas.scale(scale, scale)
        canvas.rotate(14f)
        canvas.translate(-50f, -50f)
        val fill = ((progress - .56f) / .44f).coerceIn(0f, 1f)
        surface.alpha = (fill * 255).toInt()
        canvas.drawPath(arc, surface)
        canvas.rotate(180f, 50f, 50f)
        canvas.drawPath(arc, surface)
        canvas.rotate(180f, 50f, 50f)
        surface.alpha = (progress * 255).toInt()
        canvas.drawRoundRect(43f, 27f, 57f, 31f, 2f, 2f, surface)
        if (progress == 1f) return
        for (p in particles) {
            val t = ((progress - p.lag) / .52f).coerceIn(0f, 1f)
            val spread = (1 - t) * (1 - t)
            dust.color = p.color
            dust.alpha = ((.76f + .24f * t) * (1 - fill) * 255).toInt()
            canvas.drawCircle(p.x + spread * (p.dx - t * p.dy), p.y + spread * (p.dy + t * p.dx), p.radius, dust)
        }
    }
}
