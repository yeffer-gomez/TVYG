package com.example.tvyg.m3u

import android.content.Context
import android.net.Uri
import com.example.tvyg.xtream.XtreamApi
import com.example.tvyg.xtream.XtreamParser
import com.example.tvyg.xtream.XtreamSeries

/** Canales de una lista, más la guía que declara, si la hay. */
data class LoadedPlaylist(
    val channels: List<M3uChannel>,
    val epgUrl: String? = null
)

/**
 * Obtiene el contenido de una lista y lo convierte en canales, sea cual sea su
 * origen: un M3U por http(s), un M3U elegido del almacenamiento del dispositivo
 * o un portal Xtream.
 *
 * El contenido crudo se cachea siempre igual (texto), así que el TTL y el
 * refresco manual de [PlaylistRepository] valen para los tres casos.
 *
 * Todo aquí bloquea: hay que llamarlo desde un hilo de fondo.
 */
class PlaylistLoader(
    context: Context,
    private val repository: PlaylistRepository,
    private val section: Section
) {

    private val appContext = context.applicationContext

    /**
     * @param forceDownload ignora la caché aunque siga vigente.
     * @throws Exception si no hay caché utilizable y la descarga falla.
     */
    fun load(playlist: Playlist, forceDownload: Boolean): LoadedPlaylist {
        val cached = if (forceDownload) null else repository.readCache(playlist)
        val content = cached ?: fetch(playlist).also { repository.writeCache(playlist, it) }

        return if (playlist.isXtream) {
            LoadedPlaylist(
                channels = numbered(
                    when (section) {
                        Section.MOVIES -> XtreamParser.parseVodStreams(content, playlist)
                        // Las series se disfrazan de canal para poder reutilizar la
                        // rejilla con sus categorías, su buscador y sus favoritos.
                        Section.SERIES -> XtreamParser.parseSeries(content).map { it.asChannel() }
                        else -> XtreamParser.parseLiveStreams(content, playlist)
                    }
                ),
                epgUrl = if (section == Section.LIVE) XtreamApi.epgUrl(playlist) else null
            )
        } else {
            LoadedPlaylist(
                channels = numbered(M3uParser.parse(content)),
                epgUrl = M3uParser.parseEpgUrl(content)
            )
        }
    }

    /**
     * Completa los canales a los que la lista no asigna número.
     *
     * La pantalla de TV en vivo enseña el número junto al nombre y muchas listas
     * no declaran `tvg-chno`, así que se numeran por orden de aparición para que
     * ninguna fila salga coja. Es puramente cosmético: la identidad de un canal
     * sigue siendo su URL en favoritos, recientes y la guía.
     *
     * Solo se hace en TV en vivo; una carátula de película no lleva número.
     */
    private fun numbered(channels: List<M3uChannel>): List<M3uChannel> {
        if (section != Section.LIVE) return channels

        return channels.mapIndexed { index, channel ->
            if (channel.number > 0) channel else channel.copy(number = index + 1)
        }
    }

    /** Episodios de una serie. No se cachean: son muchas series y poco peso cada una. */
    fun episodesOf(playlist: Playlist, seriesId: String) = XtreamParser.parseEpisodes(
        XtreamApi.fetch(
            XtreamApi.action(playlist, XtreamApi.ACTION_SERIES_INFO, "series_id" to seriesId)
        ),
        playlist
    )

    // ------------------------------------------------------------ Descarga

    private fun fetch(playlist: Playlist): String = when {
        playlist.isXtream -> fetchXtream(playlist)
        playlist.isLocalFile -> readLocalFile(playlist.url)
        else -> M3uDownloader.download(playlist.url)
    }

    /** Un catálogo son dos peticiones (categorías y contenidos) que se cachean juntas. */
    private fun fetchXtream(playlist: Playlist): String {
        val (categoriesAction, itemsAction) = when (section) {
            Section.MOVIES -> XtreamApi.ACTION_VOD_CATEGORIES to XtreamApi.ACTION_VOD_STREAMS
            Section.SERIES -> XtreamApi.ACTION_SERIES_CATEGORIES to XtreamApi.ACTION_SERIES
            else -> XtreamApi.ACTION_LIVE_CATEGORIES to XtreamApi.ACTION_LIVE_STREAMS
        }

        return XtreamParser.envelope(
            categoriesJson = XtreamApi.fetch(XtreamApi.action(playlist, categoriesAction)),
            itemsJson = XtreamApi.fetch(XtreamApi.action(playlist, itemsAction))
        )
    }

    /**
     * Fichero elegido con el selector del sistema. El permiso se pidió como
     * persistente al añadirlo, así que se puede releer en refrescos posteriores.
     */
    private fun readLocalFile(uri: String): String {
        val stream = appContext.contentResolver.openInputStream(Uri.parse(uri))
            ?: throw IllegalStateException("No se puede leer el archivo elegido")
        return stream.use { it.reader().readText() }
    }

    companion object {
        /**
         * Las series no tienen URL de reproducción propia: lo que se reproduce
         * son sus episodios. Se marca con este prefijo para distinguirlas de un
         * canal de verdad al pulsarlas.
         */
        private const val SERIES_SCHEME = "olympustv-series:"

        private fun XtreamSeries.asChannel() = M3uChannel(
            name = name,
            url = SERIES_SCHEME + id,
            logo = cover,
            group = category
        )

        /**
         * La serie como aparece en la rejilla. La necesita el detalle para poder
         * apuntarla en "Recientes": ahí se listan series, no episodios sueltos.
         */
        fun seriesChannel(id: String, name: String, cover: String) = M3uChannel(
            name = name,
            url = SERIES_SCHEME + id,
            logo = cover
        )

        /** Identificador de la serie si el canal es en realidad una, o null. */
        fun seriesIdOf(channel: M3uChannel): String? =
            channel.url.takeIf { it.startsWith(SERIES_SCHEME) }?.removePrefix(SERIES_SCHEME)
    }
}
