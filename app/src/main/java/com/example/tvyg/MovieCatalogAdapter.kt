package com.example.tvyg

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.tvyg.m3u.M3uChannel
import java.util.Calendar

/**
 * Adaptador de la pantalla Películas, que alterna entre dos modos sobre el mismo
 * [RecyclerView]:
 *
 *  - **Catálogo** (chip "Todos", sin búsqueda): fila de chips + carrusel grande
 *    "Más vistas" + un carrusel por sección/género.
 *  - **Rejilla** (búsqueda o un chip concreto): fila de chips + tarjetas de la
 *    rejilla, igual que antes.
 *
 * Los carruseles anidan un [ChannelAdapter] cada uno; la fila de chips recibe el
 * [CategoryAdapter] compartido de la Activity a través de [onChipsBind].
 */
class MovieCatalogAdapter(
    private val onChipsBind: (RecyclerView) -> Unit,
    private val onToggleFavorite: (M3uChannel) -> Unit,
    private val onClick: (M3uChannel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Item {
        data object Chips : Item()
        data class Hero(val title: String, val movies: List<ChannelItem>) : Item()
        data class Section(val title: String, val movies: List<ChannelItem>) : Item()
        data class Grid(val movie: ChannelItem) : Item()
    }

    private val items = mutableListOf<Item>()

    fun submit(newItems: List<Item>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is Item.Chips -> TYPE_CHIPS
        is Item.Hero -> TYPE_HERO
        is Item.Section -> TYPE_SECTION
        is Item.Grid -> TYPE_GRID
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            TYPE_CHIPS -> ChipsViewHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_chips_row, parent, false)
            )

            TYPE_HERO -> RowViewHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_movie_row, parent, false),
                itemLayout = R.layout.item_movie_hero,
                onToggleFavorite = onToggleFavorite,
                onClick = onClick
            )

            TYPE_SECTION -> RowViewHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_movie_row, parent, false),
                itemLayout = R.layout.item_movie_rowcard,
                onToggleFavorite = onToggleFavorite,
                onClick = onClick
            )

            TYPE_GRID -> GridViewHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_movie, parent, false),
                onToggleFavorite = onToggleFavorite,
                onClick = onClick
            )

            else -> error("Unknown view type $viewType")
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is Item.Chips -> (holder as ChipsViewHolder).bind(onChipsBind)
            is Item.Hero -> (holder as RowViewHolder).bind(item.title, item.movies)
            is Item.Section -> (holder as RowViewHolder).bind(item.title, item.movies)
            is Item.Grid -> (holder as GridViewHolder).bind(item.movie)
        }
    }

    /** Fila de chips: cuelga el [CategoryAdapter] compartido en cada bind. */
    inner class ChipsViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val recycler: RecyclerView = view.findViewById(R.id.categoryRecyclerView)

        fun bind(bind: (RecyclerView) -> Unit) = bind(recycler)
    }

    /** Carrusel: encabezado ownár + RecyclerView horizontal con ChannelAdapter. */
    inner class RowViewHolder(
        view: View,
        itemLayout: Int,
        onToggleFavorite: (M3uChannel) -> Unit,
        onClick: (M3uChannel) -> Unit
    ) : RecyclerView.ViewHolder(view) {
        private val titleView: TextView = view.findViewById(R.id.rowTitle)
        private val recycler: RecyclerView = view.findViewById(R.id.rowRecycler)
        private val adapter = ChannelAdapter(itemLayout, onToggleFavorite, onClick)

        init {
            recycler.layoutManager = LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
            recycler.adapter = adapter
        }

        fun bind(title: String, movies: List<ChannelItem>) {
            titleView.text = title
            adapter.submitList(movies)
        }
    }

    /** Celda de la rejilla: mismo binding que [ChannelAdapter] para item_movie. */
    inner class GridViewHolder(
        view: View,
        private val onToggleFavorite: (M3uChannel) -> Unit,
        private val onClick: (M3uChannel) -> Unit
    ) : RecyclerView.ViewHolder(view) {
        private val imageView: ImageView = view.findViewById(R.id.channelImage)
        private val nameView: TextView = view.findViewById(R.id.channelName)
        private val groupView: TextView = view.findViewById(R.id.channelGroup)
        private val favoriteButton: ImageView = view.findViewById(R.id.favoriteButton)
        private val badgeView: TextView? = view.findViewById(R.id.badgeView)
        private val badgeNewView: TextView? = view.findViewById(R.id.badgeNew)

        init {
            itemView.setOnClickListener { withItem(onClick) }
            itemView.setOnLongClickListener {
                withItem(onToggleFavorite)
                true
            }
            favoriteButton.setOnClickListener { withItem(onToggleFavorite) }
            itemView.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.06f else 1f
                v.animate().scaleX(scale).scaleY(scale).setDuration(150).start()
            }
        }

        fun bind(item: ChannelItem) {
            val channel = item.channel

            if (channel.name.isBlank()) {
                nameView.visibility = View.GONE
            } else {
                nameView.visibility = View.VISIBLE
                nameView.text = channel.name
            }

            val secondary = channel.group.takeIf { it.isNotBlank() }
            if (secondary != null) {
                groupView.visibility = View.VISIBLE
                groupView.text = secondary
            } else {
                groupView.visibility = View.GONE
            }

            val rating = item.rating.takeIf { it > 0.0 }
            badgeView?.let { view ->
                if (rating == null) {
                    view.visibility = View.GONE
                } else {
                    view.visibility = View.VISIBLE
                    view.text = view.context.getString(R.string.badge_rating, rating)
                }
            }

            badgeNewView?.let { view ->
                val year = channel.group.toIntOrNull()
                view.visibility = if (year == CURRENT_YEAR) View.VISIBLE else View.GONE
            }

            favoriteButton.setImageResource(
                if (item.isFavorite) R.drawable.ic_star else R.drawable.ic_star_border
            )
            favoriteButton.setColorFilter(
                ContextCompat.getColor(
                    favoriteButton.context,
                    if (item.isFavorite) R.color.tv_star else R.color.white
                )
            )

            if (channel.logo.isBlank()) {
                imageView.setImageResource(R.drawable.ic_channel_placeholder)
            } else {
                Glide.with(imageView.context)
                    .load(channel.logo)
                    .placeholder(ShimmerDrawable())
                    .error(R.drawable.ic_channel_placeholder)
                    .into(imageView)
            }
        }

        private fun withItem(action: (M3uChannel) -> Unit) {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) {
                action((items[position] as Item.Grid).movie.channel)
            }
        }
    }

    companion object {
        private const val TYPE_CHIPS = 0
        private const val TYPE_HERO = 1
        private const val TYPE_SECTION = 2
        private const val TYPE_GRID = 3

        /** Año en curso: los estrenos de este año muestran el badge "Nuevo". */
        private val CURRENT_YEAR = Calendar.getInstance().get(Calendar.YEAR)
    }
}