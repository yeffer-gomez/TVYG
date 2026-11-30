package com.example.tvyg

import com.example.tvyg.backend.BixBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El emparejamiento por título del backend Bix compara por PALABRAS, no por
 * substring. Un substring ("M", "¡Piratas!", "Venganza"…) está contenido en
 * casi cualquier título y hacía que distintas películas resolvieran al mismo
 * servidor y reprodujeran la misma cinta.
 */
class BixTitleMatchTest {

    @Test
    fun `normaliza quita acentos mayusculas y simbolos`() {
        assertEquals("spiderman un nuevo dia mala calidad",
            BixBackend.normalize("Spider-Man: Un nuevo día( Mala calidad)"))
    }

    @Test
    fun `titulo corto del catalogo no empareja por substring`() {
        // "m" está dentro de casi todo: no debe resolver nada por sí sola.
        assertFalse(BixBackend.partialMatch("m", "spiderman brand new day"))
        assertFalse(BixBackend.partialMatch("m", "avatar aang el ultimo maestro del aire"))
    }

    @Test
    fun `palabra suelta del catalogo no empareja con cartelera`() {
        // "¡Piratas!" y "Venganza" existen así en el catálogo del servidor.
        assertFalse(BixBackend.partialMatch("piratas", "piratas del caribe en mareas misteriosas"))
        assertFalse(BixBackend.partialMatch("venganza", "piratas del caribe la venganza de salazar"))
    }

    @Test
    fun `peliculas que comparten prefijo no se confunden`() {
        assertFalse(BixBackend.partialMatch(
            "piratas del caribe en mareas misteriosas",
            "piratas del caribe en el fin del mundo"))
        assertFalse(BixBackend.partialMatch(
            "piratas del caribe la maldicion de la perla negra",
            "piratas del caribe en el fin del mundo"))
    }

    @Test
    fun `el buscado de una palabra no empareja contra titulo largo`() {
        assertFalse(BixBackend.partialMatch("spiderman brand new day", "m"))
    }

    @Test
    fun `subtitulo entre parentesis del catalogo si empareja`() {
        assertTrue(BixBackend.partialMatch(
            "spiderman un nuevo dia mala calidad", "spiderman un nuevo dia"))
    }

    @Test
    fun `sufijo extra del catalogo si empareja`() {
        assertTrue(BixBackend.partialMatch(
            "piratas del caribe la venganza de salazar",
            "piratas del caribe la venganza de salazar latino"))
    }

    @Test
    fun `titulo localizado no empareja con el original en ingles`() {
        // "Vengadores: Infinity War" no debe caer en un título en inglés por
        // palabras compartidas: "vengadores" no está en "Avengers: Infinity War".
        val index = listOf("avengers infinity war")
        assertFalse(BixBackend.matchesIndex("vengadores infinity war", index))
    }

    @Test
    fun `titulo original en ingles si empareja por exacto`() {
        assertTrue(BixBackend.matchesIndex(
            "avengers infinity war", listOf("avengers infinity war")))
    }

    @Test
    fun `frase corta comun del catalogo no cae en varios titulos`() {
        // "El final" y "En llamas" (2 palabras) están dentro de títulos
        // distintos; de emparejar, dos películas reproducirían lo mismo.
        assertFalse(BixBackend.partialMatch("el final", "el final de oak street"))
        assertFalse(BixBackend.partialMatch("el final", "jackass jackass lo mejor para el final"))
        assertFalse(BixBackend.partialMatch("en llamas", "posesion infernal en llamas"))
        assertFalse(BixBackend.partialMatch("en llamas", "prision en llamas"))
    }

    @Test
    fun `pero la frase corta si empareja por coincidencia exacta`() {
        assertTrue(BixBackend.matchesIndex("el final", listOf("el final")))
    }
}