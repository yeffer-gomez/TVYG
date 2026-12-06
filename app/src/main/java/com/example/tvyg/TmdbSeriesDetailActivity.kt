package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.tvyg.backend.BixBackend
import com.example.tvyg.backend.BixEpisode
import com.example.tvyg.backend.BixSeason
import com.example.tvyg.databinding.ActivityTmdbSeriesDetailBinding
import com.example.tvyg.extract.HttpExtractor
import com.example.tvyg.m3u.ChannelStore
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import com.example.tvyg.tmdb.TmdbClient
import com.example.tvyg.tmdb.TvDetails
import com.example.tvyg.xuper.XuperPlugin
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuperpro.XuperProPlugin
import com.example.tvyg.xuperpro.XuperProProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Detalle de una serie del catálogo TMDB. Muestra la ficha de TMDB (carátula,
 * año, valoración, géneros, sinopsis) y, al consultar el backend, las temporadas
 * con sus episodios. Cada episodio trae su propio servidor (URL + cabeceras), y
 * al tocarlo se siembra [ChannelStore] con ese canal y se abre
 * [ActivityMediaPlayer], que ya resuelve los embeds/hosts vía el extractor.
 */
class TmdbSeriesDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTmdbSeriesDetailBinding
    private lateinit var episodeAdapter: ServerAdapter
    private lateinit var seasonAdapter: CategoryAdapter

    private val tmdb = TmdbClient()
    private val backend = BixBackend(context = this)
    /** XuperPlugin se ofrece como una temporada adicional, sin runtime de plugins.
     *  lazy es imprescindible: durante la inicialización de campos de la Activity
     *  `this` todavía no tiene Context y `applicationContext` es null. */
    private val xuper: XuperPlugin by lazy { XuperPlugin(this) }
    private val xuperPro: XuperProPlugin by lazy { XuperProPlugin(this) }

    /** Temporada ya convertida a filas de la lista (backend Bix o Xuper). */
    private data class SeasonUi(
        val label: String,
        val number: Int,
        val episodes: List<M3uChannel>
    )

    /** Servidor de Xuper ofrecido para cada capítulo, clave = nombre del capítulo. */
    private var xuperServers: Map<String, M3uChannel> = emptyMap()
    private var xuperProServers: Map<String, M3uChannel> = emptyMap()

    /** Placeholder shimmer para las imágenes que siguen cargando. */
    private val shimmer = ShimmerDrawable()

    /** Filas skeleton que cubren la lista de capítulos mientras se consultan. */
    private val listSkeleton = SkeletonAdapter()

    private var tmdbId: Long = 0L
    private var seriesName: String = ""
    private var seriesOriginalName: String = ""
    private var seriesPoster: String = ""
    private var seriesBackdrop: String = ""
    private var seriesYear: Int = 0
    private var seriesRating: Double = 0.0
    private var seriesOverview: String = ""

    /** Temporadas en orden, con sus episodios del backend o de Xuper. */
    private var seasons: List<SeasonUi> = emptyList()

    /** Episodios de la temporada que se está mostrando. */
    private var currentEpisodes: List<M3uChannel> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTmdbSeriesDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (isTelevision()) enterFullscreen()

        // Franja de géneros: es decorativa y no debe robar el foco al mando.
        // HorizontalScrollView se marca enfocable en su constructor y pisa el
        // focusable="false" del layout, así que se desactiva aquí.
        binding.genresChipRow.isFocusable = false

        tmdbId = intent.getLongExtra(EXTRA_TMDB_ID, 0L)
        seriesName = intent.getStringExtra(EXTRA_NAME).orEmpty()
        seriesOriginalName = intent.getStringExtra(EXTRA_ORIGINAL_NAME).orEmpty()
        seriesPoster = intent.getStringExtra(EXTRA_POSTER).orEmpty()
        seriesBackdrop = intent.getStringExtra(EXTRA_BACKDROP).orEmpty()
        seriesYear = intent.getIntExtra(EXTRA_YEAR, 0)
        seriesRating = intent.getDoubleExtra(EXTRA_RATING, 0.0)
        seriesOverview = intent.getStringExtra(EXTRA_OVERVIEW).orEmpty()

        setupLists()
        bindHeader()
        bindFavoriteButton()

        // En TV hay que enfocar algo al abrir la ficha: si no, el mando no
        // responde hasta que el usuario adivina hacia dónde pulsar. Se hace en
        // onWindowFocusChanged porque hasta que la ventana no tiene el foco,
        // requestFocus no marca nada como enfocado. Además el botón se deja
        // enfocar en modo táctil: entrando con un clic, si no, el primer foco
        // no se aplica y la ficha abre sin nada resaltado.
        if (isTelevision()) {
            binding.favoriteButton.isFocusableInTouchMode = true
            tvInitialFocusApplied = false
        }

        if (tmdbId <= 0L) {
            showEmpty(getString(R.string.series_load_failed))
            return
        }

        lifecycleScope.launch {
            loadTmdbDetail()
            loadEpisodes()
        }
    }

    /** Pinta la cabecera con los datos que ya vinieron del catálogo de TMDB. */
    private fun bindHeader() {
        binding.seriesTitle.text = seriesName
        bindHeroImage()

        applyMeta(
            year = seriesYear.takeIf { it > 0 }?.toString(),
            rating = seriesRating
        )

        if (seriesOverview.isNotBlank()) {
            binding.seriesOverview.text = seriesOverview
            binding.seriesOverview.visibility = View.VISIBLE
        } else {
            binding.seriesOverview.visibility = View.GONE
            binding.synopsisLabel.visibility = View.GONE
        }
    }

    /**
     * Rellena las imágenes de la cabecera. En TV se muestra el póster lateral más
     * la portada (backdrop) como fondo; en móvil el hero grande muestra la portada
     * (backdrop), con el póster como respaldo si no hay portada.
     */
    private fun bindHeroImage() {
        if (isTelevision()) {
            if (seriesPoster.isNotBlank()) {
                Glide.with(this)
                    .load(seriesPoster)
                    .placeholder(shimmer)
                    .error(R.drawable.ic_channel_placeholder)
                    .into(binding.seriesCover)
            }
            if (seriesBackdrop.isNotBlank()) {
                binding.seriesBackdrop.visibility = View.VISIBLE
                binding.seriesBackdropScrim.visibility = View.VISIBLE
                Glide.with(this)
                    .load(seriesBackdrop)
                    .placeholder(shimmer)
                    .error(R.color.tv_surface)
                    .into(binding.seriesBackdrop)
            }
        } else {
            val hero = seriesBackdrop.ifBlank { seriesPoster }
            binding.seriesBackdrop.visibility = View.GONE
            binding.seriesBackdropScrim.visibility = View.GONE
            if (hero.isNotBlank()) {
                Glide.with(this)
                    .load(hero)
                    .placeholder(shimmer)
                    .error(R.drawable.ic_channel_placeholder)
                    .into(binding.seriesCover)
            }
        }
    }

    /**
     * Rellena cabecera y metadatos: el rating va como badge junto al título y
     * el año como chip.
     */
    private fun applyMeta(year: String?, rating: Double) {
        val hasYear = !year.isNullOrBlank()
        binding.metaYear.visibility = if (hasYear) View.VISIBLE else View.GONE
        if (hasYear) binding.metaYear.text = year

        binding.metaDuration.visibility = View.GONE

        val hasRating = rating > 0.0
        binding.titleRating.visibility = if (hasRating) View.VISIBLE else View.GONE
        if (hasRating) {
            binding.titleRating.text = String.format("%.1f", rating)
            binding.titleRating.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_star, 0, 0, 0)
            binding.titleRating.compoundDrawables[0]?.mutate()
                ?.setTint(ContextCompat.getColor(this, R.color.tv_star))
        }
    }

    /** Pinta los géneros como chips desplazables (o esconde la fila). */
    private fun bindGenres(names: List<String>) {
        binding.genresRow.removeAllViews()
        val hasGenres = names.isNotEmpty()
        binding.genresLabel.visibility = if (hasGenres) View.VISIBLE else View.GONE
        binding.genresChipRow.visibility = binding.genresLabel.visibility
        if (!hasGenres) return
        for (name in names) {
            val chip = layoutInflater.inflate(R.layout.item_genre_chip, binding.genresRow, false)
                    as TextView
            chip.text = name
            binding.genresRow.addView(chip)
        }
    }

    /** Conecta la pastilla de favoritos: pintar el estado y alternar. */
    private fun bindFavoriteButton() {
        FocusScale.apply(binding.favoriteButton)
        binding.favoriteButton.setOnClickListener { toggleFavorite() }
        refreshFavoriteButton()
    }

    /** El canal sintético con la misma URL ("tmdb:ID") que el catálogo de series. */
    private fun favoriteChannel(): M3uChannel =
        M3uChannel(name = seriesName, url = "tmdb:$tmdbId", logo = seriesPoster)

    private fun toggleFavorite() {
        if (tmdbId <= 0L) return
        val wasFavorite = FavoritesRepository.get(this, Section.SERIES).isFavorite(favoriteChannel())
        FavoritesRepository.get(this, Section.SERIES).toggle(favoriteChannel())
        refreshFavoriteButton()
        Toast.makeText(
            this,
            getString(if (wasFavorite) R.string.favorite_removed else R.string.favorite_added),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun refreshFavoriteButton() {
        val isFavorite = tmdbId > 0L &&
            FavoritesRepository.get(this, Section.SERIES).isFavorite(favoriteChannel())
        binding.favoriteButton.setCompoundDrawablesWithIntrinsicBounds(
            if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
            0, 0, 0
        )
        binding.favoriteButton.text = getString(
            if (isFavorite) R.string.favorite_active else R.string.favorite_inactive
        )
    }

    /** Enriquece la cabecera con el detalle completo de TMDB si la consulta
     *  tiene éxito (géneros, sinopsis completa…). No es imprescindible: la
     *  cabecera ya se pintó a partir de los datos del catálogo. */
    private suspend fun loadTmdbDetail() {
        val details = withContext(Dispatchers.IO) {
            try {
                tmdb.tvDetailsFull(tmdbId)
            } catch (e: Exception) {
                TvDetails(tmdbId)
            }
        }
        if (isFinishing) return

        if (details.name.isNotBlank() && seriesName.isBlank()) {
            binding.seriesTitle.text = details.name
            seriesName = details.name
        }
        if (details.originalName.isNotBlank()) {
            seriesOriginalName = details.originalName
        }
        if (seriesPoster.isBlank()) {
            details.posterPath?.takeIf { it.isNotBlank() }?.let {
                seriesPoster = "https://image.tmdb.org/t/p/w500$it"
            }
        }

        val genres = details.genres.map { it.name }
        bindGenres(genres)

        details.overview?.takeIf { it.isNotBlank() }?.let {
            binding.seriesOverview.text = it
            binding.seriesOverview.visibility = View.VISIBLE
            binding.synopsisLabel.visibility = View.VISIBLE
        }

        if (seriesBackdrop.isBlank()) {
            details.backdropPath?.takeIf { it.isNotBlank() }?.let {
                val size = if (isTelevision()) 300 else 1280
                seriesBackdrop = "https://image.tmdb.org/t/p/w$size$it"
            }
        }
        bindHeroImage()

        val year = details.firstAirDate?.takeIf { it.length >= 4 }?.take(4)
        // Preferir los datos nuevos del detalle; si vienen vacíos (consulta que
        // falló y cayó en el fallback), conservar lo que ya traía la cabecera.
        applyMeta(
            year = year ?: seriesYear.takeIf { it > 0 }?.toString(),
            rating = details.voteAverage.takeIf { it > 0.0 } ?: seriesRating
        )
    }

    private fun setupLists() {
        episodeAdapter = ServerAdapter(
            onClick = { episode -> onEpisodeClicked(episode) }
        )
        binding.episodesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.episodesRecyclerView.adapter = episodeAdapter

        seasonAdapter = CategoryAdapter(onSelected = { position -> showSeason(position) })
        binding.seasonsRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.seasonsRecyclerView.adapter = seasonAdapter
    }

    /** Cambia la lista por filas skeleton mientras se consultan los capítulos. */
    private fun showListSkeleton() {
        binding.emptyText.visibility = View.GONE
        binding.episodesRecyclerView.adapter = listSkeleton
        listSkeleton.startPulse(binding.episodesRecyclerView)
    }

    /** Vuelve al adaptador real (capítulos) y corta el pulso del skeleton. */
    private fun hideListSkeleton() {
        if (binding.episodesRecyclerView.adapter !== episodeAdapter) {
            listSkeleton.stopPulse()
            binding.episodesRecyclerView.adapter = episodeAdapter
        }
    }

    /**
     * Busca las temporadas en Bix y ofrece Xuper como un servidor más de cada
     * capítulo. Xuper deja de ser una temporada aparte: publica una entrada por
     * temporada, se cruzan por número de temporada/capítulo y se guardan sus
     * referencias para el diálogo de servidores de cada episodio.
     */
    private suspend fun loadEpisodes() {
        binding.seriesProgress.visibility = View.VISIBLE
        showListSkeleton()
        try {
            val (uiSeasons, backendFailed) = withContext(Dispatchers.IO) {
                val backendRaw = try {
                    // El backend usa su propio videos_id, no el de TMDB: se
                    // resuelve por título y después se piden las temporadas.
                    val videosId = backend.resolveVideosId(seriesName, seriesOriginalName)
                    val detail = if (videosId != null) backend.seriesDetailById(videosId) else null
                    detail?.seasons?.filter { it.episodes.isNotEmpty() }.orEmpty()
                } catch (e: Exception) {
                    emptyList()
                }
                val xuperSeries = try {
                    xuper.findSeriesSeasons(seriesName, seriesOriginalName, seriesYear)
                } catch (e: Exception) {
                    emptyList()
                }
                val xuperProSeries = try {
                    xuperPro.findSeriesSeasons(seriesName, seriesOriginalName, seriesYear)
                } catch (e: Exception) {
                    emptyList()
                }

                // temporada -> capítulo -> referencia Xuper envuelta para el store.
                val xuperRefs = HashMap<Int, MutableMap<Int, String>>()
                for (series in xuperSeries) {
                    val seasonNumber = series.season ?: continue
                    val byEpisode = xuperRefs.getOrPut(seasonNumber) { HashMap() }
                    for (chapter in series.chapters) {
                        val ref = XuperProtocol.withEpisode(series.ref, chapter.number) ?: series.ref
                        byEpisode[chapter.number] = XuperProtocol.wrap(ref)
                    }
                }
                val xuperProRefs = HashMap<Int, MutableMap<Int, String>>()
                for (series in xuperProSeries) {
                    val seasonNumber = series.season ?: continue
                    val byEpisode = xuperProRefs.getOrPut(seasonNumber) { HashMap() }
                    for (chapter in series.chapters) {
                        val ref = XuperProProtocol.withEpisode(series.ref, chapter.number) ?: series.ref
                        byEpisode[chapter.number] = XuperProProtocol.wrapVod(ref)
                    }
                }

                val servers = HashMap<String, M3uChannel>()
                val serversPro = HashMap<String, M3uChannel>()
                val backendSeasons = backendRaw.mapIndexed { index, season ->
                    val seasonNumber = season.seasonNumber(index)
                    val episodes = season.episodes.map { episode ->
                        val channel = episode.asChannel(seasonNumber)
                        xuperRefs[seasonNumber]?.get(channel.number)?.let { ref ->
                            servers[channel.name] = M3uChannel(
                                name = getString(R.string.xuper_server_name),
                                url = ref,
                                group = getString(R.string.xuper_source_label)
                            )
                        }
                        xuperProRefs[seasonNumber]?.get(channel.number)?.let { ref ->
                            serversPro[channel.name] = M3uChannel(
                                name = getString(R.string.xuper_pro_server_name),
                                url = ref,
                                group = getString(R.string.xuper_pro_source_label)
                            )
                        }
                        channel
                    }
                    SeasonUi(
                        label = season.seasonNameLabel(index),
                        number = seasonNumber,
                        episodes = episodes
                    )
                }
                xuperServers = servers
                xuperProServers = serversPro

                // Si Bix no trae temporadas, Xuper sigue pudiendo poblar la
                // ficha, pero entonces sí muestra todas las que publica.
                val finalSeasons = if (backendSeasons.isNotEmpty()) {
                    backendSeasons
                } else {
                    xuperSeries.mapNotNull { series ->
                        val seasonNumber = series.season ?: return@mapNotNull null
                        val episodes = series.chapters.map { chapter ->
                            val ref = XuperProtocol.withEpisode(series.ref, chapter.number)
                                ?: series.ref
                            val suffix = chapter.name.takeIf { name ->
                                name.isNotBlank() &&
                                    name.trimStart('0').toIntOrNull() != chapter.number
                            }?.let { " · $it" }.orEmpty()
                            M3uChannel(
                                name = getString(R.string.xuper_episode_label, chapter.number, suffix),
                                url = XuperProtocol.wrap(ref),
                                group = getString(R.string.xuper_source_label),
                                number = chapter.number
                            )
                        }
                        SeasonUi(
                            label = getString(R.string.xuper_season_number, seasonNumber),
                            number = seasonNumber,
                            episodes = episodes
                        )
                    }
                }
                Pair(finalSeasons, backendSeasons.isEmpty())
            }
            if (isFinishing) return
            if (uiSeasons.isEmpty()) {
                showEmpty(getString(
                    if (backendFailed) R.string.series_load_failed else R.string.series_no_episodes
                ))
                return
            }
            showSeasons(uiSeasons)
        } finally {
            binding.seriesProgress.visibility = View.GONE
        }
    }

    private fun showSeasons(list: List<SeasonUi>) {
        seasons = list
        seasonAdapter.submit(list.map { it.label }, 0)
        val showSeasons = list.size > 1
        binding.seasonsLabel.visibility = if (showSeasons) View.VISIBLE else View.GONE
        binding.seasonsRecyclerView.visibility = if (showSeasons) View.VISIBLE else View.GONE

        binding.emptyText.visibility = View.GONE
        showSeason(0)
    }

    /** Evita repetir el foco automático en TV cada vez que se cambia de temporada. */
    private var tvInitialFocusDone = false

    /** Si ya se colocó el foco inicial de TV (solo se hace una vez por ficha). */
    private var tvInitialFocusApplied = true

    /**
     * Coloca el foco inicial cuando la ventana ya lo tiene: hasta entonces
     * `requestFocus` no se refleja en pantalla y el mando parece muerto.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !isTelevision() || tvInitialFocusApplied) return
        tvInitialFocusApplied = true
        if (currentFocus == null) binding.favoriteButton.requestFocus()
    }

    /**
     * En TV, en cuanto la lista de capítulos se pinta, el foco pasa al primer
     * capítulo (si el usuario no se ha movido ya). Así el mando funciona desde
     * el primer momento: arriba están las temporadas y OK reproduce.
     */
    private fun focusFirstEpisodeOnce() {
        if (!isTelevision() || tvInitialFocusDone) return
        tvInitialFocusDone = true
        val list = binding.episodesRecyclerView
        list.addOnChildAttachStateChangeListener(
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    list.removeOnChildAttachStateChangeListener(this)
                    val current = currentFocus
                    if (current == null || current === binding.favoriteButton) {
                        view.requestFocus()
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) = Unit
            }
        )
    }

    private fun showSeason(position: Int) {
        val season = seasons.getOrNull(position) ?: return
        val episodes = season.episodes
        currentEpisodes = episodes

        hideListSkeleton()
        focusFirstEpisodeOnce()
        episodeAdapter.submit(episodes)
        binding.seriesSubtitle.text = resources.getQuantityString(
            R.plurals.episode_count,
            episodes.size,
            episodes.size
        )
        binding.seriesSubtitle.visibility = View.VISIBLE

        // Para poder navegar por la temporada en el reproductor (CH+/CH- y panel).
        ChannelStore.set(episodes, seriesName)
    }

    /**
     * Al tocar un capítulo se intenta reproducir automáticamente en orden:
     * Xuper → Xuper Pro → backend (latino/directo) → resto si fallan.
     */
    private fun onEpisodeClicked(episode: M3uChannel) {
        if (episode.url.isBlank()) {
            showEmpty(getString(R.string.series_no_episodes))
            return
        }
        val xuperRef = XuperProtocol.unwrap(episode.url)
        val xuperProRef = XuperProProtocol.unwrapVod(episode.url)
        val xuperServer = xuperServers[episode.name]
        val xuperProServer = xuperProServers[episode.name]

        val attempts = ArrayList<M3uChannel>()
        if (xuperServer != null) attempts.add(xuperServer)
        else if (xuperRef != null) attempts.add(episode)
        if (xuperProServer != null) attempts.add(xuperProServer)
        else if (xuperProRef != null) attempts.add(episode)
        // backend/directo siempre como opción final
        if (xuperRef == null && xuperProRef == null) {
            attempts.add(0, episode) // ya está en orden si no había refs? mejor añadir al final si queremos prioridad Xuper primero
        } else {
            attempts.add(episode)
        }
        // Reordenar: Xuper ya añadido primero, luego Pro, luego backend
        val ordered = ArrayList<M3uChannel>()
        if (xuperServer != null) ordered.add(xuperServer)
        else if (xuperRef != null) ordered.add(episode.copy(url = XuperProtocol.wrap(xuperRef)))
        if (xuperProServer != null) ordered.add(xuperProServer)
        else if (xuperProRef != null) ordered.add(episode.copy(url = XuperProProtocol.wrapVod(xuperProRef)))
        ordered.add(episode) // backend/directo al final
        playEpisodeAuto(episode, ordered, 0)
    }

    private fun playEpisodeAuto(episode: M3uChannel, sources: List<M3uChannel>, index: Int) {
        if (index >= sources.size) {
            Toast.makeText(this, R.string.series_no_episodes, Toast.LENGTH_LONG).show()
            return
        }
        val source = sources[index]
        lifecycleScope.launch {
            binding.seriesProgress.visibility = View.VISIBLE
            try {
                val xuperRef = XuperProtocol.unwrap(source.url)
                if (xuperRef != null) {
                    try {
                        val playable = withContext(Dispatchers.IO) { xuper.resolve(xuperRef) }
                        if (isFinishing) return@launch
                        playServer(episode, playable.url, playable.headers)
                        return@launch
                    } catch (e: Exception) {
                        Log.e("TvygXuper", "auto resolve episode falló idx=$index: ref=$xuperRef", e)
                        if (isFinishing) return@launch
                        playEpisodeAuto(episode, sources, index + 1)
                        return@launch
                    }
                }
                val xuperProRef = XuperProProtocol.unwrapVod(source.url)
                if (xuperProRef != null) {
                    try {
                        val playable = withContext(Dispatchers.IO) { xuperPro.resolve(xuperProRef) }
                        if (isFinishing) return@launch
                        playServer(episode, playable.url, playable.headers)
                        return@launch
                    } catch (e: Exception) {
                        Log.e("TvygXuperPro", "auto resolve episode falló idx=$index: ref=$xuperProRef", e)
                        if (isFinishing) return@launch
                        playEpisodeAuto(episode, sources, index + 1)
                        return@launch
                    }
                }
                // Backend/embed: tomar primera fuente extraída
                val servers = withContext(Dispatchers.IO) {
                    try {
                        HttpExtractor.listServers(source.url, source.headers)
                    } catch (e: Exception) {
                        emptyList()
                    }
                }
                if (isFinishing) return@launch
                val pickUrl = servers.firstOrNull()?.url ?: source.url
                playServer(episode, pickUrl, source.headers)
            } finally {
                binding.seriesProgress.visibility = View.GONE
            }
        }
    }

    /** Resuelve Xuper contra el portal o extrae las fuentes HTTP del backend (fallback manual). */
    private fun playEpisodeSource(episode: M3uChannel, source: M3uChannel) {
        playEpisodeAuto(episode, listOf(source), 0)
    }

    private fun showServerDialog(
        episode: M3uChannel,
        source: M3uChannel,
        servers: List<HttpExtractor.ServerOption>
    ) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_server, episode.name))
            .setItems(servers.map { it.name }.toTypedArray()) { _, which ->
                playServer(episode, servers[which].url, source.headers)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun playServer(
        episode: M3uChannel,
        serverUrl: String,
        headers: Map<String, String> = episode.headers
    ) {
        RecentsRepository.get(this, Section.SERIES).record(
            M3uChannel(name = seriesName, url = "tmdb:$tmdbId", logo = seriesPoster)
        )

        // Sustituye en el store la URL del capítulo elegido por la del servidor
        // escogido, para que el reproductor la encuentre (ChannelStore.find) y
        // el cambio de capítulo (CH+/CH-) siga funcionando con la temporada.
        val selectedIndex = currentEpisodes.indexOfFirst { it.url == episode.url }
        val updated = if (selectedIndex >= 0) {
            currentEpisodes.mapIndexed { i, ch ->
                if (i == selectedIndex) ch.copy(url = serverUrl, headers = headers) else ch
            }
        } else {
            currentEpisodes
        }
        ChannelStore.set(updated, seriesName)

        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, serverUrl)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, episode.name)
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, Section.SERIES.key)
        startActivity(intent)
    }

    private fun showEmpty(message: String) {
        hideListSkeleton()
        binding.emptyText.text = message
        binding.emptyText.visibility = View.VISIBLE
        binding.seasonsLabel.visibility = View.GONE
        binding.seasonsRecyclerView.visibility = View.GONE
        if (isTelevision() && currentFocus == null) {
            binding.favoriteButton.requestFocus()
        }
    }

    /** "Temporada 1", con la traducción de la app. */
    private fun BixSeason.seasonNameLabel(index: Int): String =
        name.ifBlank { getString(R.string.season_number, seasonNumber(index)) }

    /**
     * Número de temporada para los textos ("2x01", "Temporada 2").
     *
     * `seasons_id` es un id interno del portal (p. ej. 4542), no el número de
     * temporada: el número real viene en `seasons_name` ("1", "2"…). Si el
     * nombre no es numérico se usa la posición en la lista como respaldo.
     */
    private fun BixSeason.seasonNumber(index: Int): Int =
        name.trim().toIntOrNull() ?: (index + 1)

    /** `1x02 · Título` con el servidor de este episodio y sus cabeceras. */
    private fun BixEpisode.asChannel(seasonNumber: Int): M3uChannel {
        val episodeNumber = number.toIntOrNull() ?: 0
        return M3uChannel(
            name = getString(R.string.episode_label, seasonNumber, episodeNumber, name),
            url = fileUrl,
            group = getString(R.string.season_number, seasonNumber),
            // Número de capítulo: permite cruzarlo con Xuper aunque el título
            // del episodio en el backend sea distinto.
            number = episodeNumber,
            // Cabeceras HTTP que exige el servidor (Referer, Origin, User-Agent…).
            headers = headers
        )
    }

    companion object {
        const val EXTRA_TMDB_ID = "tmdb_id"
        const val EXTRA_NAME = "name"
        const val EXTRA_ORIGINAL_NAME = "original_name"
        const val EXTRA_POSTER = "poster"
        const val EXTRA_BACKDROP = "backdrop"
        const val EXTRA_YEAR = "year"
        const val EXTRA_RATING = "rating"
        const val EXTRA_OVERVIEW = "overview"
    }
}
