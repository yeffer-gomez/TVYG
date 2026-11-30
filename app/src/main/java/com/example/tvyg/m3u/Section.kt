package com.example.tvyg.m3u

import com.example.tvyg.R

/**
 * Cada sección de la app tiene sus propias listas IPTV y su lista por defecto.
 *
 * [isVod] distingue el contenido bajo demanda (películas y series: se pueden
 * pausar y adelantar) de la emisión en directo (TV en vivo: sin barra de
 * progreso).
 */
enum class Section(
    val key: String,
    val defaultId: String,
    /** Vacío si la sección no trae ninguna lista de fábrica. */
    val defaultUrl: String,
    val defaultNameRes: Int,
    val isVod: Boolean,
    /** Solo un portal Xtream ofrece series con temporadas y episodios; una lista
     *  M3U también se puede usar en la sección de series como contenido individual. */
    val requiresXtream: Boolean = false
) {
    LIVE(
        key = "live",
        defaultId = "default-spa",
        defaultUrl = "https://iptv-org.github.io/iptv/languages/spa.m3u",
        defaultNameRes = R.string.default_playlist,
        isVod = false
    ),
    MOVIES(
        key = "movies",
        defaultId = "default-movies",
        defaultUrl = "https://dl.dropbox.com/scl/fi/iwj62ava3led1ww0hjeuf/Pelis-2.m3u?rlkey=n195hz705fewu7l5shsvl93tb&st=yx28ztrt&dl=0",
        defaultNameRes = R.string.default_movies_playlist,
        isVod = true
    ),
    SERIES(
        key = "series",
        defaultId = "default-series",
        defaultUrl = "",
        defaultNameRes = R.string.series,
        isVod = true
    );

    /** true si la sección arranca con una lista propia sin que el usuario añada nada. */
    val hasDefaultPlaylist: Boolean get() = defaultUrl.isNotEmpty()

    /** Sufijo de las claves guardadas. LIVE lo deja vacío para no perder las listas ya creadas. */
    val prefsSuffix: String get() = if (this == LIVE) "" else "_$key"

    companion object {
        fun fromKey(key: String?): Section = entries.firstOrNull { it.key == key } ?: LIVE
    }
}
