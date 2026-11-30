package com.example.tvyg

import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.annotation.LayoutRes
import androidx.recyclerview.widget.RecyclerView

/**
 * Filas skeleton que se muestran mientras se carga la lista de canales.
 * Cada fila imita la estructura de [ChannelRowAdapter] con placeholders grises
 * que pulsan su alpha para dar sensación de actividad.
 */
class SkeletonAdapter(
    private val count: Int = SKELETON_ROWS,
    /** Layout de cada fila. TV en vivo pasa el suyo, compacto; el resto mantiene el genérico. */
    @LayoutRes private val itemLayout: Int = R.layout.item_channel_row_skeleton
) : RecyclerView.Adapter<SkeletonAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val root: View = view
    }

    private var pulseAnimator: ValueAnimator? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(itemLayout, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit

    override fun getItemCount(): Int = count

    /**
     * Inicia la animación de pulso en todas las filas visibles: el alpha alterna
     * entre 0.4 y 1.0 para simular un shimmer sutil.
     */
    fun startPulse(recyclerView: RecyclerView) {
        stopPulse()
        pulseAnimator = ValueAnimator.ofFloat(0.4f, 1f).apply {
            duration = PULSE_DURATION_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animator ->
                val alpha = animator.animatedValue as Float
                for (i in 0 until recyclerView.childCount) {
                    recyclerView.getChildAt(i).alpha = alpha
                }
            }
            start()
        }
    }

    /** Detiene la animación y restablece el alpha. */
    fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    companion object {
        /** Cuántas filas skeleton mostrar. Bastan 8 para llenar la pantalla. */
        private const val SKELETON_ROWS = 8
        private const val PULSE_DURATION_MS = 1200L
    }
}
