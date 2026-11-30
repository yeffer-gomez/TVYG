package com.example.tvyg

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * true en televisores y set-top boxes (Android TV / Google TV / Fire TV).
 * Se comprueban las dos vías porque algunas cajas no declaran el modo de UI
 * pero sí la característica leanback.
 */
fun Context.isTelevision(): Boolean {
    val uiMode = (getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
    return uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}

/**
 * Oculta las barras de sistema dejando que reaparezcan al deslizar.
 *
 * Sustituye a `systemUiVisibility`, obsoleto desde API 30 y poco fiable con
 * targetSdk 35, donde el modo edge-to-edge pasa a ser obligatorio.
 * Debe llamarse después de `setContentView`.
 */
fun Activity.enterFullscreen() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/**
 * true si hay una red utilizable. Sirve para avisar al instante en lugar de
 * esperar los 20 segundos del timeout de descarga.
 */
fun Context.hasNetwork(): Boolean {
    val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return true // Sin ConnectivityManager no se puede afirmar que no haya red
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
