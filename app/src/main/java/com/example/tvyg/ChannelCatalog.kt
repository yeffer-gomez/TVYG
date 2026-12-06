package com.example.tvyg

import android.content.Context
import com.example.tvyg.epg.EpgRepository
import com.example.tvyg.epg.EpgStore
import com.example.tvyg.m3u.ChannelStore
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.LoadedPlaylist
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Playlist
import com.example.tvyg.m3u.PlaylistLoader
import com.example.tvyg.m3u.PlaylistRepository
import com.example.tvyg.m3u.Section
import com.example.tvyg.m3u.categoryNamesByPopularity
import com.example.tvyg.parental.ParentalControl
import com.example.tvyg.tmdb.MetadataEnricher
import com.example.tvyg.tmdb.MovieMetadataStore
import com.example.tvyg.tmdb.TmdbMetadata
import com.example.tvyg.xuper.XuperLiveChannel
import com.example.tvyg.xuper.XuperPlugin
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuperpro.XuperProPlugin
import com.example.tvyg.xuperpro.XuperProProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Qué subconjunto de la lista se está mirando.
 *
 * Sustituye a los índices de chip que usaba antes la rejilla: cada pantalla
 * ordena sus chips y sus pestañas como quiere, y lo único que comparten es esto.
 */
sealed interface ChannelFilter {
    data object All : ChannelFilter
    data object Favorites : ChannelFilter
    data object Recents : ChannelFilter
    data class Category(val name: String) : ChannelFilter
}

/**
 * [inFilter] es el subconjunto completo, sin aplicar el texto de búsqueda: es lo
 * que recibe el panel del reproductor, que tiene su propio buscador. [items] es
 * además lo que pasa el filtro de texto, ya listo para pintar.
 */
data class FilterResult(
    val inFilter: List<M3uChannel>,
    val items: List<ChannelItem>
)

/**
 * La tubería de contenido de una sección: qué listas hay, cuál está elegida, sus
 * canales, sus categorías y su guía EPG.
 *
 * No sabe nada de vistas. Existe porque la rejilla de películas y series y la
 * pantalla de TV en vivo necesitan exactamente lo mismo pero lo pintan distinto,
 * y esta parte —descarga, caché, cruce con la guía y filtrado fuera del hilo
 * principal— es la que no conviene tener escrita dos veces.
 */
class ChannelCatalog(context: Context, val section: Section) {

    private val appContext = context.applicationContext

    val repository = PlaylistRepository(appContext, section)
    val favorites = FavoritesRepository.get(appContext, section)
    val recents = RecentsRepository.get(appContext, section)

    private val loader = PlaylistLoader(appContext, repository, section)
    private val epgRepository by lazy { EpgRepository(appContext) }
    private val xuper by lazy { XuperPlugin(appContext) }
    private val xuperPro by lazy { XuperProPlugin(appContext) }

    /** Metadata TMDB persistida, solo tiene sentido en secciones VOD. */
    private val metadataStore = MovieMetadataStore(appContext)
    val enricher = MetadataEnricher(store = metadataStore, section = section)

    /** Metadata TMDB de una película concreta, para abrir su detalle. */
    fun metadataFor(url: String): TmdbMetadata? = metadataStore.get(url)

    var playlists: List<Playlist> = emptyList()
        private set
    var selectedIndex: Int = 0

    var allChannels: List<M3uChannel> = emptyList()
        private set
    var categories: List<String> = emptyList()
        private set
    var categoryPreferences: CategoryPreferences? = null
        private set

    // ----------------------------------------------------------------- Listas

    /** Relee las fuentes disponibles y deja seleccionada la que estuviera activa. */
    fun refreshPlaylists() {
        playlists = repository.availablePlaylists()

        val selectedId = repository.getSelectedPlaylistId()
        selectedIndex = playlists.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    }

    fun selectedPlaylist(): Playlist? = playlists.getOrNull(selectedIndex)

    fun playlistTitle(): String = selectedPlaylist()?.name.orEmpty()

    /** Las preferencias de categorías son de una lista concreta, no de la sección. */
    fun bindPreferences(playlist: Playlist) {
        categoryPreferences = CategoryPreferences(appContext, section, playlist.id)
    }

    // ---------------------------------------------------------------- Canales

    /**
     * Descarga (o lee de la caché) la lista y se queda con sus canales.
     *
     * Guardarlos aquí y no en quien llama es deliberado: si fueran dos pasos, una
     * pantalla podría descargar y olvidarse de guardar, y se quedaría vacía sin
     * que nada fallase.
     */
    suspend fun load(playlist: Playlist, forceDownload: Boolean): LoadedPlaylist {
        val loaded = withContext(Dispatchers.IO) { loader.load(playlist, forceDownload) }
        setChannels(loaded.channels)
        return loaded
    }

    suspend fun readCache(playlist: Playlist): String? =
        withContext(Dispatchers.IO) { repository.readCache(playlist) }

    /**
     * Sustituye los canales por la lista inicial de Xuper, con sus categorías ya
     * guardadas si las hay.
     *
     * La URL envuelta (`xuperlive:`) conserva una identidad estable para
     * favoritos y recientes aunque la emisión se firme de nuevo al abrirla. Si
     * falla, la excepción sube a la pantalla y la lista IPTV no se toca: el
     * usuario puede elegirla desde «Listas».
     */
    suspend fun loadXuperLive(force: Boolean = false): LoadedPlaylist {
        if (section != Section.LIVE) return LoadedPlaylist(emptyList())

        val live = withContext(Dispatchers.IO) { xuper.liveChannels(force) }
        val channels = xuperChannels(live)
        setChannels(channels)
        return LoadedPlaylist(channels)
    }

    /**
     * Completa en segundo plano las categorías de los canales de Xuper.
     *
     * Recorrer las 37 columnas del portal tarda medio minuto: bloquear con eso la
     * primera pantalla sería peor que enseñar los canales ya y rellenar el menú
     * lateral según llegan. [onProgress] se llama con cada avance y al final.
     */
    suspend fun enrichXuperLive(
        onProgress: (List<M3uChannel>) -> Unit = {}
    ): List<M3uChannel> {
        if (section != Section.LIVE) return emptyList()

        return withContext(Dispatchers.IO) {
            val live = xuper.enrichLiveCategories { snapshot ->
                val channels = xuperChannels(snapshot)
                withContext(Dispatchers.Main) {
                    setChannels(channels)
                    onProgress(channels)
                }
            }
            xuperChannels(live)
        }
    }

    /** Traduce el resultado del portal a la identidad estable que usa la app. */
    private fun xuperChannels(live: List<XuperLiveChannel>): List<M3uChannel> {
        val fallbackGroup = appContext.getString(R.string.xuper_default_group)
        return live.mapIndexed { index, channel ->
            val groups = channel.groups.filter(String::isNotBlank).distinct()
            M3uChannel(
                name = channel.title,
                url = XuperProtocol.wrapLive(channel.code),
                logo = channel.logo,
                group = groups.firstOrNull() ?: fallbackGroup,
                number = channel.number.takeIf { it > 0 } ?: index + 1,
                groups = groups
            )
        }
    }

    /** Equivalente a [loadXuperLive] para la fuente adicional Xuper Pro. */
    suspend fun loadXuperProLive(force: Boolean = false): LoadedPlaylist {
        if (section != Section.LIVE) return LoadedPlaylist(emptyList())

        val live = withContext(Dispatchers.IO) { xuperPro.liveChannels(force) }
        val channels = xuperProChannels(live)
        setChannels(channels)
        return LoadedPlaylist(channels)
    }

    /** Completa en segundo plano las categorías de Xuper Pro. */
    suspend fun enrichXuperProLive(
        onProgress: (List<M3uChannel>) -> Unit = {}
    ): List<M3uChannel> {
        if (section != Section.LIVE) return emptyList()

        return withContext(Dispatchers.IO) {
            val live = xuperPro.enrichLiveCategories { snapshot ->
                val channels = xuperProChannels(snapshot)
                withContext(Dispatchers.Main) {
                    setChannels(channels)
                    onProgress(channels)
                }
            }
            xuperProChannels(live)
        }
    }

    /** Traduce Xuper Pro a la identidad estable con prefijo propio. */
    private fun xuperProChannels(live: List<XuperLiveChannel>): List<M3uChannel> {
        val fallbackGroup = appContext.getString(R.string.xuper_pro_default_group)
        return live.mapIndexed { index, channel ->
            val groups = channel.groups.filter(String::isNotBlank).distinct()
            M3uChannel(
                name = channel.title,
                url = XuperProProtocol.wrapLive(channel.code),
                logo = channel.logo,
                group = groups.firstOrNull() ?: fallbackGroup,
                number = channel.number.takeIf { it > 0 } ?: index + 1,
                groups = groups
            )
        }
    }

    /**
     * Enriquece las películas (solo VOD) con datos de TMDB y repinta llamando a
     * [onItemComplete] por cada una. La pantalla lanza esto en segundo plano.
     */
    suspend fun enrichChannels(
        onItemComplete: (done: Int, total: Int) -> Unit
    ) {
        if (!section.isVod || allChannels.isEmpty()) return
        enricher.enrich(allChannels, onItemComplete)
    }

    /** Guarda los canales y devuelve las categorías ya ordenadas por preferencias. */
    private fun setChannels(channels: List<M3uChannel>): List<String> {
        allChannels = channels
        return rebuildCategories()
    }

    /** Recalcula los chips tras ocultar o fijar, sin volver a descargar la lista. */
    fun rebuildCategories(): List<String> {
        val available = availableCategories()
        categories = categoryPreferences?.arrange(available) ?: available
        return categories
    }

    /**
     * Todas las categorías presentes en la lista, incluidas las ocultas.
     * Se ordenan por cantidad de canales (las más pobladas primero) en
     * lugar de alfabéticamente: las categorías grandes suelen ser las que
     * el usuario busca con más frecuencia.
     */
    fun availableCategories(): List<String> = categoryNamesByPopularity(allChannels)

    /**
     * Canales que pueden mostrarse con el control parental en el estado actual.
     *
     * Bloqueado no significa solo ocultar la categoría «18+»: sus canales
     * tampoco pueden aparecer en «Todos», favoritos, recientes ni en el
     * buscador, porque bastaría con buscarlos por nombre para saltarse el PIN.
     */
    fun visibleChannels(includeAdult: Boolean): List<M3uChannel> =
        if (includeAdult) allChannels else allChannels.filterNot(ParentalControl::isAdultChannel)

    fun visibleChannelCount(includeAdult: Boolean): Int =
        visibleChannels(includeAdult).size

    /** Deja el catálogo vacío sin pasar por el filtrado, para los estados de error. */
    fun clear() {
        allChannels = emptyList()
        categories = emptyList()
        ChannelStore.set(emptyList(), playlistTitle())
    }

    // -------------------------------------------------------------------- EPG

    /**
     * Carga la guía XMLTV que declara la lista: el `url-tvg` de la cabecera en un
     * M3U, o `xmltv.php` en una cuenta Xtream.
     *
     * @return true si hay guía nueva y la pantalla debería repintarse.
     */
    suspend fun loadGuide(playlistId: String, epgUrl: String?): Boolean {
        if (epgUrl == null || allChannels.isEmpty()) {
            EpgStore.clear()
            return false
        }
        if (EpgStore.isLoadedFor(playlistId)) return true

        val wantedIds = allChannels.mapNotNull { it.tvgId.takeIf(String::isNotBlank) }.toSet()
        if (wantedIds.isEmpty()) {
            // Sin tvg-id no hay forma de cruzar la guía con los canales.
            EpgStore.clear()
            return false
        }

        val guide = withContext(Dispatchers.IO) { epgRepository.load(epgUrl, wantedIds) }
        if (guide.isEmpty) return false

        EpgStore.set(guide, playlistId)
        return true
    }

    // --------------------------------------------------------------- Filtrado

    /**
     * Filtra por categoría y texto fuera del hilo principal: una lista IPTV puede
     * traer miles de canales y el buscador dispara en cada tecla.
     *
     * @param playingUrl canal que está sonando, para que la fila salga marcada.
     * @param includeAdult si el control parental está desbloqueado en esta sesión.
     */
    suspend fun filter(
        query: String,
        filter: ChannelFilter,
        playingUrl: String? = null,
        includeAdult: Boolean = true
    ): FilterResult = withContext(Dispatchers.Default) {
        val source = visibleChannels(includeAdult)
        val inFilter = when (filter) {
            ChannelFilter.All -> source
            ChannelFilter.Favorites -> source.filter { favorites.isFavorite(it) }
            ChannelFilter.Recents -> recents.filter(source)
            is ChannelFilter.Category -> source.filter { it.belongsTo(filter.name) }
        }

        val matching = if (query.isEmpty()) {
            inFilter
        } else {
            inFilter.filter { channel ->
                val matchesName = channel.name.contains(query, ignoreCase = true) ||
                        channel.allGroups.any { it.contains(query, ignoreCase = true) }
                // El buscador también entiende el título enriquecido de TMDB, así
                // una serie/película con un nombre distinto al de la lista se
                // encuentra igualmente (como una búsqueda en línea).
                val metaTitle = metadataStore.get(channel.url)?.title.orEmpty()
                matchesName || metaTitle.contains(query, ignoreCase = true)
            }
        }

        val guide = EpgStore.guide
        val now = System.currentTimeMillis()

        FilterResult(
            inFilter = inFilter,
            items = matching.map { channel ->
                ChannelItem(
                    channel = channel,
                    isFavorite = favorites.isFavorite(channel),
                    nowPlaying = guide.nowAndNext(channel.tvgId, now).now?.title,
                    isPlaying = playingUrl != null && channel.url == playingUrl,
                    metadata = if (section.isVod) metadataStore.get(channel.url) else null
                )
            }
        )
    }

    /** El panel del reproductor recibe el subconjunto entero: allí se busca aparte. */
    fun publishToPlayer(channels: List<M3uChannel>) {
        ChannelStore.set(channels, playlistTitle())
    }
}
