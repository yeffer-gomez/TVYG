package com.example.tvyg

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.tmdb.MetadataStatus
import com.example.tvyg.tmdb.TmdbMetadata
import java.util.Calendar

/**
 * Un canal con su estado de favorito ya resuelto.
 *
 * El favorito forma parte del modelo (en vez de consultarse al pintar) para que
 * DiffUtil detecte el cambio y repinte solo la tarjeta afectada.
 */
data class ChannelItem(
    val channel: M3uChannel,
    val isFavorite: Boolean,
    /** Programa en emisión según la guía, o null si la lista no trae EPG. */
    val nowPlaying: String? = null,
    /**
     * Canal que está sonando ahora mismo. Solo lo mira la lista de TV en vivo,
     * que lo pinta en azul; la rejilla lo ignora.
     */
    val isPlaying: Boolean = false,
    /** Metadata TMDB de la película, cuando la sección es VOD y ya se resolvió. */
    val metadata: TmdbMetadata? = null,
    /** Valoración TMDB (0 si no hay) para el badge sobre el póster. */
    val rating: Double = 0.0
)

/**
 * Cuadrícula de la pantalla principal: logos de canal ([R.layout.item_channel])
 * o carátulas de película ([R.layout.item_movie]).
 */
class ChannelAdapter(
    private val itemLayout: Int = R.layout.item_channel,
    private val onToggleFavorite: (M3uChannel) -> Unit,
    private val onClick: (M3uChannel) -> Unit
) : ListAdapter<ChannelItem, ChannelAdapter.ViewHolder>(DIFF) {

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val imageView: ImageView = view.findViewById(R.id.channelImage)
        val nameView: TextView = view.findViewById(R.id.channelName)
        val groupView: TextView = view.findViewById(R.id.channelGroup)
        val favoriteButton: ImageView = view.findViewById(R.id.favoriteButton)
        val badgeView: TextView? = view.findViewById(R.id.badgeView)

        /** Badge "Nuevo" para estrenos del año en curso (solo rejilla de películas). */
        val badgeNewView: TextView? = view.findViewById(R.id.badgeNew)

        /** Las carátulas de película no tienen línea de guía. */
        val nowView: TextView? = view.findViewById(R.id.channelNow)

        init {
            view.setOnClickListener { withChannel(onClick) }
            // Mantener pulsado también marca favorito: con mando es más cómodo
            // que apuntar a la estrella.
            view.setOnLongClickListener {
                withChannel(onToggleFavorite)
                true
            }
            favoriteButton.setOnClickListener { withChannel(onToggleFavorite) }

            // Pequeño zoom al enfocar: da sensación de "tarjeta viva" en TV
            view.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.06f else 1f
                v.animate().scaleX(scale).scaleY(scale).setDuration(150).start()
            }
        }

        private fun withChannel(action: (M3uChannel) -> Unit) {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) {
                action(getItem(position).channel)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(itemLayout, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val channel = item.channel
        val meta = item.metadata?.takeIf { it.metadataStatus == MetadataStatus.READY }

        // Con metadata TMDB se muestra el título limpio (y el año en la línea
        // secundaria); si no, se cae al nombre tal cual viene en la lista.
        val displayTitle = meta?.title?.takeIf { it.isNotBlank() } ?: channel.name
        if (displayTitle.isBlank()) {
            holder.nameView.visibility = View.GONE
        } else {
            holder.nameView.visibility = View.VISIBLE
            holder.nameView.text = displayTitle
        }

        val secondary = meta?.year?.takeIf { it > 0 }?.toString()
            ?: channel.group.takeIf { it.isNotBlank() }
        if (secondary != null) {
            holder.groupView.visibility = View.VISIBLE
            holder.groupView.text = secondary
        } else {
            holder.groupView.visibility = View.GONE
        }

        holder.nowView?.let { view ->
            view.text = item.nowPlaying.orEmpty()
            view.visibility = if (item.nowPlaying.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        // Badge de valoración sobre el póster (esquina inferior izquierda).
        val badgeRating = meta?.rating?.takeIf { it > 0.0 } ?: item.rating.takeIf { it > 0.0 }
        holder.badgeView?.let { view ->
            if (badgeRating == null) {
                view.visibility = View.GONE
            } else {
                view.visibility = View.VISIBLE
                view.text = view.context.getString(R.string.badge_rating, badgeRating)
            }
        }

        // Badge "Nuevo": se muestra en los estrenos del año en curso.
        val itemYear = meta?.year?.takeIf { it > 0 } ?: channel.group.toIntOrNull() ?: 0
        holder.badgeNewView?.let { view ->
            if (itemYear == CURRENT_YEAR) {
                view.visibility = View.VISIBLE
            } else {
                view.visibility = View.GONE
            }
        }

        bindFavorite(holder, item.isFavorite)

        // Los pósters de TMDB tienen preferencia sobre el logo del M3U; si no hay
        // ninguno, cae en el marcador genérico.
        val poster = meta?.posterPath?.takeIf { it.isNotBlank() }
            ?.let { TMDB_IMAGE_BASE + it }
        val imageUrl = poster?.takeIf { it.isNotBlank() } ?: channel.logo

        if (imageUrl.isBlank()) {
            holder.imageView.setImageResource(R.drawable.ic_channel_placeholder)
        } else {
            val shimmer = if (itemLayout == R.layout.item_movie) ShimmerDrawable() else null
            Glide.with(holder.imageView.context)
                .load(imageUrl)
                .placeholder(shimmer)
                .error(R.drawable.ic_channel_placeholder)
                .into(holder.imageView)
        }
    }

    private fun bindFavorite(holder: ViewHolder, favorite: Boolean) {
        val context = holder.favoriteButton.context
        holder.favoriteButton.setImageResource(
            if (favorite) R.drawable.ic_star else R.drawable.ic_star_border
        )
        holder.favoriteButton.setColorFilter(
            ContextCompat.getColor(context, if (favorite) R.color.tv_star else R.color.white)
        )
    }

    companion object {
        /** Tamaño w500 de las imágenes de TMDB: buen equilibrio calidad/peso. */
        private const val TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p/w500"

        /** Año en curso: los estrenos de este año muestran el badge "Nuevo". */
        private val CURRENT_YEAR = Calendar.getInstance().get(Calendar.YEAR)

        private val DIFF = object : DiffUtil.ItemCallback<ChannelItem>() {
            override fun areItemsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean =
                oldItem.channel.url == newItem.channel.url

            override fun areContentsTheSame(oldItem: ChannelItem, newItem: ChannelItem): Boolean =
                oldItem == newItem
        }
    }
}
