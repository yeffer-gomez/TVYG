package com.example.tvyg

import android.view.View

/**
 * Zoom al recibir el foco (navegación por mando en TV) y vuelta al tamaño
 * natural al soltarlo. Cada vista usa su propia animación, así que no se pisan.
 */
object FocusScale {

    private const val DURATION_MS = 150L

    /**
     * Aplica el efecto. [scale] es el factor al enfocar: chips y botones usan
     * ~1.05, las filas de servidor algo más sutil para no romper la lista.
     */
    fun apply(view: View, scale: Float = 1.05f) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val target = if (hasFocus) scale else 1f
            v.animate()
                .scaleX(target)
                .scaleY(target)
                .setDuration(DURATION_MS)
                .start()
        }
    }
}