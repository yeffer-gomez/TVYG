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

/** Un canal del panel con su estado de favorito y de reproducción ya resueltos. */
data class PlayerChannelItem(
    val channel: M3uChannel,
    val isFavorite: Boolean,
    val isPlaying: Boolean,
    /** Programa en emisión según la guía, o null si la lista no trae EPG. */
    val nowPlaying: String? = null
)

/**
 * Lista compacta de canales del panel lateral del reproductor.
 * Marca el canal que se está reproduciendo.
 */
class PlayerChannelAdapter(
    private val isFavorite: (M3uChannel) -> Boolean,
    private val nowPlaying: (M3uChannel) -> String?,
    private val onToggleFavorite: (M3uChannel) -> Unit,
    private val onClick: (M3uChannel) -> Unit
) : ListAdapter<PlayerChannelItem, PlayerChannelAdapter.ViewHolder>(DIFF) {

    private var channels: List<M3uChannel> = emptyList()
    private var playingUrl: String? = null

    fun submit(newChannels: List<M3uChannel>) {
        channels = newChannels
        rebuild()
    }

    fun setPlayingUrl(url: String?) {
        playingUrl = url
        rebuild()
    }

    /** Repinta las estrellas tras marcar o desmarcar un favorito. */
    fun refreshFavorites() = rebuild()

    /** Repinta la guía cuando termina de cargarse, ya con el panel abierto. */
    fun refreshGuide() = rebuild()

    /**
     * Reconstruye los items; DiffUtil se encarga de repintar solo lo que cambia,
     * así que el foco del mando se mantiene donde estaba.
     */
    private fun rebuild() {
        submitList(
            channels.map { channel ->
                PlayerChannelItem(
                    channel = channel,
                    isFavorite = isFavorite(channel),
                    isPlaying = channel.url == playingUrl,
                    nowPlaying = nowPlaying(channel)
                )
            }
        )
    }

    /** Posición del canal en reproducción dentro de la lista visible, o -1. */
    fun playingPosition(): Int = currentList.indexOfFirst { it.isPlaying }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val imageView: ImageView = view.findViewById(R.id.channelImage)
        val nameView: TextView = view.findViewById(R.id.channelName)
        val groupView: TextView = view.findViewById(R.id.channelGroup)
        val indicator: View = view.findViewById(R.id.playingIndicator)
        val favoriteButton: ImageView = view.findViewById(R.id.favoriteButton)
        val nowView: TextView = view.findViewById(R.id.channelNow)

        init {
            view.setOnClickListener { withChannel(onClick) }
            view.setOnLongClickListener {
                withChannel(onToggleFavorite)
                true
            }
            favoriteButton.setOnClickListener { withChannel(onToggleFavorite) }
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
            .inflate(R.layout.item_player_channel, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val channel = item.channel

        holder.nameView.text = channel.name.ifBlank {
            holder.itemView.context.getString(R.string.channel_number, position + 1)
        }

        if (channel.group.isBlank()) {
            holder.groupView.visibility = View.GONE
        } else {
            holder.groupView.visibility = View.VISIBLE
            holder.groupView.text = channel.group
        }

        holder.nowView.text = item.nowPlaying.orEmpty()
        holder.nowView.visibility = if (item.nowPlaying.isNullOrBlank()) View.GONE else View.VISIBLE

        holder.indicator.visibility = if (item.isPlaying) View.VISIBLE else View.INVISIBLE
        holder.itemView.isActivated = item.isPlaying

        holder.favoriteButton.setImageResource(
            if (item.isFavorite) R.drawable.ic_star else R.drawable.ic_star_border
        )
        // El selector del layout elige el color: dorado si es favorito y oscuro
        // cuando el foco pinta el fondo de dorado.
        holder.favoriteButton.isActivated = item.isFavorite

        if (channel.logo.isBlank()) {
            holder.imageView.setImageResource(R.drawable.ic_channel_placeholder)
        } else {
            Glide.with(holder.imageView.context)
                .load(channel.logo)
                .placeholder(R.drawable.ic_channel_placeholder)
                .error(R.drawable.ic_channel_placeholder)
                .into(holder.imageView)
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<PlayerChannelItem>() {
            override fun areItemsTheSame(
                oldItem: PlayerChannelItem,
                newItem: PlayerChannelItem
            ): Boolean = oldItem.channel.url == newItem.channel.url

            override fun areContentsTheSame(
                oldItem: PlayerChannelItem,
                newItem: PlayerChannelItem
            ): Boolean = oldItem == newItem
        }
    }
}
