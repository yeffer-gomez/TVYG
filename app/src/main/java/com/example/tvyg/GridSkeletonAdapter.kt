package com.example.tvyg

import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * Tarjetas skeleton de la rejilla de películas/series: se muestran mientras la
 * primera carga del catálogo está en marcha y la rejilla real aún está vacía.
 * Pulso el alpha de las tarjetas visibles para dar sensación de actividad.
 */
class GridSkeletonAdapter(private val count: Int = GRID_ROWS) :
    RecyclerView.Adapter<GridSkeletonAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view)

    private var pulseAnimator: ValueAnimator? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_movie_skeleton, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit

    override fun getItemCount(): Int = count

    /**
     * Tipo propio, fuera del rango 0..3 del [MovieCatalogAdapter], para que la
     * RecycledViewPool del RecyclerView compartido no devuelva este ViewHolder
     * a una celda de la rejilla real.
     */
    override fun getItemViewType(position: Int): Int = ITEM_TYPE

    /** Hace "latir" las tarjetas visibles alternando su alpha. */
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
        /** Distinto de los tipos 0..3 del catálogo para no colisionar en el pool. */
        private const val ITEM_TYPE = 101
        /** Suficientes tarjetas para llenar dos filas del grid. */
        private const val GRID_ROWS = 12
        private const val PULSE_DURATION_MS = 1200L
    }
}