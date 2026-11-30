package com.example.tvyg.m3u

/**
 * Guarda en memoria la lista de canales que se está viendo para que el
 * reproductor pueda mostrarla en su panel lateral.
 *
 * Se usa un singleton en lugar de pasar la lista por Intent porque una lista
 * IPTV puede tener miles de canales y superaría el límite de un Bundle.
 */
object ChannelStore {

    var channels: List<M3uChannel> = emptyList()
        private set

    var playlistName: String = ""
        private set

    fun set(channels: List<M3uChannel>, playlistName: String) {
        this.channels = channels
        this.playlistName = playlistName
    }

    fun indexOfUrl(url: String): Int = channels.indexOfFirst { it.url == url }

    /** El canal completo, para recuperar sus cabeceras y su DRM a partir de la URL. */
    fun find(url: String): M3uChannel? = channels.firstOrNull { it.url == url }
}
