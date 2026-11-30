package com.example.tvyg

import com.example.tvyg.tmdb.MovieDetails
import com.example.tvyg.tmdb.SearchResult
import com.example.tvyg.tmdb.TvDetails
import com.example.tvyg.tmdb.TvSearchResult
import com.google.gson.Gson
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * TMDB devuelve `null` explícito en campos como poster_path (p. ej. películas
 * antiguas de Avatar). Gson lo asigna DIRECTAMENTE aunque el campo Kotlin tenga
 * default no nulo: estos tests garantizan que el modelo lo admite y que la app
 * no puede estrellarse al tratar esos campos como String no nula.
 */
class TmdbModelsTest {

    private val gson = Gson()

    @Test
    fun searchResult_acceptsExplicitNullMediaFields() {
        val result = gson.fromJson(
            """
            {
              "id": 1295181,
              "title": "Avatar",
              "original_title": "Avatar",
              "release_date": null,
              "poster_path": null,
              "backdrop_path": null,
              "overview": null,
              "vote_average": 0.0,
              "genre_ids": []
            }
            """.trimIndent(),
            SearchResult::class.java
        )
        assertNull(result.posterPath)
        assertNull(result.backdropPath)
        assertNull(result.releaseDate)
        assertNull(result.overview)
    }

    @Test
    fun tvSearchResult_acceptsExplicitNullFields() {
        val result = gson.fromJson(
            """
            {
              "id": 1,
              "name": "Serie",
              "original_name": "",
              "first_air_date": null,
              "poster_path": null,
              "backdrop_path": null,
              "overview": null
            }
            """.trimIndent(),
            TvSearchResult::class.java
        )
        assertNull(result.firstAirDate)
        assertNull(result.posterPath)
        assertNull(result.backdropPath)
    }

    @Test
    fun details_acceptExplicitNullFields() {
        val movie = gson.fromJson(
            """{"id": 1, "poster_path": null}""",
            MovieDetails::class.java
        )
        assertNull(movie.posterPath)
        val tv = gson.fromJson(
            """{"id": 1, "backdrop_path": null}""",
            TvDetails::class.java
        )
        assertNull(tv.backdropPath)
    }

    /**
     * Gson NO aplica los defaults de Kotlin: un campo ausente en el JSON llega
     * como null aunque el modelo lo declare no nulo con valor por defecto. Por
     * eso todo uso de estos campos debe tolerar null.
     */
    @Test
    fun gsonIgnoresKotlinNonNullDefaults() {
        val movie = gson.fromJson(
            """{"id": 1}""",
            MovieDetails::class.java
        )
        assertNull(movie.title)
        assertNull(movie.releaseDate)
    }
}