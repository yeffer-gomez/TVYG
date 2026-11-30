package com.example.tvyg.tmdb

import com.google.gson.annotations.SerializedName
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.Path
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import com.example.tvyg.BuildConfig
import okhttp3.OkHttpClient
import android.util.Log
import java.util.concurrent.TimeUnit

/** Definición de la API v3 de TMDB para los endpoints que usa la app. */
interface TmdbApiService {

    @GET("search/movie")
    suspend fun searchMovie(
        @Query("api_key") apiKey: String,
        @Query("query") query: String,
        @Query("year") year: Int? = null,
        @Query("language") language: String = "es-ES",
        @Query("include_adult") includeAdult: Boolean = false
    ): SearchResponse

    @GET("movie/{id}")
    suspend fun movieDetails(
        @Path("id") id: Long,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = "es-ES"
    ): MovieDetails

    @GET("search/tv")
    suspend fun searchTv(
        @Query("api_key") apiKey: String,
        @Query("query") query: String,
        @Query("first_air_date_year") firstAirDateYear: Int? = null,
        @Query("language") language: String = "es-ES",
        @Query("include_adult") includeAdult: Boolean = false
    ): TvSearchResponse

    @GET("tv/{id}")
    suspend fun tvDetails(
        @Path("id") id: Long,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = "es-ES"
    ): TvDetails

    @GET("tv/popular")
    suspend fun popularTv(
        @Query("api_key") apiKey: String,
        @Query("language") language: String = "es-ES",
        @Query("page") page: Int = 1
    ): TvSearchResponse

    @GET("movie/popular")
    suspend fun popularMovies(
        @Query("api_key") apiKey: String,
        @Query("language") language: String = "es-ES",
        @Query("page") page: Int = 1
    ): SearchResponse
}

/** Respuesta de búsqueda de series: usa "name" donde las películas usan "title". */
data class TvSearchResponse(val results: List<TvSearchResult>)

data class TvSearchResult(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String,
    @SerializedName("original_name") val originalName: String = "",
    @SerializedName("first_air_date") val firstAirDate: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("vote_average") val voteAverage: Double = 0.0,
    @SerializedName("overview") val overview: String? = null,
    @SerializedName("genre_ids") val genreIds: List<Int> = emptyList()
)

/** Detalle de una serie. */
data class TvDetails(
    @SerializedName("id") val id: Long,
    @SerializedName("name") val name: String = "",
    @SerializedName("original_name") val originalName: String = "",
    @SerializedName("first_air_date") val firstAirDate: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("overview") val overview: String? = null,
    @SerializedName("vote_average") val voteAverage: Double = 0.0,
    @SerializedName("genres") val genres: List<GenreItem> = emptyList()
)

/** Respuesta de búsqueda: lista de películas candidatas. */
data class SearchResponse(val results: List<SearchResult>)

data class SearchResult(
    @SerializedName("id") val id: Long,
    @SerializedName("title") val title: String,
    @SerializedName("original_title") val originalTitle: String = "",
    @SerializedName("release_date") val releaseDate: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("vote_average") val voteAverage: Double = 0.0,
    @SerializedName("overview") val overview: String? = null,
    @SerializedName("genre_ids") val genreIds: List<Int> = emptyList()
)

/** Detalle de una película. */
data class MovieDetails(
    @SerializedName("id") val id: Long,
    @SerializedName("title") val title: String = "",
    @SerializedName("original_title") val originalTitle: String = "",
    @SerializedName("release_date") val releaseDate: String? = null,
    @SerializedName("poster_path") val posterPath: String? = null,
    @SerializedName("backdrop_path") val backdropPath: String? = null,
    @SerializedName("overview") val overview: String? = null,
    @SerializedName("vote_average") val voteAverage: Double = 0.0,
    @SerializedName("genres") val genres: List<GenreItem> = emptyList(),
    @SerializedName("runtime") val runtime: Int = 0
)

data class GenreItem(
    @SerializedName("name") val name: String = ""
)

/**
 * Cliente de bajo nivel sobre la API de TMDB con el token embebido vía
 * BuildConfig. No expone el token fuera de aquí.
 */
class TmdbClient {

    private val apiKey = BuildConfig.TMDB_API_TOKEN

    private val service: TmdbApiService by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        Retrofit.Builder()
            .baseUrl("https://api.themoviedb.org/3/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(TmdbApiService::class.java)
    }

    /** @return metadata completa, o null si hay resultado útil. Lanza si la red falla. */
    suspend fun findMovie(query: String, year: Int?): TmdbMetadata? {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return null

        val result: SearchResult? = try {
            val resp = service.searchMovie(apiKey, query, year = year)
            resp.results.firstOrNull { it.title.isNotBlank() }
        } catch (e: Exception) {
            // Un fallo de red NO es "no encontrado": se propaga para que quien
            // llama lo distinga y no lo guarde como NOT_FOUND.
            throw e
        } ?: return null

        // Alias no nulo: dentro de los lambdas de ifBlank Kotlin no mantiene el
        // smart-cast sobre la variable nullable capturada.
        val hit: SearchResult = result ?: return null

        val details = try {
            service.movieDetails(id = hit.id, apiKey = apiKey)
        } catch (_: Exception) {
            MovieDetails(hit.id)
        }

        return TmdbMetadata(
            videoUrl = "",
            title = details.title.ifBlank { hit.title },
            originalTitle = details.originalTitle.ifBlank { hit.originalTitle },
            year = parseYear(details.releaseDate).ifNull(parseYear(hit.releaseDate)),
            tmdbId = details.id.takeIf { it != 0L } ?: hit.id,
            posterPath = pick(details.posterPath, hit.posterPath),
            backdropPath = pick(details.backdropPath, hit.backdropPath),
            overview = pick(details.overview, hit.overview),
            genres = details.genres.joinToString(", ") { it.name },
            rating = if (details.voteAverage != 0.0) details.voteAverage else hit.voteAverage,
            metadataStatus = MetadataStatus.READY
        )
    }

    private fun parseYear(releaseDate: String?): Int? =
        releaseDate?.takeIf { it.length >= 4 }?.take(4)?.toIntOrNull()

    private fun Int?.ifNull(other: Int?): Int = this ?: other ?: 0

    /** Primera cadena no vacía de las dos; si ninguna, cadena vacía. */
    private fun pick(a: String?, b: String?): String =
        (a?.takeIf { it.isNotBlank() } ?: b).orEmpty()

    /** Como [findMovie] pero para series: TMDB usa "name" y "first_air_date". */
    suspend fun findTv(query: String, year: Int?): TmdbMetadata? {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return null

        val result: TvSearchResult? = try {
            val resp = service.searchTv(apiKey, query, firstAirDateYear = year)
            resp.results.firstOrNull { it.name.isNotBlank() }
        } catch (e: Exception) {
            throw e
        } ?: return null

        val hit: TvSearchResult = result ?: return null

        val details = try {
            service.tvDetails(id = hit.id, apiKey = apiKey)
        } catch (_: Exception) {
            TvDetails(hit.id)
        }

        return TmdbMetadata(
            videoUrl = "",
            title = details.name.ifBlank { hit.name },
            originalTitle = details.originalName.ifBlank { hit.originalName },
            year = parseYear(details.firstAirDate).ifNull(parseYear(hit.firstAirDate)),
            tmdbId = details.id.takeIf { it != 0L } ?: hit.id,
            posterPath = pick(details.posterPath, hit.posterPath),
            backdropPath = pick(details.backdropPath, hit.backdropPath),
            overview = pick(details.overview, hit.overview),
            genres = details.genres.joinToString(", ") { it.name },
            rating = if (details.voteAverage != 0.0) details.voteAverage else hit.voteAverage,
            metadataStatus = MetadataStatus.READY
        )
    }

    /**
     * Series populares de TMDB para armar el catálogo del apartado Series.
     * TMDB devuelve 20 por página: se piden varias páginas para cargar ~[count]
     * títulos (por defecto 50) y se evitan duplicados por id.
     */
    suspend fun popularTv(count: Int = CATALOG_COUNT): List<TvSearchResult> {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return emptyList()
        val pages = (count / TMDB_PAGE_SIZE) + 1
        // Una página que falle (timeout, rate limit…) no tumba el catálogo:
        // se omite y se sigue con las demás. Pero si fallan todas se propaga el
        // error, para que la pantalla muestre "no se pudo cargar" en vez de un
        // engañoso "sin resultados".
        var lastError: Exception? = null
        val results = (1..pages).mapNotNull { page ->
            try {
                service.popularTv(apiKey, page = page).results
            } catch (e: Exception) {
                Log.w(TAG, "popularTv page=$page failed", e)
                lastError = e
                null
            }
        }.flatten()
        lastError?.let { if (results.isEmpty()) throw it }
        return results.asSequence()
            .distinctBy { it.id }
            .take(count)
            .filter { it.name.isNotBlank() }
            .toList()
    }

    /** Búsqueda de series en TMDB para el apartado Series. */
    suspend fun searchTv(query: String): List<TvSearchResult> {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return emptyList()
        return service.searchTv(apiKey, query).results
            .filter { it.name.isNotBlank() }
    }

    /** Detalle completo de una serie (p. ej. géneros) a partir de su id TMDB. */
    suspend fun tvDetailsFull(id: Long): TvDetails =
        service.tvDetails(id = id, apiKey = apiKey)

    /**
     * Películas populares de TMDB para armar el catálogo del apartado Películas.
     * TMDB devuelve 20 por página: se piden varias páginas para cargar ~[count]
     * títulos (por defecto 50) y se evitan duplicados por id.
     */
    suspend fun popularMovies(count: Int = CATALOG_COUNT): List<SearchResult> {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return emptyList()
        val pages = (count / TMDB_PAGE_SIZE) + 1
        // Una página que falle (timeout, rate limit…) no tumba el catálogo:
        // se omite y se sigue con las demás. Pero si fallan todas se propaga el
        // error, para que la pantalla muestre "no se pudo cargar" en vez de un
        // engañoso "sin resultados".
        var lastError: Exception? = null
        val results = (1..pages).mapNotNull { page ->
            try {
                service.popularMovies(apiKey, page = page).results
            } catch (e: Exception) {
                Log.w(TAG, "popularMovies page=$page failed", e)
                lastError = e
                null
            }
        }.flatten()
        lastError?.let { if (results.isEmpty()) throw it }
        return results.asSequence()
            .distinctBy { it.id }
            .take(count)
            .filter { it.title.isNotBlank() }
            .toList()
    }

    /** Búsqueda de películas en TMDB para el apartado Películas. */
    suspend fun searchMovies(query: String): List<SearchResult> {
        if (BuildConfig.TMDB_API_TOKEN.isBlank()) return emptyList()
        return service.searchMovie(apiKey, query).results
            .filter { it.title.isNotBlank() }
    }

    /** Detalle completo de una película (géneros, sinopsis…) a partir de su id TMDB. */
    suspend fun movieDetailsFull(id: Long): MovieDetails =
        service.movieDetails(id = id, apiKey = apiKey)

    /** URL (w500) de un póster de TMDB; el path debe venir con su barra inicial. */
    fun posterUrl(posterPath: String): String =
        if (posterPath.isBlank()) "" else "https://image.tmdb.org/t/p/w500$posterPath"

    /** URL (w300 TV / w1280 móvil) de un fondo de TMDB. */
    fun backdropUrl(backdropPath: String, television: Boolean): String {
        if (backdropPath.isBlank()) return ""
        val size = if (television) 300 else 1280
        return "https://image.tmdb.org/t/p/w$size$backdropPath"
    }

    companion object {
        private const val TAG = "TmdbClient"

        /** Elementos que se cargan en el catálogo (películas y series). */
        const val CATALOG_COUNT = 50

        /** Títulos que devuelve TMDB por página. */
        private const val TMDB_PAGE_SIZE = 20
    }
}
