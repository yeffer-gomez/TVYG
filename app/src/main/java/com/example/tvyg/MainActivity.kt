package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.appbar.AppBarLayout
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.tvyg.databinding.ActivityMainBinding
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.PlaylistLoader
import com.example.tvyg.m3u.Section
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Rejilla de una sección: muestra el contenido por categorías y lo envía al
 * reproductor o, en Series, al detalle de la serie.
 *
 * La gestión de listas vive en [PlaylistManagerDelegate] y la descarga y el
 * filtrado en [ChannelCatalog]; aquí solo queda pintar. TV en vivo tiene su
 * propia pantalla ([LiveTvActivity]) y usa esos mismos dos colaboradores.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var catalog: ChannelCatalog
    private lateinit var playlistManager: PlaylistManagerDelegate
    private lateinit var section: Section
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var categoryAdapter: CategoryAdapter

    private var selectedCategory = 0
    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var epgJob: Job? = null
    private var enrichJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        section = Section.fromKey(intent.getStringExtra(EXTRA_SECTION))
        catalog = ChannelCatalog(this, section)
        playlistManager = PlaylistManagerDelegate(this, catalog, ManagerHost())

        channelAdapter = ChannelAdapter(
            itemLayout = itemLayout(),
            onToggleFavorite = { channel -> toggleFavorite(channel) },
            onClick = { channel -> openChannel(channel) }
        )
        binding.recyclerView.layoutManager = GridLayoutManager(this, gridColumns())
        binding.recyclerView.adapter = channelAdapter

        categoryAdapter = CategoryAdapter(
            onSelected = { position ->
                selectedCategory = position
                scheduleFilter(delayMs = 0, focusFirstItem = true)
            },
            onLongPress = { position -> togglePinnedCategory(position) }
        )
        binding.categoryRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.categoryRecyclerView.adapter = categoryAdapter

        setupListeners()
        adaptToTelevision()
        loadPlaylists()
    }

    /**
     * Favoritos y recientes se comparten con el reproductor: al volver de él hay
     * que repintar, porque su estado viaja dentro de cada [ChannelItem].
     */
    override fun onResume() {
        super.onResume()
        if (catalog.allChannels.isNotEmpty()) {
            scheduleFilter(delayMs = 0, focusFirstItem = false)
        }
    }

    /**
     * En TV manda el mando: la barra superior deja de plegarse (con D-pad no hay
     * gesto de scroll que la devuelva) y el foco arranca en la rejilla, no en el
     * buscador, para que no salte el teclado en pantalla al entrar.
     */
    private fun adaptToTelevision() {
        if (!isTelevision()) return

        for (index in 0 until binding.appBarLayout.childCount) {
            val child = binding.appBarLayout.getChildAt(index)
            (child.layoutParams as? AppBarLayout.LayoutParams)?.scrollFlags = 0
        }
        binding.recyclerView.requestFocus()
    }

    /**
     * El contenido empieza justo bajo el inset del sistema: la barra superior
     * recibe el inset como padding y la rejilla el de la barra de navegación.
     */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.appBarLayout) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingLeft, systemBars.top, view.paddingRight, view.paddingBottom)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.recyclerView) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                systemBars.bottom + resources.getDimensionPixelSize(R.dimen.grid_bottom_padding)
            )
            insets
        }
    }

    private fun setupListeners() {
        binding.filterButton.setOnClickListener { playlistManager.showMenu(it) }
        binding.retryButton.setOnClickListener { loadSelected(forceDownload = true) }

        binding.searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                scheduleFilter(delayMs = SEARCH_DEBOUNCE_MS, focusFirstItem = false)
            }
        })
    }

    /** Lo que el gestor de listas necesita avisar cuando algo cambia. */
    private inner class ManagerHost : PlaylistManagerDelegate.Host {
        override fun onPlaylistsChanged() = loadPlaylists()

        override fun onPlaylistSelected(index: Int) {
            catalog.selectedIndex = index
            catalog.repository.setSelectedPlaylistId(catalog.selectedPlaylist()?.id)
            loadSelected(forceDownload = false)
        }

        override fun onRefreshRequested() = loadSelected(forceDownload = true)

        override fun onCategoryOrderChanged() = reapplyCategoryOrder()
    }

    // ---------------------------------------------------------------- Listas

    private fun loadPlaylists() {
        catalog.refreshPlaylists()
        loadSelected(forceDownload = false)
    }

    // -------------------------------------------------------------- Canales

    private fun loadSelected(forceDownload: Boolean) {
        loadJob?.cancel()
        filterJob?.cancel()
        // Una guía a medio cargar es de la lista anterior y ya no sirve.
        epgJob?.cancel()
        enrichJob?.cancel()
        hideEnrichStatus()

        val playlist = catalog.selectedPlaylist()
        if (playlist == null) {
            showNoPlaylistState()
            return
        }
        // Las series con temporadas y episodios solo existen en un portal Xtream.
        if (section.requiresXtream && !playlist.isXtream) {
            clearChannels()
            showEmptyState(
                getString(R.string.series_need_xtream),
                getString(R.string.series_need_xtream_hint),
                showRetry = false
            )
            return
        }

        catalog.bindPreferences(playlist)

        loadJob = lifecycleScope.launch {
            setLoading(true)
            showStatus(getString(R.string.status_loading, playlist.name))
            try {
                // Sin red y sin caché no tiene sentido esperar los 20 s del timeout.
                if (!hasNetwork() && !playlist.isLocalFile && catalog.readCache(playlist) == null) {
                    clearChannels()
                    showEmptyState(
                        getString(R.string.no_connection),
                        getString(R.string.no_connection_hint),
                        showRetry = true
                    )
                    showStatus(getString(R.string.no_connection))
                    return@launch
                }

                val loaded = catalog.load(playlist, forceDownload)
                showChannels()
                loadGuide(playlist.id, loaded.epgUrl)
                enrichMovies()

                if (loaded.channels.isEmpty()) {
                    showEmptyState(
                        getString(R.string.status_empty),
                        getString(R.string.empty_check_url),
                        showRetry = true
                    )
                }
            } catch (e: Exception) {
                clearChannels()
                showEmptyState(
                    getString(R.string.error_title),
                    e.message ?: getString(R.string.error_unknown),
                    showRetry = true
                )
                showStatus(getString(R.string.status_error_short))
            } finally {
                setLoading(false)
            }
        }
    }

    private fun showNoPlaylistState() {
        setLoading(false)
        hideStatus()
        clearChannels()
        showEmptyState(
            getString(R.string.no_playlists),
            getString(R.string.no_playlists_hint),
            showRetry = false
        )
    }

    /** Deja la pantalla vacía sin pasar por el filtrado, para los estados de error. */
    private fun clearChannels() {
        catalog.clear()
        categoryAdapter.submit(emptyList(), 0)
        channelAdapter.submitList(emptyList())
    }

    private suspend fun showChannels() {
        selectedCategory = 0
        submitChips()

        binding.searchEditText.hint = getString(R.string.search_in, catalog.playlistTitle())
        hideStatus()

        applyFilters(focusFirstItem = true)
    }

    /** El primer chip lleva el total, así el contador no gasta una fila propia. */
    private fun submitChips() {
        val fixedChips = listOf(
            getString(R.string.all_categories_count, catalog.allChannels.size),
            getString(R.string.favorites),
            getString(R.string.recents)
        )
        categoryAdapter.submit(fixedChips + catalog.categories, 0)
        binding.categoryRecyclerView.scrollToPosition(0)
    }

    /**
     * Va por libre: descargar y parsear un XMLTV lleva su tiempo y los canales ya
     * se están viendo. Cuando termina se repinta la rejilla, y DiffUtil solo toca
     * las tarjetas que ganan línea de programa.
     */
    private fun loadGuide(playlistId: String, epgUrl: String?) {
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            if (catalog.loadGuide(playlistId, epgUrl)) {
                scheduleFilter(delayMs = 0, focusFirstItem = false)
            }
        }
    }

    /**
     * Pide a TMDB los pósters y el año de cada película en segundo plano.
     * Mientras tanto se muestra el progreso; al terminar se repinta la rejilla
     * sola (DiffUtil pinta solo las tarjetas que ganan carátula).
     */
    private fun enrichMovies() {
        if (!section.isVod) return
        enrichJob?.cancel()

        enrichJob = lifecycleScope.launch {
            catalog.enrichChannels { done, total ->
                showEnrichStatus(done, total)
            }
            hideEnrichStatus()
            scheduleFilter(delayMs = 0, focusFirstItem = false)
        }
    }

    private fun showEnrichStatus(done: Int, total: Int) {
        binding.statusTextView.text = getString(R.string.status_metadata, done, total)
        binding.statusTextView.visibility = View.VISIBLE
    }

    private fun hideEnrichStatus() {
        binding.statusTextView.visibility = View.GONE
    }

    /**
     * Filtrado con retardo: el buscador dispara en cada tecla y una lista IPTV
     * puede tener miles de canales, así que se espera a que el usuario pare de
     * escribir y el trabajo se hace fuera del hilo principal.
     */
    private fun scheduleFilter(delayMs: Long, focusFirstItem: Boolean) {
        filterJob?.cancel()
        filterJob = lifecycleScope.launch {
            if (delayMs > 0) delay(delayMs)
            applyFilters(focusFirstItem)
        }
    }

    private suspend fun applyFilters(focusFirstItem: Boolean) {
        val query = binding.searchEditText.text.toString().trim()
        val result = catalog.filter(query, currentFilter())

        channelAdapter.submitList(result.items) {
            if (focusFirstItem) focusFirstItemOnTelevision(result.items.isNotEmpty())
        }

        // El panel del reproductor recibe la categoría completa: allí se busca aparte.
        catalog.publishToPlayer(result.inFilter)

        val onlyFavorites = currentFilter() == ChannelFilter.Favorites
        val onlyRecents = currentFilter() == ChannelFilter.Recents

        when {
            result.items.isEmpty() && onlyFavorites && query.isEmpty() ->
                showEmptyState(
                    getString(R.string.no_favorites),
                    getString(R.string.no_favorites_hint),
                    showRetry = false
                )

            result.items.isEmpty() && onlyRecents && query.isEmpty() ->
                showEmptyState(
                    getString(R.string.no_recents),
                    getString(R.string.no_recents_hint),
                    showRetry = false
                )

            result.items.isEmpty() && catalog.allChannels.isNotEmpty() ->
                showEmptyState(
                    getString(R.string.no_results),
                    getString(R.string.no_results_hint),
                    showRetry = false
                )

            result.items.isNotEmpty() -> hideEmptyState()
        }
    }

    // ----------------------------------------------------------- Categorías

    /** Traduce el chip seleccionado al filtro que entiende el catálogo. */
    private fun currentFilter(): ChannelFilter = when (selectedCategory) {
        CHIP_ALL -> ChannelFilter.All
        CHIP_FAVORITES -> ChannelFilter.Favorites
        CHIP_RECENTS -> ChannelFilter.Recents
        else -> catalog.categories.getOrNull(selectedCategory - FIXED_CHIPS)
            ?.let { ChannelFilter.Category(it) }
            ?: ChannelFilter.All
    }

    /** Pulsación larga sobre un chip: lo fija al principio o lo suelta. */
    private fun togglePinnedCategory(position: Int) {
        val category = catalog.categories.getOrNull(position - FIXED_CHIPS) ?: return
        playlistManager.togglePinnedCategory(category)
    }

    /** Recalcula los chips tras ocultar o fijar, sin volver a descargar la lista. */
    private fun reapplyCategoryOrder() {
        catalog.rebuildCategories()

        selectedCategory = 0
        submitChips()

        scheduleFilter(delayMs = 0, focusFirstItem = false)
    }

    // --------------------------------------------------------------- Estado

    /**
     * Al cargar una lista en TV el foco pasa al primer elemento: si se queda en
     * el buscador no hay forma cómoda de bajar a la rejilla con el mando.
     */
    private fun focusFirstItemOnTelevision(hasItems: Boolean) {
        if (!hasItems || !isTelevision()) return
        if (binding.searchEditText.hasFocus()) return

        binding.recyclerView.post {
            binding.recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    /** La línea de estado solo aparece mientras carga o si algo falla. */
    private fun showStatus(text: String) {
        binding.statusTextView.text = text
        binding.statusTextView.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        binding.statusTextView.visibility = View.GONE
    }

    /** [showRetry] solo en fallos que se pueden reintentar, no en "sin resultados". */
    private fun showEmptyState(title: String, subtitle: String, showRetry: Boolean) {
        binding.emptyState.visibility = View.VISIBLE
        binding.emptyTitle.text = title
        binding.emptySubtitle.text = subtitle
        binding.retryButton.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun hideEmptyState() {
        binding.emptyState.visibility = View.GONE
    }

    private fun setLoading(loading: Boolean) {
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) hideEmptyState()
    }

    /** Una serie Xtream abre su detalle; una película o serie M3U, su ficha; lo demás, el reproductor. */
    private fun openChannel(channel: M3uChannel) {
        val seriesId = PlaylistLoader.seriesIdOf(channel)
        if (seriesId != null) {
            openSeries(seriesId, channel)
            return
        }

        if (section.isVod) {
            openMovieDetails(channel)
            return
        }

        catalog.recents.record(channel)
        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, channel.url)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, channel.name)
        // La sección decide los controles (las películas se pausan y adelantan)
        // y de qué favoritos se tira.
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, section.key)
        startActivity(intent)
    }

    /** En Películas la tarjeta abre la ficha, cuyo botón reproduce. */
    private fun openMovieDetails(channel: M3uChannel) {
        val meta = catalog.metadataFor(channel.url)
        val poster = meta?.posterPath?.takeIf { it.isNotBlank() }
            ?.let { "https://image.tmdb.org/t/p/w500" + it }
            ?: channel.logo.takeIf { it.isNotBlank() }
        val backdrop = meta?.backdropPath?.takeIf { it.isNotBlank() }

        val intent = Intent(this, MovieDetailsActivity::class.java)
        intent.putExtra(MovieDetailsActivity.EXTRA_URL, channel.url)
        intent.putExtra(MovieDetailsActivity.EXTRA_NAME, channel.name)
        intent.putExtra(MovieDetailsActivity.EXTRA_TITLE, meta?.title.orEmpty())
        intent.putExtra(MovieDetailsActivity.EXTRA_YEAR, meta?.year ?: 0)
        intent.putExtra(MovieDetailsActivity.EXTRA_RATING, meta?.rating ?: 0.0)
        intent.putExtra(MovieDetailsActivity.EXTRA_GENRES, meta?.genres.orEmpty())
        intent.putExtra(MovieDetailsActivity.EXTRA_OVERVIEW, meta?.overview.orEmpty())
        intent.putExtra(MovieDetailsActivity.EXTRA_POSTER, poster)
        intent.putExtra(MovieDetailsActivity.EXTRA_BACKDROP, backdrop)
        intent.putExtra(MovieDetailsActivity.EXTRA_SECTION, section.key)
        startActivity(intent)
    }

    private fun openSeries(seriesId: String, channel: M3uChannel) {
        val playlist = catalog.selectedPlaylist() ?: return
        val meta = catalog.metadataFor(channel.url)

        val intent = Intent(this, SeriesActivity::class.java)
        intent.putExtra(SeriesActivity.EXTRA_SERIES_ID, seriesId)
        intent.putExtra(SeriesActivity.EXTRA_SERIES_NAME, channel.name)
        intent.putExtra(SeriesActivity.EXTRA_SERIES_COVER, channel.logo)
        intent.putExtra(SeriesActivity.EXTRA_PLAYLIST_ID, playlist.id)
        intent.putExtra(SeriesActivity.EXTRA_META_TITLE, meta?.title.orEmpty())
        intent.putExtra(SeriesActivity.EXTRA_META_YEAR, meta?.year ?: 0)
        intent.putExtra(SeriesActivity.EXTRA_META_RATING, meta?.rating ?: 0.0)
        intent.putExtra(SeriesActivity.EXTRA_META_GENRES, meta?.genres.orEmpty())
        intent.putExtra(SeriesActivity.EXTRA_META_OVERVIEW, meta?.overview.orEmpty())
        intent.putExtra(SeriesActivity.EXTRA_META_POSTER, meta?.posterPath.orEmpty())
        intent.putExtra(SeriesActivity.EXTRA_META_BACKDROP, meta?.backdropPath.orEmpty())
        startActivity(intent)
    }

    private fun toggleFavorite(channel: M3uChannel) {
        val nowFavorite = catalog.favorites.toggle(channel)
        android.widget.Toast.makeText(
            this,
            if (nowFavorite) R.string.favorite_added else R.string.favorite_removed,
            android.widget.Toast.LENGTH_SHORT
        ).show()

        // Se reconstruye la lista: dentro de "Favoritos" el elemento desaparece y
        // en el resto de categorías DiffUtil repinta solo esa estrella.
        scheduleFilter(delayMs = 0, focusFirstItem = false)
    }

    private fun itemLayout(): Int =
        if (section.isVod) R.layout.item_movie else R.layout.item_channel

    /** Los pósters son más estrechos que los logos, así que caben más por fila. */
    private fun gridColumns(): Int {
        val itemWidthDp = if (section.isVod) 130 else 170
        return (resources.configuration.screenWidthDp / itemWidthDp).coerceIn(2, 8)
    }

    companion object {
        const val EXTRA_SECTION = "section"

        /** Chips fijos delante de las categorías: "Todos", "Favoritos" y "Recientes". */
        private const val CHIP_ALL = 0
        private const val CHIP_FAVORITES = 1
        private const val CHIP_RECENTS = 2
        private const val FIXED_CHIPS = 3

        /** Espera tras la última tecla antes de filtrar. */
        private const val SEARCH_DEBOUNCE_MS = 250L
    }
}
