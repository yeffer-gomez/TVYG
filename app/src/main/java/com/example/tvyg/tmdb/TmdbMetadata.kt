package com.example.tvyg.tmdb

/**
 * Información de una película obtenida de TMDB, lista para persistir.
 *
 * Guardada localmente (ver [MovieMetadataStore]) por URL de vídeo para no volver
 * a consultar la API en cada arranque.
 */
data class TmdbMetadata(
    /** URL del vídeo M3U que enriquece este registro (clave del store). */
    val videoUrl: String,
    val title: String,
    val originalTitle: String = "",
    /** Año de estreno, extraído del título (ej. "2009") si no viene de TMDB. */
    val year: Int = 0,
    val tmdbId: Long = 0,
    val posterPath: String = "",
    val backdropPath: String = "",
    val overview: String = "",
    /** Géneros como "Acción, Aventura". */
    val genres: String = "",
    /** Valoración 0..10. */
    val rating: Double = 0.0,
    val metadataStatus: MetadataStatus = MetadataStatus.READY,
    /** Época de la última consulta, para reintentar los NOT_FOUND viejos. */
    val lastUpdated: Long = System.currentTimeMillis()
)

/** Si la búsqueda en TMDB terminó con éxito conviene no repetirla en cada arranque. */
enum class MetadataStatus {
    /** Hay metadatos reales. */
    READY,
    /** Se consultó y TMDB no encontró nada: se guarda para no reintentar de golpe. */
    NOT_FOUND
}
