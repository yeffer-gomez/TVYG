package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.example.tvyg.databinding.ActivityMenuBinding
import com.example.tvyg.m3u.Section
import com.google.firebase.auth.FirebaseAuth

/**
 * Menú principal: TV en vivo y Películas.
 */
class Menu : AppCompatActivity() {

    private lateinit var binding: ActivityMenuBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMenuBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enterFullscreen()

        setupSection(binding.cardLiveTv, Section.LIVE)
        setupSection(binding.cardMovies, Section.MOVIES)
        setupSection(binding.cardSeries, Section.SERIES)

        binding.logoutButton.setOnClickListener { signOut() }

        binding.cardLiveTv.requestFocus()
    }

    /** Cierra la sesión de Firebase y vuelve al inicio de sesión. */
    private fun signOut() {
        runCatching { FirebaseAuth.getInstance().signOut() }
        startActivity(
            Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }

    /**
     * TV en vivo tiene pantalla propia (reproductor incrustado y lista de
     * canales); películas y series comparten la rejilla.
     */
    private fun setupSection(card: View, section: Section) {
        card.setOnClickListener {
            val intent = when (section) {
                Section.LIVE -> Intent(this, LiveTvActivity::class.java)
                // Series y películas usan el catálogo de TMDB + servidores del backend.
                Section.SERIES -> Intent(this, TmdbSeriesActivity::class.java)
                Section.MOVIES -> Intent(this, TmdbMovieActivity::class.java)
            }
            startActivity(intent)
        }
        card.setOnFocusChangeListener { view, hasFocus ->
            val scale = if (hasFocus) 1.03f else 1f
            view.animate().scaleX(scale).scaleY(scale).setDuration(150).start()
        }
    }
}
