package com.example.tvyg

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Fila horizontal de categorías (chips) de la lista IPTV.
 *
 * Con [allowClearSelection], volver a pulsar el chip activo lo deselecciona
 * (posición -1) en lugar de ignorarlo, para volver al estado inicial.
 */
class CategoryAdapter(
    private val onSelected: (position: Int) -> Unit,
    /** Pulsación larga: fija la categoría al principio. Null si no aplica. */
    private val onLongPress: ((position: Int) -> Unit)? = null,
    /** Si el re-tap sobre el chip activo debe deseleccionarlo (volver a -1). */
    private val allowClearSelection: Boolean = false
) : RecyclerView.Adapter<CategoryAdapter.ViewHolder>() {

    private val categories = mutableListOf<String>()
    private var selectedPosition = 0

    fun submit(newCategories: List<String>, selected: Int = 0) {
        categories.clear()
        categories.addAll(newCategories)
        selectedPosition = selected
        notifyDataSetChanged()
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val label: TextView = view.findViewById(R.id.categoryLabel)

        init {
            view.setOnClickListener {
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val previous = selectedPosition
                if (position == previous) {
                    if (allowClearSelection) {
                        selectedPosition = -1
                        if (previous >= 0) notifyItemChanged(previous)
                        onSelected(-1)
                    }
                    return@setOnClickListener
                }
                selectedPosition = position
                notifyItemChanged(previous)
                notifyItemChanged(position)
                onSelected(position)
            }

            view.setOnLongClickListener {
                val handler = onLongPress ?: return@setOnLongClickListener false
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                handler(position)
                true
            }

            // Zoom al enfocar el chip: el foco del mando se ve claro en TV.
            FocusScale.apply(view, scale = 1.05f)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.label.text = truncate(categories[position])
        holder.itemView.isSelected = position == selectedPosition
    }

    override fun getItemCount(): Int = categories.size

    /**
     * Las listas IPTV traen categorías larguísimas ("Animation;Classic;En...").
     * Se recortan para que los chips no dominen la pantalla.
     */
    private fun truncate(label: String): String =
        if (label.length > MAX_LABEL_LENGTH) label.take(MAX_LABEL_LENGTH - 1).trimEnd() + "…" else label

    companion object {
        private const val MAX_LABEL_LENGTH = 20
    }
}
