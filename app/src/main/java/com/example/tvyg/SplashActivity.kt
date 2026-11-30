package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.appcompat.app.AppCompatActivity
import com.example.tvyg.databinding.ActivitySplashBinding
import com.google.firebase.auth.FirebaseAuth

/**
 * Pantalla de inicio animada con el logo de OLYMPUSTV.
 * Al terminar decide si hay sesión iniciada: con cuenta va al menú y sin ella,
 * al inicio de sesión.
 */
class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private var navigated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enterFullscreen()

        animateEntrance()
        binding.root.postDelayed({ goToMenu() }, TOTAL_DURATION_MS)
    }

    private fun animateEntrance() {
        // Logo: entra desde el centro con un pequeño rebote
        binding.splashLogo.apply {
            scaleX = 0.65f
            scaleY = 0.65f
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(650)
                .setInterpolator(OvershootInterpolator(1.6f))
                .withEndAction { pulseLogo() }
                .start()
        }

        binding.logoGlow.animate()
            .alpha(1f)
            .setStartDelay(150)
            .setDuration(700)
            .start()

        // Nombre de la marca: sube y aparece
        binding.splashTitle.apply {
            translationY = 28f
            animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(350)
                .setDuration(500)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        binding.splashTagline.apply {
            translationY = 20f
            animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(600)
                .setDuration(450)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        binding.splashProgress.animate()
            .alpha(1f)
            .setStartDelay(750)
            .setDuration(350)
            .start()
    }

    /** Latido suave del logo mientras se termina la animación. */
    private fun pulseLogo() {
        binding.splashLogo.animate()
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setDuration(700)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                binding.splashLogo.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(700)
                    .setInterpolator(AccelerateInterpolator())
                    .start()
            }
            .start()
    }

    private fun goToMenu() {
        if (navigated || isFinishing) return
        navigated = true

        val destination =
            if (hasSignedInUser()) Menu::class.java else LoginActivity::class.java
        startActivity(Intent(this, destination))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    /**
     * Firebase conserva la sesión entre arranques. Si no está configurado se
     * trata como "sin sesión" y la pantalla de login muestra el aviso.
     */
    private fun hasSignedInUser(): Boolean = runCatching {
        FirebaseAuth.getInstance().currentUser != null
    }.getOrDefault(false)

    companion object {
        private const val TOTAL_DURATION_MS = 2300L
    }
}
