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
import com.bumptech.glide.Glide
import com.example.tvyg.backend.BixBackend
import com.example.tvyg.backend.BixServer
import com.example.tvyg.databinding.ActivityTmdbMovieDetailBinding
import com.example.tvyg.extract.HttpExtractor
import com.example.tvyg.m3u.ChannelStore
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import com.example.tvyg.tmdb.MovieDetails
import com.example.tvyg.tmdb.TmdbClient
import com.example.tvyg.xuper.XuperPlugin
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuperpro.XuperProPlugin
import com.example.tvyg.xuperpro.XuperProProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Detalle de una película del catálogo TMDB. Muestra la ficha de TMDB (carátula,
 * año, valoración, géneros, sinopsis) y, al consultar el backend, los servidores
 * de reproducción de la película (`videos[]` del mismo sistema Bix que las
 * series). Al tocar un servidor se pregunta por sus fuentes reales y se ofrece
 * un diálogo para elegir con qué servidor reproducir, como en los capítulos de
 * una serie.
 */
class TmdbMovieDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTmdbMovieDetailBinding
    private lateinit var serverAdapter: ServerAdapter

    private val tmdb = TmdbClient()
    private val backend = BixBackend(context = this)
    /** XuperPlugin integrado como una fuente más; sin runtime de plugins.
     *  lazy es imprescindible: durante la inicialización de campos de la Activity
     *  `this` todavía no tiene Context y `applicationContext` es null. */
    private val xuper: XuperPlugin by lazy { XuperPlugin(this) }
    private val xuperPro: XuperProPlugin by lazy { XuperProPlugin(this) }

    /** Placeholder shimmer para las imágenes que siguen cargando. */
    private val shimmer = ShimmerDrawable()

    /** Filas skeleton que cubren la lista de servidores mientras se consultan. */
    private val listSkeleton = SkeletonAdapter()

    private var tmdbId: Long = 0L
    private var movieName: String = ""
    private var movieOriginalName: String = ""
    private var moviePoster: String = ""
    private var movieBackdrop: String = ""
    private var movieYear: Int = 0
    private var movieRating: Double = 0.0
    private var movieOverview: String = ""

    /** Servidores de la película (uno por entrada de `videos[]`). */
    private var currentServers: List<M3uChannel> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTmdbMovieDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (isTelevision()) enterFullscreen()

        tmdbId = intent.getLongExtra(EXTRA_TMDB_ID, 0L)
        movieName = intent.getStringExtra(EXTRA_NAME).orEmpty()
        movieOriginalName = intent.getStringExtra(EXTRA_ORIGINAL_NAME).orEmpty()
        moviePoster = intent.getStringExtra(EXTRA_POSTER).orEmpty()
        movieBackdrop = intent.getStringExtra(EXTRA_BACKDROP).orEmpty()
        movieYear = intent.getIntExtra(EXTRA_YEAR, 0)
        movieRating = intent.getDoubleExtra(EXTRA_RATING, 0.0)
        movieOverview = intent.getStringExtra(EXTRA_OVERVIEW).orEmpty()

        setupList()
        bindHeader()
        bindFavoriteButton()
        bindPlayButton()

        if (tmdbId <= 0L) {
            showEmpty(getString(R.string.movie_load_failed))
            return
        }

        lifecycleScope.launch {
            loadTmdbDetail()
            loadServers()
        }
    }

    /** Pinta la cabecera con los datos que ya vinieron del catálogo de TMDB. */
    private fun bindHeader() {
        binding.seriesTitle.text = movieName
        bindHeroImage()

        applyMeta(
            year = movieYear.takeIf { it > 0 }?.toString(),
            rating = movieRating,
            // La duración solo llega del detalle completo de TMDB.
            durationMin = 0
        )

        if (movieOverview.isNotBlank()) {
            binding.seriesOverview.text = movieOverview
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
            if (moviePoster.isNotBlank()) {
                Glide.with(this)
                    .load(moviePoster)
                    .placeholder(shimmer)
                    .error(R.drawable.ic_channel_placeholder)
                    .into(binding.seriesCover)
            }
            if (movieBackdrop.isNotBlank()) {
                binding.seriesBackdrop.visibility = View.VISIBLE
                binding.seriesBackdropScrim.visibility = View.VISIBLE
                Glide.with(this)
                    .load(movieBackdrop)
                    .placeholder(shimmer)
                    .error(R.color.tv_surface)
                    .into(binding.seriesBackdrop)
            }
        } else {
            val hero = movieBackdrop.ifBlank { moviePoster }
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
     * el resto (año · duración) como chips.
     */
    private fun applyMeta(year: String?, rating: Double, durationMin: Int) {
        val hasYear = !year.isNullOrBlank()
        binding.metaYear.visibility = if (hasYear) View.VISIBLE else View.GONE
        if (hasYear) binding.metaYear.text = year

        val hasDuration = durationMin > 0
        binding.metaDuration.visibility = if (hasDuration) View.VISIBLE else View.GONE
        if (hasDuration) {
            binding.metaDuration.text = getString(R.string.duration_minutes, durationMin)
        }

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

    /** El canal sintético con la misma URL ("tmdb:ID") que el catálogo de películas. */
    private fun favoriteChannel(): M3uChannel =
        M3uChannel(name = movieName, url = "tmdb:$tmdbId", logo = moviePoster)

    private fun toggleFavorite() {
        if (tmdbId <= 0L) return
        val wasFavorite = FavoritesRepository.get(this, Section.MOVIES).isFavorite(favoriteChannel())
        FavoritesRepository.get(this, Section.MOVIES).toggle(favoriteChannel())
        refreshFavoriteButton()
        Toast.makeText(
            this,
            getString(if (wasFavorite) R.string.favorite_removed else R.string.favorite_added),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun refreshFavoriteButton() {
        val isFavorite = tmdbId > 0L &&
            FavoritesRepository.get(this, Section.MOVIES).isFavorite(favoriteChannel())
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
                tmdb.movieDetailsFull(tmdbId)
            } catch (e: Exception) {
                MovieDetails(tmdbId)
            }
        }
        if (isFinishing) return

        if (details.title.isNotBlank() && movieName.isBlank()) {
            binding.seriesTitle.text = details.title
            movieName = details.title
        }
        if (details.originalTitle.isNotBlank()) {
            movieOriginalName = details.originalTitle
        }
        if (moviePoster.isBlank()) {
            details.posterPath?.takeIf { it.isNotBlank() }?.let {
                moviePoster = "https://image.tmdb.org/t/p/w500$it"
            }
        }

        val genres = details.genres.map { it.name }
        bindGenres(genres)

        details.overview?.takeIf { it.isNotBlank() }?.let {
            binding.seriesOverview.text = it
            binding.seriesOverview.visibility = View.VISIBLE
            binding.synopsisLabel.visibility = View.VISIBLE
        }

        if (movieBackdrop.isBlank()) {
            details.backdropPath?.takeIf { it.isNotBlank() }?.let {
                val size = if (isTelevision()) 300 else 1280
                movieBackdrop = "https://image.tmdb.org/t/p/w$size$it"
            }
        }
        bindHeroImage()

        val year = details.releaseDate?.takeIf { it.length >= 4 }?.take(4)
        year?.toIntOrNull()?.let { movieYear = it }
        // Preferir los datos nuevos del detalle; si vienen vacíos (consulta que
        // falló y cayó en el fallback), conservar lo que ya traía la cabecera.
        applyMeta(
            year = year ?: movieYear.takeIf { it > 0 }?.toString(),
            rating = details.voteAverage.takeIf { it > 0.0 } ?: movieRating,
            durationMin = details.runtime
        )
    }

    private fun setupList() {
        serverAdapter = ServerAdapter(
            onClick = { server -> onServerClicked(server) }
        )
        binding.episodesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.episodesRecyclerView.adapter = serverAdapter
        // Las películas no tienen temporadas: se oculta esa fila de la ficha.
        binding.seasonsLabel.visibility = View.GONE
        binding.seasonsRecyclerView.visibility = View.GONE
    }

    /** Cambia la lista por filas skeleton mientras se consultan los servidores. */
    private fun showListSkeleton() {
        binding.emptyText.visibility = View.GONE
        binding.episodesRecyclerView.adapter = listSkeleton
        listSkeleton.startPulse(binding.episodesRecyclerView)
    }

    /** Vuelve al adaptador real (servidores) y corta el pulso del skeleton. */
    private fun hideListSkeleton() {
        if (binding.episodesRecyclerView.adapter !== serverAdapter) {
            listSkeleton.stopPulse()
            binding.episodesRecyclerView.adapter = serverAdapter
        }
    }

    /** Consulta los servidores de la película en el backend. */
    private suspend fun loadServers() {
        binding.seriesProgress.visibility = View.VISIBLE
        showListSkeleton()
        try {
            val channels = withContext(Dispatchers.IO) {
                // El backend usa su propio videos_id, no el de TMDB: se resuelve
                // por título y después se piden los servidores con ese id. Si el
                // backend falla, Xuper aún puede ofrecer la película.
                val backendChannels = try {
                    val videosId = backend.resolveMovieVideosId(movieName, movieOriginalName)
                    if (videosId == null) {
                        emptyList()
                    } else {
                        val detail = backend.movieDetailById(videosId)
                        val backendServers = detail?.videos
                            ?.filter { it.fileUrl.isNotBlank() }.orEmpty()
                        resolveServers(backendServers)
                    }
                } catch (e: Exception) {
                    emptyList()
                }
                val xuperChannel = try {
                    xuper.findMovie(movieName, movieOriginalName, movieYear)?.let { match ->
                        M3uChannel(
                            name = getString(R.string.xuper_server_name),
                            url = XuperProtocol.wrap(match.ref),
                            group = getString(R.string.xuper_source_label)
                        )
                    }
                } catch (e: Exception) {
                    null
                }
                val xuperProChannel = try {
                    xuperPro.findMovie(movieName, movieOriginalName, movieYear)?.let { match ->
                        M3uChannel(
                            name = getString(R.string.xuper_pro_server_name),
                            url = XuperProProtocol.wrapVod(match.ref),
                            group = getString(R.string.xuper_pro_source_label)
                        )
                    }
                } catch (e: Exception) {
                    null
                }
                listOfNotNull(xuperChannel, xuperProChannel) + backendChannels
            }
            if (isFinishing) return
            if (channels.isEmpty()) {
                showEmpty(getString(R.string.movie_no_servers))
                return
            }
            showServers(channels)
        } catch (e: Exception) {
            if (!isFinishing) showEmpty(getString(R.string.movie_load_failed))
        } finally {
            binding.seriesProgress.visibility = View.GONE
        }
    }

    /**
     * Convierte los servidores del backend en las fuentes de reproducción reales.
     * Un servidor del backend puede ser una página multi-servidor (tipo
     * `riolame`): aquí se abren todas y se aplanan sus opciones reales (p. ej.
     * "streamwish", "vidhide") para que la lista muestre todo lo que ofrece la
     * película, igual que en la app de referencia.
     */
    private suspend fun resolveServers(backendServers: List<BixServer>): List<M3uChannel> {
        val result = mutableListOf<M3uChannel>()
        for (server in backendServers) {
            val options = try {
                HttpExtractor.listServers(server.fileUrl, server.headers)
            } catch (e: Exception) {
                emptyList()
            }
            if (options.isEmpty()) {
                result += server.asChannel()
            } else {
                result += options.map {
                    M3uChannel(
                        name = it.name,
                        url = it.url,
                        logo = server.asChannel().logo,
                        headers = server.headers
                    )
                }
            }
        }
        return result
    }

    private fun showServers(servers: List<M3uChannel>) {
        currentServers = servers

        hideListSkeleton()
        serverAdapter.submit(currentServers)
        binding.emptyText.visibility = View.GONE

        // Para poder navegar por los servidores en el reproductor (CH+/CH-).
        ChannelStore.set(currentServers, movieName)
    }

    /**
     * Al tocar un servidor se pregunta por sus fuentes reales (páginas
     * multi-servidor tipo `riolame`). Si hay más de una se ofrece un diálogo
     * para elegir; con una única fuente se reproduce directo.
     */
    private fun onServerClicked(server: M3uChannel) {
        if (server.url.isBlank()) {
            showEmpty(getString(R.string.movie_no_servers))
            return
        }
        lifecycleScope.launch {
            // Xuper no es un embed HTTP: su URL es una referencia que hay que
            // resolver contra el portal (track + CDN + cabeceras).
            val xuperRef = XuperProtocol.unwrap(server.url)
            if (xuperRef != null) {
                binding.seriesProgress.visibility = View.VISIBLE
                try {
                    val playable = withContext(Dispatchers.IO) { xuper.resolve(xuperRef) }
                    if (isFinishing) return@launch
                    playServer(server, playable.url, playable.headers)
                } catch (e: Exception) {
                    Log.e("TvygXuper", "resolve movie falló: ref=$xuperRef", e)
                    // No se borra la lista: el resto de servidores siguen válidos.
                    if (!isFinishing) {
                        Toast.makeText(this@TmdbMovieDetailActivity, R.string.xuper_failed, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    binding.seriesProgress.visibility = View.GONE
                }
                return@launch
            }
            val xuperProRef = XuperProProtocol.unwrapVod(server.url)
            if (xuperProRef != null) {
                binding.seriesProgress.visibility = View.VISIBLE
                try {
                    val playable = withContext(Dispatchers.IO) { xuperPro.resolve(xuperProRef) }
                    if (isFinishing) return@launch
                    playServer(server, playable.url, playable.headers)
                } catch (e: Exception) {
                    Log.e("TvygXuperPro", "resolve movie falló: ref=$xuperProRef", e)
                    if (!isFinishing) {
                        Toast.makeText(this@TmdbMovieDetailActivity, R.string.xuper_pro_failed, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    binding.seriesProgress.visibility = View.GONE
                }
                return@launch
            }

            val servers = withContext(Dispatchers.IO) {
                try {
                    HttpExtractor.listServers(server.url, server.headers)
                } catch (e: Exception) {
                    emptyList()
                }
            }
            if (isFinishing) return@launch

            if (servers.size <= 1) {
                playServer(server, servers.firstOrNull()?.url ?: server.url)
            } else {
                showServerDialog(server, servers)
            }
        }
    }

    private fun showServerDialog(server: M3uChannel, servers: List<HttpExtractor.ServerOption>) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_movie_server, server.name))
            .setItems(servers.map { it.name }.toTypedArray()) { _, which ->
                playServer(server, servers[which].url)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Conecta el CTA "Reproducir". */
    private fun bindPlayButton() {
        FocusScale.apply(binding.playButton)
        binding.playButton.setOnClickListener { onPlayClick() }
    }

    /** Reproducir: inicia automáticamente (Xuper → Xuper Pro → Latino → resto). */
    private fun onPlayClick() {
        if (currentServers.isEmpty()) {
            showEmpty(getString(R.string.movie_no_servers))
            return
        }
        playAutoFrom(0)
    }

    private fun playAutoFrom(index: Int) {
        if (index >= currentServers.size) {
            Toast.makeText(this, R.string.movie_no_servers, Toast.LENGTH_LONG).show()
            return
        }
        val server = currentServers[index]
        lifecycleScope.launch {
            binding.seriesProgress.visibility = View.VISIBLE
            try {
                val xuperRef = XuperProtocol.unwrap(server.url)
                if (xuperRef != null) {
                    try {
                        val playable = withContext(Dispatchers.IO) { xuper.resolve(xuperRef) }
                        if (isFinishing) return@launch
                        playServer(server, playable.url, playable.headers)
                        return@launch
                    } catch (e: Exception) {
                        Log.e("TvygXuper", "auto resolve movie falló idx=$index: ref=$xuperRef", e)
                        if (isFinishing) return@launch
                        playAutoFrom(index + 1)
                        return@launch
                    } finally {
                        binding.seriesProgress.visibility = View.GONE
                    }
                }
                val xuperProRef = XuperProProtocol.unwrapVod(server.url)
                if (xuperProRef != null) {
                    try {
                        val playable = withContext(Dispatchers.IO) { xuperPro.resolve(xuperProRef) }
                        if (isFinishing) return@launch
                        playServer(server, playable.url, playable.headers)
                        return@launch
                    } catch (e: Exception) {
                        Log.e("TvygXuperPro", "auto resolve movie falló idx=$index: ref=$xuperProRef", e)
                        if (isFinishing) return@launch
                        playAutoFrom(index + 1)
                        return@launch
                    } finally {
                        binding.seriesProgress.visibility = View.GONE
                    }
                }
                // Backend/embed: intentar extraer la primera fuente automáticamente
                val options = withContext(Dispatchers.IO) {
                    try {
                        HttpExtractor.listServers(server.url, server.headers)
                    } catch (e: Exception) {
                        emptyList()
                    }
                }
                if (isFinishing) return@launch
                val pickUrl = options.firstOrNull()?.url ?: server.url
                playServer(server, pickUrl, server.headers)
            } finally {
                binding.seriesProgress.visibility = View.GONE
            }
        }
    }

    private fun playServer(
        server: M3uChannel,
        serverUrl: String,
        headers: Map<String, String> = server.headers
    ) {
        RecentsRepository.get(this, Section.MOVIES).record(
            M3uChannel(name = movieName, url = "tmdb:$tmdbId", logo = moviePoster)
        )

        // Sustituye en el store la URL del servidor elegido por la de la fuente
        // escogida, para que el reproductor la encuentre (ChannelStore.find) y
        // el cambio de servidor (CH+/CH-) siga funcionando.
        val selectedIndex = currentServers.indexOfFirst { it.url == server.url }
        val updated = if (selectedIndex >= 0) {
            currentServers.mapIndexed { i, ch ->
                if (i == selectedIndex) ch.copy(url = serverUrl, headers = headers) else ch
            }
        } else {
            currentServers
        }
        ChannelStore.set(updated, movieName)

        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, serverUrl)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, server.name)
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, Section.MOVIES.key)
        startActivity(intent)
    }

    private fun showEmpty(message: String) {
        hideListSkeleton()
        binding.emptyText.text = message
        binding.emptyText.visibility = View.VISIBLE
    }

    /** Convierte un servidor del backend en un canal reproducible. */
    private fun BixServer.asChannel(): M3uChannel = M3uChannel(
        name = label.ifBlank { getString(R.string.server_label) },
        url = fileUrl,
        headers = headers
    )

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
