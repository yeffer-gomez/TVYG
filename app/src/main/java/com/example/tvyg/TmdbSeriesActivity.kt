package com.example.tvyg

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.tvyg.backend.BixBackend
import com.example.tvyg.databinding.ActivityTmdbSeriesBinding
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import com.example.tvyg.tmdb.TmdbClient
import com.example.tvyg.tmdb.TmdbGenres
import com.example.tvyg.tmdb.TvSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Catálogo del apartado Series, alimentado por TMDB, con la misma estructura
 * que el de Películas.
 *
 * Con el chip "Todos" y sin búsqueda muestra un **catálogo** premium: fila de
 * chips, carrusel grande "Más vistas" y carruseles por sección/género. Al buscar
 * o elegir un chip se pasa a la rejilla de resultados. Al tocar una tarjeta se
 * abre [TmdbSeriesDetailActivity], que trae la ficha de TMDB y los servidores de
 * reproducción del backend.
 */
class TmdbSeriesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTmdbSeriesBinding
    private lateinit var adapter: MovieCatalogAdapter
    private lateinit var categoryAdapter: CategoryAdapter

    private val tmdb = TmdbClient()

    /** Backend de reproducción: decide qué títulos tienen servidores. */
    private val backend = BixBackend(context = this)

    private var loadJob: Job? = null
    private var searchQuery: String = ""

    /** Skeletons de la primera carga: uno por modo (catálogo / rejilla). */
    private var catalogSkeleton: CatalogSkeletonAdapter? = null
    private var gridSkeleton: GridSkeletonAdapter? = null

    /** Resultados completos cargados de TMDB; los chips filtran sobre ellos. */
    private var currentResults: List<TvSearchResult> = emptyList()

    /** Índice de chip seleccionado. 0 = Todos, 1 = Favoritos, 2 = Recientes. */
    private var selectedChip = 0

    /** Ids de género de los resultados; alimentan las secciones del catálogo. */
    private var genreChips: List<Int> = emptyList()

    /** Cache del resultado TMDB por URL de tarjeta ("tmdb:ID"), para poder
     *  pasar portada/año/valoración/sinopsis al detalle sin otra consulta. */
    private val resultsById = HashMap<String, TvSearchResult>()

    /** Fila de chips del catálogo; la usa el mando para bajar desde la búsqueda. */
    private var categoryRow: RecyclerView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTmdbSeriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (isTelevision()) enterFullscreen()
        applyWindowInsets()
        if (isTelevision()) adaptSearchToTelevision()

        categoryAdapter = CategoryAdapter(
            onSelected = { position -> onChipSelected(position) },
            allowClearSelection = true
        )

        adapter = MovieCatalogAdapter(
            onChipsBind = { row -> bindCategoryRow(row) },
            onToggleFavorite = { channel -> toggleFavorite(channel) },
            onClick = { channel -> openDetail(channel) }
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        binding.searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                scheduleSearch()
            }
        })

        binding.retryButton.setOnClickListener { load() }
        load()
    }

    /**
     * El título no puede quedar bajo la status bar: la barra superior recibe el
     * inset superior como padding y la rejilla el inferior (+ el padding propio).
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

    /** Engancha el [CategoryAdapter] compartido a la fila de chips del catálogo. */
    private fun bindCategoryRow(row: RecyclerView) {
        categoryRow = row
        row.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        row.adapter = categoryAdapter
    }

    /**
     * Con mando, el campo de búsqueda no debe atrapar la cruceta: un `EditText`
     * consume las flechas para mover el cursor y desde ahí no se llegaba a las
     * tarjetas. DOWN salta a la fila de chips o a la primera tarjeta, UP no
     * hace nada y OK abre el teclado en pantalla (que no sale solo al enfocar).
     */
    private fun adaptSearchToTelevision() {
        val field = binding.searchEditText
        field.showSoftInputOnFocus = false
        field.setOnKeyListener { view, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when {
                keyCode.isCenterKey() -> {
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    hideKeyboard(view)
                    focusFirstCatalogItem()
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_UP -> true
                else -> false
            }
        }
    }

    /** Primer elemento navegable: el chip "Todos" o, si no está, la primera tarjeta. */
    private fun focusFirstCatalogItem(): Boolean {
        val row = categoryRow
        if (row != null && row.isAttachedToWindow) {
            row.layoutManager?.findViewByPosition(0)?.let { if (it.requestFocus()) return true }
        }
        return binding.recyclerView.layoutManager?.findViewByPosition(0)?.requestFocus() == true
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    /** Teclas de "aceptar" del mando: centro, OK o el botón A de algunos mandos. */
    private fun Int.isCenterKey(): Boolean =
        this == KeyEvent.KEYCODE_DPAD_CENTER ||
            this == KeyEvent.KEYCODE_ENTER ||
            this == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            this == KeyEvent.KEYCODE_BUTTON_A

    private fun onChipSelected(position: Int) {
        // La fila muestra Todos (0), Favoritos (1) y Recientes (2); -1 =
        // deseleccionado (volver al catálogo completo, que es también "Todos").
        selectedChip = when (position) {
            -1 -> 0
            0 -> 0
            1 -> 1
            else -> 2
        }
        binding.recyclerView.scrollToPosition(0)
        render()
    }

    /**
     * Reconstruye los chips de la fila bajo la lupa: "Todos", "Favoritos" y
     * "Recientes". Las categorías de género ya no se exponen como filtro;
     * [genreChips] se conserva para las secciones del catálogo.
     */
    private fun submitChips(results: List<TvSearchResult>) {
        genreChips = results.asSequence()
            .flatMap { it.genreIds.asSequence() }
            .distinct()
            .toList()
        val chips = listOf(
            getString(R.string.all_categories),
            getString(R.string.favorites),
            getString(R.string.recents)
        )
        // Al cambiar la consulta se vuelve al catálogo: "Todos" activo.
        selectedChip = 0
        categoryAdapter.submit(chips, 0)
    }

    /** Tarjetas según el chip, sin efectos laterales (los gestiona [render]). */
    private fun computeFiltered(): List<ChannelItem> {
        val base = when (selectedChip) {
            1 -> favoriteItems()
            2 -> recentItems()
            else -> currentResults.map { it.toChannelItem() }
        }
        if (searchQuery.isBlank()) return base
        // Buscando, los chips filtran sobre ese texto como hace "Todos".
        return base.filter { it.channel.name.contains(searchQuery, ignoreCase = true) }
    }

    /** Los favoritos guardados, con rating fresco si están en la lista cargada. */
    private fun favoriteItems(): List<ChannelItem> {
        val byUrl = currentResults.associateBy { "tmdb:${it.id}" }
        return FavoritesRepository.get(this, Section.SERIES).channels().mapNotNull { ch ->
            val result = byUrl[ch.url]
            val channel = resolveItemChannel(ch, result) ?: return@mapNotNull null
            ChannelItem(channel, isFavorite = true, rating = result?.voteAverage ?: 0.0)
        }
    }

    /** Los que ya se han reproducido, con su estado de favorito. */
    private fun recentItems(): List<ChannelItem> {
        val favorites = FavoritesRepository.get(this, Section.SERIES)
        val byUrl = currentResults.associateBy { "tmdb:${it.id}" }
        return RecentsRepository.get(this, Section.SERIES).channels().mapNotNull { ch ->
            val result = byUrl[ch.url]
            val channel = resolveItemChannel(ch, result) ?: return@mapNotNull null
            ChannelItem(channel, isFavorite = favorites.isFavorite(ch), rating = result?.voteAverage ?: 0.0)
        }
    }

    /** Completa el canal guardado con los datos frescos de la lista cargada. */
    private fun resolveItemChannel(ch: M3uChannel, result: TvSearchResult?): M3uChannel? {
        if (result != null) {
            return M3uChannel(
                name = result.name,
                url = ch.url,
                logo = ch.logo.ifBlank {
                    if (result.posterPath.isNullOrBlank()) ""
                    else "https://image.tmdb.org/t/p/w500${result.posterPath}"
                },
                group = ch.group.ifBlank { result.year().takeIf { it > 0 }?.toString().orEmpty() }
            )
        }
        // Sin datos de TMDB solo se puede pintar lo que se guardó al marcar/ver.
        if (ch.name.isBlank() && ch.logo.isBlank()) return null
        return ch
    }

    /**
     * Modo catálogo: sin texto de búsqueda y sin chip activo. El resto de casos
     * (buscando o con "Favoritos"/"Recientes") pintan la rejilla.
     */
    private fun catalogMode(): Boolean = searchQuery.isBlank() && selectedChip == 0

    /** Modo pintado la última vez en [render]; null = primera vez. */
    private var lastCatalogMode: Boolean? = null

    /** Vuelca el modo actual (catálogo o rejilla) al RecyclerView. */
    private fun render() {
        val catalog = catalogMode()

        val layoutManager: RecyclerView.LayoutManager =
            if (catalog) {
                LinearLayoutManager(this)
            } else {
                GridLayoutManager(this, gridColumns()).apply {
                    // La fila de chips (posición 0) siempre ocupa el ancho
                    // completo; el resto son celdas de la rejilla.
                    spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                        override fun getSpanSize(position: Int): Int =
                            if (position == 0) spanCount else 1
                    }
                }
            }
        val side = if (catalog) 0 else resources.getDimensionPixelSize(R.dimen.grid_padding_horizontal)
        binding.recyclerView.setPadding(
            side,
            binding.recyclerView.paddingTop,
            side,
            binding.recyclerView.paddingBottom
        )

        val modeChanged = lastCatalogMode?.let { it != catalog } ?: true
        lastCatalogMode = catalog
        binding.recyclerView.layoutManager = layoutManager
        if (modeChanged) {
            // ¡Cambio de modo! Hay que descartar todas las vistas viejas
            // (incluidos los carruseles anidados del catálogo) antes de
            // re-layout; si no, los pósters ya reciclados quedan flotando
            // sobre las filas nuevas y los chips se aprietan a una columna.
            binding.recyclerView.swapAdapter(adapter, true)
        }

        val items = if (catalog) buildCatalogItems() else buildGridItems(computeFiltered())
        adapter.submit(items)

        val onlyChips = items.size == 1 && items.first() is MovieCatalogAdapter.Item.Chips
        if (onlyChips) {
            binding.emptyTitle.text = when {
                selectedChip == 1 -> getString(R.string.no_favorites)
                selectedChip == 2 -> getString(R.string.no_recents)
                else -> getString(R.string.no_results)
            }
            binding.emptySubtitle.text = getString(R.string.no_results_hint)
            binding.emptyState.visibility = View.VISIBLE
            binding.retryButton.visibility = View.GONE
        } else {
            binding.emptyState.visibility = View.GONE
        }
    }

    /** Fila de chips + carrusel grande + carruseles de sección y género. */
    private fun buildCatalogItems(): List<MovieCatalogAdapter.Item> {
        val items = mutableListOf<MovieCatalogAdapter.Item>(MovieCatalogAdapter.Item.Chips)
        if (currentResults.isEmpty()) return items

        items += MovieCatalogAdapter.Item.Hero(
            getString(R.string.movie_section_most_viewed),
            currentResults.sortedByDescending { it.voteAverage }
                .take(HERO_SIZE)
                .map { it.toHeroItem() }
        )
        items += MovieCatalogAdapter.Item.Section(
            getString(R.string.movie_section_new_releases),
            currentResults.sortedByDescending { it.year() }
                .take(SECTION_SIZE)
                .map { it.toChannelItem() }
        )
        items += MovieCatalogAdapter.Item.Section(
            getString(R.string.movie_section_top_rated),
            currentResults.sortedByDescending { it.voteAverage }
                .take(SECTION_SIZE)
                .map { it.toChannelItem() }
        )
        for (genreId in genreChips) {
            val name = TmdbGenres.namesFor(listOf(genreId)).firstOrNull() ?: continue
            val titles = currentResults.filter { genreId in it.genreIds }
                .sortedByDescending { it.voteAverage }
                .take(SECTION_SIZE)
            if (titles.size < MIN_SECTION_TITLES) continue
            items += MovieCatalogAdapter.Item.Section(name, titles.map { it.toChannelItem() })
        }
        return items
    }

    /** Fila de chips + tarjetas de resultados para la modalidad de rejilla. */
    private fun buildGridItems(filtered: List<ChannelItem>): List<MovieCatalogAdapter.Item> =
        buildList {
            add(MovieCatalogAdapter.Item.Chips)
            filtered.forEach { add(MovieCatalogAdapter.Item.Grid(it)) }
        }

    private fun scheduleSearch() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            load()
        }
    }

    private fun load() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            setLoading(true)
            try {
                val results = withContext(Dispatchers.IO) {
                    val fetched = if (searchQuery.isBlank()) {
                        tmdb.popularTv()
                    } else {
                        tmdb.searchTv(searchQuery)
                    }
                    // Solo se muestran series que existen en el servidor (tienen
                    // servidores de reproducción), también via su título original.
                    val available = backend.availableSeriesTitles(
                        fetched.map { it.name },
                        fetched.map { it.originalName }
                    ).toSet()
                    fetched.filter { it.name in available }
                }
                if (!isFinishing) {
                    currentResults = results
                    submitChips(results)
                    render()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("TmdbSeriesActivity", "load() failed", e)
                if (!isFinishing) showError()
            } finally {
                if (!isFinishing) setLoading(false)
            }
        }
    }

    private fun showError() {
        binding.emptyState.visibility = View.VISIBLE
        binding.emptyTitle.text = getString(R.string.error_title)
        binding.emptySubtitle.text = getString(R.string.error_check_connection)
        binding.retryButton.visibility = View.VISIBLE
    }

    private fun setLoading(loading: Boolean) {
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) {
            binding.emptyState.visibility = View.GONE
            // El aviso solo cubre la primera carga real; las recargas con datos
            // ya pintados no necesitan tapar la pantalla.
            val firstLoad = currentResults.isEmpty()
            binding.loadingText.visibility = if (firstLoad) View.VISIBLE else View.GONE
            if (firstLoad) showSkeleton()
        } else {
            binding.loadingText.visibility = View.GONE
            hideSkeleton()
        }
    }

    /** Muestra el skeleton del modo (catálogo o rejilla) y arranca el pulso. */
    private fun showSkeleton() {
        binding.recyclerView.layoutManager =
            if (catalogMode()) LinearLayoutManager(this) else GridLayoutManager(this, gridColumns())
        // Limpia la pooled view para que no se mezclen tipos de catálogo y skeleton.
        binding.recyclerView.recycledViewPool.clear()
        val childCount = binding.recyclerView.childCount
        for (i in 0 until childCount) {
            binding.recyclerView.getChildAt(i).alpha = 1f
        }
        if (catalogMode()) {
            if (binding.recyclerView.adapter is CatalogSkeletonAdapter) return
            catalogSkeleton?.stopPulse()
            val skeleton = CatalogSkeletonAdapter()
            catalogSkeleton = skeleton
            binding.recyclerView.adapter = skeleton
            skeleton.startPulse(binding.recyclerView)
        } else {
            if (binding.recyclerView.adapter is GridSkeletonAdapter) return
            gridSkeleton?.stopPulse()
            val skeleton = GridSkeletonAdapter()
            gridSkeleton = skeleton
            binding.recyclerView.adapter = skeleton
            skeleton.startPulse(binding.recyclerView)
        }
    }

    /** Vuelve al adaptador real (catálogo o rejilla) y corta la animación. */
    private fun hideSkeleton() {
        // El pulso debe cortarse SIEMPRE, aunque render() ya haya cambiado el
        // adaptador; si no, el animator sigue oscureciendo la lista real.
        catalogSkeleton?.stopPulse()
        gridSkeleton?.stopPulse()
        catalogSkeleton = null
        gridSkeleton = null
        // Restaura el alpha por si el pulso canceló a media animación y las
        // vistas se reciclan (la vista conserva su alpha al reciclarse).
        val childCount = binding.recyclerView.childCount
        for (i in 0 until childCount) {
            binding.recyclerView.getChildAt(i).alpha = 1f
        }
        if (binding.recyclerView.adapter !== adapter) {
            // Descarta ViewHolders de skeleton que aún vivan en la pooled view.
            binding.recyclerView.recycledViewPool.clear()
            binding.recyclerView.adapter = adapter
        }
    }

    private fun toggleFavorite(channel: M3uChannel) {
        FavoritesRepository.get(this, Section.SERIES).toggle(channel)
        // En el chip de Favoritos, desmarcar quita la tarjeta de la lista; en el
        // resto solo se actualiza la estrella. Reconstruir cubre ambos casos.
        render()
    }

    private fun openDetail(channel: M3uChannel) {
        val tmdbId = channel.url.removePrefix("tmdb:").toLongOrNull() ?: return
        val result = resultsById[channel.url]
        val intent = Intent(this, TmdbSeriesDetailActivity::class.java)
        intent.putExtra(TmdbSeriesDetailActivity.EXTRA_TMDB_ID, tmdbId)
        intent.putExtra(TmdbSeriesDetailActivity.EXTRA_NAME, result?.name ?: channel.name)
        intent.putExtra(
            TmdbSeriesDetailActivity.EXTRA_ORIGINAL_NAME,
            result?.originalName.orEmpty()
        )
        intent.putExtra(TmdbSeriesDetailActivity.EXTRA_POSTER, channel.logo)
        if (result != null) {
            intent.putExtra(TmdbSeriesDetailActivity.EXTRA_YEAR, result.year())
            intent.putExtra(TmdbSeriesDetailActivity.EXTRA_RATING, result.voteAverage)
            intent.putExtra(TmdbSeriesDetailActivity.EXTRA_OVERVIEW, result.overview.orEmpty())
            intent.putExtra(
                TmdbSeriesDetailActivity.EXTRA_BACKDROP,
                result.backdropPath?.takeIf { it.isNotBlank() }
                    ?.let { "https://image.tmdb.org/t/p/w1280$it" }
                    .orEmpty()
            )
        }
        startActivity(intent)
    }

    private fun gridColumns(): Int {
        val itemWidthDp = 130
        return (resources.configuration.screenWidthDp / itemWidthDp).coerceIn(2, 8)
    }

    /** Convierte un resultado de TMDB en una tarjeta de la rejilla. */
    private fun TvSearchResult.toChannelItem(): ChannelItem {
        val channel = M3uChannel(
            name = name,
            url = "tmdb:${id}",
            logo = if (posterPath.isNullOrBlank()) "" else "https://image.tmdb.org/t/p/w500$posterPath",
            group = firstAirDate?.takeIf { it.length >= 4 }?.take(4).orEmpty()
        )
        resultsById[channel.url] = this
        val isFavorite = FavoritesRepository.get(this@TmdbSeriesActivity, Section.SERIES)
            .isFavorite(channel)
        return ChannelItem(channel, isFavorite = isFavorite, rating = voteAverage)
    }

    /** Tarjeta hero: portada ancha (backdrop) con su rating y favorito. */
    private fun TvSearchResult.toHeroItem(): ChannelItem {
        val item = toChannelItem()
        if (backdropPath.isNullOrBlank()) return item
        val backdrop = "https://image.tmdb.org/t/p/w1280$backdropPath"
        return item.copy(channel = item.channel.copy(logo = backdrop))
    }

    private fun TvSearchResult.year(): Int =
        firstAirDate?.takeIf { it.length >= 4 }?.take(4)?.toIntOrNull() ?: 0

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 250L

        /** Tamaños de los carruseles del catálogo. */
        private const val HERO_SIZE = 12
        private const val SECTION_SIZE = 10

        /** Las secciones de género con menos títulos no se pintan. */
        private const val MIN_SECTION_TITLES = 4
    }
}