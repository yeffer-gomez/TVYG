package com.example.tvyg

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.tvyg.m3u.M3uChannel

/**
 * Lista vertical de canales de la pantalla de TV en vivo: una fila por canal con
 * su logo, su número, su nombre y el programa que está emitiendo.
 *
 * Es un adapter aparte de [ChannelAdapter] y no una variante suya porque la fila
 * no comparte casi nada con la tarjeta de la rejilla: tiene número y botón de
 * abrir, no lleva el zoom al enfocar (deformaría una fila ancha y su divisor) y,
 * sobre todo, necesita repintar solo el color al zapear.
 */
class ChannelRowAdapter(
    /** Toque en la fila: reproducir en el mini reproductor, sin salir. */
    private val onPlay: (M3uChannel) -> Unit,
    /** Toque en la flecha: abrir el canal a pantalla completa. */
    private val onOpenFullscreen: (M3uChannel) -> Unit,
    private val onToggleFavorite: (M3uChannel) -> Unit
) : ListAdapter<ChannelItem, ChannelRowAdapter.ViewHolder>(DIFF) {

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val row: View = view.findViewById(R.id.channelRow)
        val image: ImageView = view.findViewById(R.id.channelImage)
        val number: TextView = view.findViewById(R.id.channelNumber)
        val name: TextView = view.findViewById(R.id.channelName)
        val now: TextView = view.findViewById(R.id.channelNow)
        val favorite: ImageView = view.findViewById(R.id.favoriteButton)
        val open: View = view.findViewById(R.id.openButton)

        init {
            row.setOnClickListener { withChannel(onPlay) }
            // Mantener pulsado también marca favorito: con mando es más cómodo
            // que apuntar a la estrella.
            row.setOnLongClickListener {
                withChannel(onToggleFavorite)
                true
            }
            favorite.setOnClickListener { withChannel(onToggleFavorite) }
            open.setOnClickListener { withChannel(onOpenFullscreen) }
        }

        private fun withChannel(action: (M3uChannel) -> Unit) {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) {
                action(getItem(position).channel)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_channel_row, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val channel = item.channel

        // Todos los canales llevan número: PlaylistLoader completa por posición
        // los que la lista no numera.
        holder.number.text = channel.number.takeIf { it > 0 }?.toString().orEmpty()
        holder.name.text = channel.name.ifBlank {
            holder.itemView.context.getString(R.string.channel_number, position + 1)
        }

        holder.now.text = item.nowPlaying.orEmpty()
        holder.now.visibility = if (item.nowPlaying.isNullOrBlank()) View.GONE else View.VISIBLE

        bindPlaying(holder, item.isPlaying)
        bindFavorite(holder, item.isFavorite)

        if (channel.logo.isBlank()) {
            holder.image.setImageResource(R.drawable.ic_channel_placeholder)
        } else {
            Glide.with(holder.image.context)
                .load(channel.logo)
                .placeholder(R.drawable.ic_channel_placeholder)
                .error(R.drawable.ic_channel_placeholder)
                .into(holder.image)
        }
    }

    /**
     * Zapear solo cambia el color de dos filas. Sin este atajo, cada cambio de
     * canal volvería a pedirle el logo a Glide y la lista parpadearía entera.
     */
    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        val item = getItem(position)

        when {
            payloads.contains(PAYLOAD_PLAYING) -> bindPlaying(holder, item.isPlaying)
            payloads.contains(PAYLOAD_FAVORITE) -> bindFavorite(holder, item.isFavorite)
            else -> super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindPlaying(holder: ViewHolder, playing: Boolean) {
        // Lo demás lo hacen los ColorStateList a través de duplicateParentState.
        holder.row.isActivated = playing
    }

    private fun bindFavorite(holder: ViewHolder, favorite: Boolean) {
        holder.favorite.setImageResource(
            if (favorite) R.drawable.ic_star else R.drawable.ic_star_border
        )
        // El color lo pone el selector del layout: dorado si es favorito y oscuro
        // cuando el foco pinta el fondo de dorado.
        holder.favorite.isActivated = favorite
    }

    /** Posición del canal en emisión, o -1: sirve para desplazar la lista hasta él. */
    fun playingPosition(): Int = currentList.indexOfFirst { it.isPlaying }

    companion object {
        private const val PAYLOAD_PLAYING = "playing"
        private const val PAYLOAD_FAVORITE = "favorite"

        private val DIFF = object : DiffUtil.ItemCallback<ChannelItem>() {
            override fun areItemsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean =
                oldItem.channel.url == newItem.channel.url

            override fun areContentsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean =
                oldItem == newItem

            /**
             * Si lo único que ha cambiado es el canal en emisión o la estrella, se
             * repinta ese detalle y no la fila entera.
             */
            override fun getChangePayload(oldItem: ChannelItem, newItem: ChannelItem): Any? = when {
                oldItem.copy(isPlaying = newItem.isPlaying) == newItem -> PAYLOAD_PLAYING
                oldItem.copy(isFavorite = newItem.isFavorite) == newItem -> PAYLOAD_FAVORITE
                else -> null
            }
        }
    }
}
