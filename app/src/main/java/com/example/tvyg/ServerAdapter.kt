package com.example.tvyg

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.tvyg.m3u.M3uChannel

/**
 * Lista de servidores (película) o capítulos (serie) del detalle. Cada fila
 * muestra el monograma del proveedor, el nombre, el subtítulo (temporada en
 * series) y la etiqueta de calidad deducida del nombre/URL.
 */
class ServerAdapter(
    private val onClick: (M3uChannel) -> Unit
) : ListAdapter<M3uChannel, ServerAdapter.ViewHolder>(DIFF) {

    /** Acepta la misma llamada que usaban los detalle con [PlayerChannelAdapter]. */
    fun submit(newChannels: List<M3uChannel>) = submitList(newChannels)

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val monogramView: TextView = view.findViewById(R.id.providerMonogram)
        val nameView: TextView = view.findViewById(R.id.serverName)
        val groupView: TextView = view.findViewById(R.id.serverGroup)
        val qualityBadge: TextView = view.findViewById(R.id.qualityBadge)

        init {
            view.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onClick(getItem(position))
            }
            // Zoom sutil al enfocar: bastante menos que el de las tarjetas para
            // no romper la lista al navegar con el mando.
            FocusScale.apply(view, scale = 1.02f)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_server, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val channel = getItem(position)
        val context = holder.nameView.context

        holder.nameView.text = channel.name.ifBlank {
            context.getString(R.string.server_label)
        }

        if (channel.group.isBlank()) {
            holder.groupView.visibility = View.GONE
        } else {
            holder.groupView.visibility = View.VISIBLE
            holder.groupView.text = channel.group
        }

        bindMonogram(holder, channel.name)
        bindQuality(holder, channel)
    }

    private fun bindMonogram(holder: ViewHolder, label: String) {
        holder.monogramView.text = ServerQuality.monogram(label)
        val colorRes = ServerQuality.MONOGRAM_COLORS[
            ServerQuality.monogramColorIndex(label) % ServerQuality.MONOGRAM_COLORS.size
        ]
        holder.monogramView.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(holder.monogramView.context, colorRes)
        )
    }

    private fun bindQuality(holder: ViewHolder, channel: M3uChannel) {
        val quality = ServerQuality.guess(channel.name, channel.url)
        if (quality == null) {
            holder.qualityBadge.visibility = View.GONE
            return
        }
        holder.qualityBadge.visibility = View.VISIBLE
        val context = holder.qualityBadge.context
        holder.qualityBadge.text = when (quality) {
            StreamQuality.CAM -> context.getString(R.string.quality_cam)
            StreamQuality.HD -> context.getString(R.string.quality_hd)
            StreamQuality.UHD -> context.getString(R.string.quality_4k)
        }
        val colorRes = when (quality) {
            StreamQuality.CAM -> R.color.quality_cam
            StreamQuality.HD -> R.color.quality_hd
            StreamQuality.UHD -> R.color.quality_4k
        }
        holder.qualityBadge.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, colorRes)
        )
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<M3uChannel>() {
            override fun areItemsTheSame(oldItem: M3uChannel, newItem: M3uChannel): Boolean =
                oldItem.url == newItem.url

            override fun areContentsTheSame(oldItem: M3uChannel, newItem: M3uChannel): Boolean =
                oldItem == newItem
        }
    }
}