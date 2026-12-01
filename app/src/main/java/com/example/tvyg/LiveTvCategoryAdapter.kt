package com.example.tvyg

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Menú lateral vertical de categorías de TV en vivo.
 *
 * Presentación dedicada para no alterar [CategoryAdapter], que siguen usando
 * las demás secciones con sus chips horizontales. El comportamiento (selección,
 * deselección y pulsación larga para fijar) es idéntico: solo cambia el layout
 * del elemento y el foco del mando.
 */
class LiveTvCategoryAdapter(
    /** Devuelve false para rechazar el cambio (p. ej. el PIN de +18 está pendiente). */
    private val onSelected: (position: Int) -> Boolean,
    /** Pulsación larga: fija la categoría al principio. */
    private val onLongPress: ((position: Int) -> Unit)? = null
) : RecyclerView.Adapter<LiveTvCategoryAdapter.ViewHolder>() {

    private val categories = mutableListOf<String>()
    private var selectedPosition = 0

    fun submit(newCategories: List<String>, selected: Int = 0) {
        categories.clear()
        categories.addAll(newCategories)
        selectedPosition = selected
        notifyDataSetChanged()
    }

    /** Marca una categoría sin volver a avisar (tras confirmar el PIN, por ejemplo). */
    fun select(position: Int) {
        if (position == selectedPosition) return
        val previous = selectedPosition
        selectedPosition = position
        notifyItemChanged(previous)
        notifyItemChanged(position)
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val label: TextView = view.findViewById(R.id.categoryLabel)

        init {
            view.setOnClickListener {
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                if (position == selectedPosition) return@setOnClickListener
                if (!onSelected(position)) return@setOnClickListener
                select(position)
            }

            view.setOnLongClickListener {
                val handler = onLongPress ?: return@setOnLongClickListener false
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                handler(position)
                true
            }

            // Escala suave: en una columna estrecha un zoom grande desbordaría.
            FocusScale.apply(view, scale = 1.02f)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_live_category_sidebar, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.label.text = truncate(categories[position])
        holder.itemView.isSelected = position == selectedPosition
    }

    override fun getItemCount(): Int = categories.size

    private fun truncate(label: String): String =
        if (label.length > MAX_LABEL_LENGTH) label.take(MAX_LABEL_LENGTH - 1).trimEnd() + "…" else label

    companion object {
        private const val MAX_LABEL_LENGTH = 20
    }
}