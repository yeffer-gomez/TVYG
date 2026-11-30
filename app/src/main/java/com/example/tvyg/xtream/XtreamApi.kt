package com.example.tvyg.xtream

import com.example.tvyg.m3u.HttpConfig
import com.example.tvyg.m3u.Playlist
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder

/**
 * Construcción de URLs del panel Xtream Codes y descarga de sus respuestas.
 *
 * El portal expone todo por `player_api.php` con la cuenta en la query, y sirve
 * los streams con rutas fijas por tipo de contenido.
 */
object XtreamApi {

    /** Petición al panel: `player_api.php?username=…&password=…&action=…` */
    fun action(playlist: Playlist, action: String, vararg params: Pair<String, String>): String {
        val extra = params.joinToString("") { (name, value) -> "&$name=${encode(value)}" }
        return "${baseUrl(playlist)}/player_api.php" +
                "?username=${encode(playlist.username)}" +
                "&password=${encode(playlist.password)}" +
                "&action=$action$extra"
    }

    /** Guía XMLTV completa de la cuenta, en el mismo formato que un `url-tvg`. */
    fun epgUrl(playlist: Playlist): String =
        "${baseUrl(playlist)}/xmltv.php" +
                "?username=${encode(playlist.username)}" +
                "&password=${encode(playlist.password)}"

    fun liveStreamUrl(playlist: Playlist, streamId: String): String =
        "${baseUrl(playlist)}/live/${encode(playlist.username)}/${encode(playlist.password)}/$streamId.m3u8"

    fun movieUrl(playlist: Playlist, streamId: String, extension: String): String =
        "${baseUrl(playlist)}/movie/${encode(playlist.username)}/${encode(playlist.password)}/" +
                "$streamId.${extension.ifBlank { DEFAULT_EXTENSION }}"

    fun episodeUrl(playlist: Playlist, episodeId: String, extension: String): String =
        "${baseUrl(playlist)}/series/${encode(playlist.username)}/${encode(playlist.password)}/" +
                "$episodeId.${extension.ifBlank { DEFAULT_EXTENSION }}"

    /** @throws Exception si la petición falla. */
    fun fetch(url: String): String {
        return HttpConfig.fetch(url).use { stream ->
            BufferedReader(InputStreamReader(stream)).use { it.readText() }
        }
    }

    /**
     * El usuario suele escribir el portal de cualquier forma ("portal.com",
     * "http://portal.com:8080/", con `player_api.php` incluido…), así que se
     * normaliza a un `esquema://host[:puerto]` sin barra final.
     */
    fun baseUrl(playlist: Playlist): String {
        var host = playlist.url.trim().trimEnd('/')
        if (!host.startsWith("http://", true) && !host.startsWith("https://", true)) {
            host = "http://$host"
        }
        // Si han pegado la URL de una petición, se recorta la ruta.
        val schemeEnd = host.indexOf("://") + 3
        val pathStart = host.indexOf('/', schemeEnd)
        return if (pathStart > 0) host.substring(0, pathStart) else host
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private const val DEFAULT_EXTENSION = "mp4"

    const val ACTION_LIVE_CATEGORIES = "get_live_categories"
    const val ACTION_LIVE_STREAMS = "get_live_streams"
    const val ACTION_VOD_CATEGORIES = "get_vod_categories"
    const val ACTION_VOD_STREAMS = "get_vod_streams"
    const val ACTION_SERIES_CATEGORIES = "get_series_categories"
    const val ACTION_SERIES = "get_series"
    const val ACTION_SERIES_INFO = "get_series_info"
}
