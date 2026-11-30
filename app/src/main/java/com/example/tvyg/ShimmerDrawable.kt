package com.example.tvyg

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/**
 * Placeholder de shimmer: un destello diagonal recorre el hueco del póster
 * mientras llega la imagen. Se usa como placeholder de Glide en la rejilla y
 * en el detalle. Arranca cuando recibe medidas y se pausa si la vista se oculta.
 */
class ShimmerDrawable : Drawable(), Animatable {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener { animator ->
            progress = animator.animatedValue as Float
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        startIfPossible()
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) startIfPossible() else animator.cancel()
        return changed
    }

    override fun draw(canvas: Canvas) {
        if (bounds.width() == 0 || bounds.height() == 0) return
        val width = bounds.width().toFloat()
        // El destello entra por la izquierda y sale por la derecha.
        val offset = progress * (width + 2f * SWEEP_WIDTH) - SWEEP_WIDTH
        paint.shader = LinearGradient(
            offset - SWEEP_WIDTH, 0f, offset + SWEEP_WIDTH, 0f,
            intArrayOf(BASE, HIGHLIGHT, BASE),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(bounds, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated en API 29")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun start() {
        if (!animator.isStarted) animator.start()
    }

    override fun stop() {
        if (animator.isStarted) animator.cancel()
    }

    override fun isRunning(): Boolean = animator.isRunning

    private fun startIfPossible() {
        if (bounds.width() > 0 && bounds.height() > 0 && !animator.isStarted) animator.start()
    }

    companion object {
        private const val DURATION_MS = 1400L
        private const val SWEEP_WIDTH = 220f
        private const val BASE = 0xFF1D2632.toInt()
        private const val HIGHLIGHT = 0xFF2C3A4E.toInt()
    }
}