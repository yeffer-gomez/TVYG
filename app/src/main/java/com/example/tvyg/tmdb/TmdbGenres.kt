package com.example.tvyg.tmdb

/**
 * Catálogo de géneros de TMDB.
 *
 * TMDB asigna a películas y series unos [identificadores numéricos de género
 * _estándar_][genreIds] que comparten la mayoría de los títulos. Aquí se traducen
 * a nombres legibles en español para construir los chips de filtrado del
 * catálogo ("Acción", "Aventura", "Comedia"…).
 *
 * La lista cubre los géneros comunes de cine y serie; los que falten pueden
 * añadirse bajo su id, sin tocar el resto del código.
 */
object TmdbGenres {

    private val NAMES = mapOf(
        // Cine y serie comparten casi todos.
        28 to "Acción",
        12 to "Aventura",
        16 to "Animación",
        35 to "Comedia",
        80 to "Crimen",
        99 to "Documental",
        18 to "Drama",
        10751 to "Familia",
        14 to "Fantasía",
        36 to "Historia",
        27 to "Terror",
        10402 to "Música",
        9648 to "Misterio",
        10749 to "Romance",
        878 to "Ciencia ficción",
        10770 to "Película de TV",
        53 to "Suspense",
        10752 to "Bélico",
        37 to "Western",
        // Solo series.
        10759 to "Acción y aventura",
        10762 to "Infantil",
        10763 to "Noticias",
        10764 to "Reality",
        10765 to "Sci-Fi y fantasía",
        10766 to "Culebrón",
        10767 to "Talk show",
        10768 to "Guerra y política"
    )

    /** Nombre en español de los ids dados, en orden de aparición, sin duplicados. */
    fun namesFor(genreIds: List<Int>): List<String> =
        genreIds.mapNotNull { NAMES[it] }.distinct()

    /** El género (id) al que corresponde [name], o null si no se conoce. */
    fun idFor(name: String): Int? =
        NAMES.entries.firstOrNull { it.value == name }?.key
}
