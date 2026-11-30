package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.bumptech.glide.Glide
import com.example.tvyg.databinding.ActivityMovieDetailsBinding
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section

/**
 * Detalle de una película.
 *
 * Hay dos diseños que se eligen solos según el dispositivo:
 *  - Móvil ([android.R.layout] por defecto): hero de fondo + ficha con póster y
 *    descripción debajo, todo en un scroll natural.
 *  - TV (`layout-television`): fondo desenfocado a pantalla completa con
 *    degradado, ficha horizontal con póster grande y navegación de mando.
 *
 * Recibe la información ya resuelta (sideways data via extras) para no volver a
 * consultar la red; si TMDB no tenía algún campo se muestra un fallback.
 */
class MovieDetailsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMovieDetailsBinding

    private var videoUrl: String = ""
    private var videoName: String = ""
    private var sectionKey: String = ""

    /** Líneas plegadas de la descripción en el layout que esté en uso. */
    private var collapsedMaxLines = 4

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (isTelevision()) {
            enterFullscreen()
        }

        videoUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        videoName = intent.getStringExtra(EXTRA_NAME).orEmpty()
        sectionKey = intent.getStringExtra(EXTRA_SECTION).orEmpty()

        bindDetails()

        binding.playButton.setOnClickListener { play() }
        bindFocusBehavior()
    }

    private fun bindDetails() {
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: videoName
        binding.titleView.text = title

        val year = intent.getIntExtra(EXTRA_YEAR, 0)
        val rating = intent.getDoubleExtra(EXTRA_RATING, 0.0)
        val metaLine = buildList {
            if (year > 0) add(year.toString())
            if (rating > 0.0) add(getString(R.string.rating, rating))
        }.joinToString(" · ")
        binding.yearView.text = metaLine
        binding.yearView.visibility = if (metaLine.isEmpty()) View.GONE else View.VISIBLE

        val genres = intent.getStringExtra(EXTRA_GENRES).orEmpty()
        binding.genresView.text = genres
        binding.genresView.visibility = if (genres.isBlank()) View.GONE else View.VISIBLE

        val overview = intent.getStringExtra(EXTRA_OVERVIEW)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.overview_fallback)
        binding.overviewView.text = overview
        binding.overviewView.post {
            // En móvil se pliega a 4 líneas y en TV a 5; se toma el valor del
            // layout activo en lugar de hardcodear.
            collapsedMaxLines = binding.overviewView.maxLines
            val truncated = binding.overviewView.lineCount >= collapsedMaxLines
            binding.moreButton.visibility = if (truncated) View.VISIBLE else View.GONE
        }
        binding.moreButton.setOnClickListener { toggleOverview() }

        val poster = intent.getStringExtra(EXTRA_POSTER)
        if (poster != null && poster.isNotBlank()) {
            Glide.with(this)
                .load(poster)
                .placeholder(R.drawable.ic_channel_placeholder)
                .error(R.drawable.ic_channel_placeholder)
                .into(binding.posterImage)
        }

        val backdropPath = intent.getStringExtra(EXTRA_BACKDROP).orEmpty()
        if (backdropPath.isNotBlank()) {
            binding.backdropImage.visibility = View.VISIBLE
            binding.backdropScrim.visibility = View.VISIBLE
            // En TV el fondo se carga a muy baja resolución y se estira: el
            // reescalado da un desenfoque de cine sin depender de librerías.
            val size = if (isTelevision()) 300 else 1280
            val url = "https://image.tmdb.org/t/p/w$size$backdropPath"
            Glide.with(this)
                .load(url)
                .placeholder(R.color.tv_surface)
                .error(R.color.tv_surface)
                .into(binding.backdropImage)
        }
    }

    private fun bindFocusBehavior() {
        if (!isTelevision()) return
        binding.playButton.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.06f else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(150).start()
        }
        // En TV el foco arranca en el botón para que con el mando basten dos
        // pulsaciones: Reproducir.
        binding.playButton.post { binding.playButton.requestFocus() }
    }

    private fun toggleOverview() {
        val expanded = binding.overviewView.maxLines == collapsedMaxLines
        if (expanded) {
            binding.overviewView.maxLines = Int.MAX_VALUE
            binding.overviewView.ellipsize = null
            binding.moreButton.text = getString(R.string.show_less)
        } else {
            binding.overviewView.maxLines = collapsedMaxLines
            binding.overviewView.ellipsize = android.text.TextUtils.TruncateAt.END
            binding.moreButton.text = getString(R.string.show_more)
        }
    }

    private fun play() {
        // Se apunta la película en "Recientes" igual que hacía la rejilla.
        RecentsRepository.get(this, Section.MOVIES).record(
            M3uChannel(name = videoName, url = videoUrl)
        )

        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, videoUrl)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, videoName)
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, sectionKey)
        startActivity(intent)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        const val EXTRA_TITLE = "mtitle"
        const val EXTRA_YEAR = "myear"
        const val EXTRA_RATING = "mrating"
        const val EXTRA_GENRES = "mgenres"
        const val EXTRA_OVERVIEW = "moverview"
        const val EXTRA_POSTER = "mposter"
        const val EXTRA_BACKDROP = "mbackdrop"
        const val EXTRA_SECTION = "section"
    }
}