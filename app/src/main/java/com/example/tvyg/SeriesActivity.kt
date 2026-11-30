package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.example.tvyg.databinding.ActivitySeriesBinding
import com.example.tvyg.m3u.ChannelStore
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.PlaylistLoader
import com.example.tvyg.m3u.PlaylistRepository
import com.example.tvyg.m3u.Section
import com.example.tvyg.xtream.XtreamEpisode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Detalle de una serie: cabecera enriquecida (carátula, sinopsis, género,
 * valoración) cuando TMDB la encuentra, temporadas como chips y episodios como
 * lista. Comparte diseño con la ficha de película (hero + carátula + ficha).
 *
 * Los episodios se convierten a [M3uChannel] igual que las propias series en la
 * rejilla, así se reutilizan [CategoryAdapter] y [PlayerChannelAdapter] tal cual.
 */
class SeriesActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySeriesBinding
    private lateinit var favorites: FavoritesRepository
    private lateinit var recents: RecentsRepository
    private lateinit var episodeAdapter: PlayerChannelAdapter
    private lateinit var seasonAdapter: CategoryAdapter

    private var seriesName: String = ""

    /** La serie misma, para apuntarla en "Recientes" al ver un episodio. */
    private var seriesChannel: M3uChannel? = null

    /** Episodios agrupados por temporada, en orden. */
    private var seasons: List<Int> = emptyList()
    private var bySeason: Map<Int, List<M3uChannel>> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (isTelevision()) enterFullscreen()

        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID).orEmpty()
        val playlistId = intent.getStringExtra(EXTRA_PLAYLIST_ID).orEmpty()
        seriesName = intent.getStringExtra(EXTRA_SERIES_NAME).orEmpty()

        favorites = FavoritesRepository.get(this, Section.SERIES)
        recents = RecentsRepository.get(this, Section.SERIES)

        val cover = intent.getStringExtra(EXTRA_SERIES_COVER).orEmpty()
        seriesChannel = PlaylistLoader.seriesChannel(seriesId, seriesName, cover)

        bindHeader(cover)

        setupLists()

        if (seriesId.isEmpty() || playlistId.isEmpty()) {
            showEmpty(getString(R.string.series_load_failed))
        } else {
            loadEpisodes(seriesId, playlistId)
        }
    }

    /** Pinta la cabecera: título, año·valoración, géneros, sinopsis y carátula/fondo. */
    private fun bindHeader(fallbackCover: String) {
        binding.seriesTitle.text = seriesName

        val metaTitle = intent.getStringExtra(EXTRA_META_TITLE).orEmpty()
        val year = intent.getIntExtra(EXTRA_META_YEAR, 0)
        val rating = intent.getDoubleExtra(EXTRA_META_RATING, 0.0)
        val metaLine = buildList {
            if (year > 0) add(year.toString())
            if (rating > 0.0) add(getString(R.string.rating, rating))
        }.joinToString(" · ")
        binding.seriesSubtitle.text = metaLine
        binding.seriesSubtitle.visibility =
            if (metaLine.isBlank()) View.INVISIBLE else View.VISIBLE

        val genres = intent.getStringExtra(EXTRA_META_GENRES).orEmpty()
        binding.seriesGenres.text = genres
        binding.seriesGenres.visibility = if (genres.isBlank()) View.GONE else View.VISIBLE

        val overview = intent.getStringExtra(EXTRA_META_OVERVIEW).orEmpty()
        binding.seriesOverview.text = overview
        binding.seriesOverview.visibility =
            if (overview.isBlank()) View.GONE else View.VISIBLE

        // Carátula: póster de TMDB si hay uno, si no la portada de la lista.
        val poster = posterUrl(metaTitle)
            ?: if (metaTitle.isBlank()) fallbackCover else ""
        if (poster.isNotBlank()) {
            Glide.with(this)
                .load(poster)
                .placeholder(R.drawable.ic_channel_placeholder)
                .error(R.drawable.ic_channel_placeholder)
                .into(binding.seriesCover)
        }

        // Fondo: en TV se carga bajo y se estira para un desenfoque suave.
        val backdrop = backdropPath()
        if (backdrop != null) {
            binding.seriesBackdrop.visibility = View.VISIBLE
            binding.seriesBackdropScrim.visibility = View.VISIBLE
            val size = if (isTelevision()) 300 else 1280
            Glide.with(this)
                .load("https://image.tmdb.org/t/p/w$size$backdrop")
                .placeholder(R.color.tv_surface)
                .error(R.color.tv_surface)
                .into(binding.seriesBackdrop)
        }
    }

    private fun setupLists() {
        episodeAdapter = PlayerChannelAdapter(
            isFavorite = { episode -> favorites.isFavorite(episode) },
            nowPlaying = { null },
            onToggleFavorite = { episode ->
                favorites.toggle(episode)
                episodeAdapter.refreshFavorites()
            },
            onClick = { episode -> playEpisode(episode) }
        )
        binding.episodesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.episodesRecyclerView.adapter = episodeAdapter

        seasonAdapter = CategoryAdapter(onSelected = { position -> showSeason(position) })
        binding.seasonsRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.seasonsRecyclerView.adapter = seasonAdapter
    }

    private fun loadEpisodes(seriesId: String, playlistId: String) {
        binding.seriesProgress.visibility = View.VISIBLE

        lifecycleScope.launch {
            try {
                val repository = PlaylistRepository(this@SeriesActivity, Section.SERIES)
                val playlist = repository.getPlaylists().firstOrNull { it.id == playlistId }
                    ?: throw IllegalStateException(getString(R.string.series_load_failed))

                val loader = PlaylistLoader(this@SeriesActivity, repository, Section.SERIES)
                val episodes = withContext(Dispatchers.IO) {
                    loader.episodesOf(playlist, seriesId)
                }

                if (episodes.isEmpty()) {
                    showEmpty(getString(R.string.series_no_episodes))
                    return@launch
                }
                showEpisodes(episodes)
            } catch (e: Exception) {
                showEmpty(e.message ?: getString(R.string.series_load_failed))
            } finally {
                binding.seriesProgress.visibility = View.GONE
            }
        }
    }

    private fun showEpisodes(episodes: List<XtreamEpisode>) {
        bySeason = episodes.groupBy(
            keySelector = { it.season },
            valueTransform = { it.asChannel() }
        )
        seasons = bySeason.keys.sorted()

        seasonAdapter.submit(seasons.map { getString(R.string.season_number, it) }, 0)
        val showSeasons = seasons.size > 1
        binding.seasonsLabel.visibility = if (showSeasons) View.VISIBLE else View.GONE
        binding.seasonsRecyclerView.visibility = if (showSeasons) View.VISIBLE else View.GONE

        binding.emptyText.visibility = View.GONE
        showSeason(0)
    }

    private fun showSeason(position: Int) {
        val season = seasons.getOrNull(position) ?: return
        val episodes = bySeason[season].orEmpty()

        episodeAdapter.submit(episodes)
        binding.seriesSubtitle.text = resources.getQuantityString(
            R.plurals.episode_count,
            episodes.size,
            episodes.size
        )

        // El reproductor saca del almacén los episodios contiguos, así que CH+/CH-
        // y el panel lateral recorren la temporada que se está viendo.
        ChannelStore.set(episodes, seriesName)
    }

    private fun playEpisode(episode: M3uChannel) {
        // Se apunta la serie, no el episodio: la rejilla de Series lista series.
        seriesChannel?.let { recents.record(it) }

        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, episode.url)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, episode.name)
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, Section.SERIES.key)
        startActivity(intent)
    }

    private fun showEmpty(message: String) {
        binding.emptyText.text = message
        binding.emptyText.visibility = View.VISIBLE
        binding.seasonsLabel.visibility = View.GONE
        binding.seasonsRecyclerView.visibility = View.GONE
    }

    /** `1x02 · Título`, para que la lista se lea de un vistazo. */
    private fun XtreamEpisode.asChannel() = M3uChannel(
        name = getString(R.string.episode_label, season, number, title),
        url = url,
        group = getString(R.string.season_number, season)
    )

    // --------------------------------------------------- Imágenes de TMDB

    /** URL del póster w500, o null si no hay metadatos con póster. */
    private fun posterUrl(tmdbTitle: String): String? {
        val posterPath = intent.getStringExtra(EXTRA_META_POSTER).orEmpty()
        if (posterPath.isBlank()) return null
        // Solo usamos el póster de TMDB si el título enriqueció (hay metadatos).
        if (tmdbTitle.isBlank()) return null
        return "https://image.tmdb.org/t/p/w500$posterPath"
    }

    private fun backdropPath(): String? {
        // Reutiliza el mismo extra de póster; el fondo va separado.
        val backdrop = intent.getStringExtra(EXTRA_META_BACKDROP).orEmpty()
        return backdrop.takeIf { it.isNotBlank() }
    }

    companion object {
        const val EXTRA_SERIES_ID = "series_id"
        const val EXTRA_SERIES_NAME = "series_name"
        const val EXTRA_SERIES_COVER = "series_cover"
        const val EXTRA_PLAYLIST_ID = "playlist_id"
        const val EXTRA_META_TITLE = "meta_title"
        const val EXTRA_META_YEAR = "meta_year"
        const val EXTRA_META_RATING = "meta_rating"
        const val EXTRA_META_GENRES = "meta_genres"
        const val EXTRA_META_OVERVIEW = "meta_overview"
        const val EXTRA_META_POSTER = "meta_poster"
        const val EXTRA_META_BACKDROP = "meta_backdrop"
    }
}