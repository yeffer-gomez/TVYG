package com.example.tvyg

import com.example.tvyg.tmdb.TmdbGenres
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbGenresTest {

    @Test
    fun `traduce ids de genero a nombres espanol`() {
        assertEquals(listOf("Acción", "Comedia"), TmdbGenres.namesFor(listOf(28, 35)))
        assertEquals(listOf("Aventura"), TmdbGenres.namesFor(listOf(12)))
    }

    @Test
    fun `ignora ids desconocidos y no duplica`() {
        assertEquals(listOf("Terror", "Drama"), TmdbGenres.namesFor(listOf(27, 9999, 18, 27)))
    }

    @Test
    fun `lista vacia devuelve lista vacia`() {
        assertEquals(emptyList<String>(), TmdbGenres.namesFor(emptyList()))
    }

    @Test
    fun `nombre a id y viceversa son consistentes`() {
        assertEquals(28, TmdbGenres.idFor("Acción"))
        assertNull(TmdbGenres.idFor("Género inventado"))
    }
}
