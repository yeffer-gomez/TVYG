package com.example.tvyg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regresión de la etiqueta de calidad y el monograma de los servidores.
 * La calidad busca pistas en el nombre/URL con prioridad CAM > 4K > HD.
 */
class ServerQualityTest {

    @Test
    fun camGanaSiempreAunqueLleveHd() {
        assertEquals(StreamQuality.CAM, ServerQuality.guess("Avatar HD CAM", "https://x.com/v.mp4"))
    }

    @Test
    fun camPorNombre() {
        assertEquals(StreamQuality.CAM, ServerQuality.guess("Avatar (2009) CAM", ""))
    }

    @Test
    fun uhdBusca4kUhdY2160() {
        assertEquals(StreamQuality.UHD, ServerQuality.guess("Avatar Remux 4K", ""))
        assertEquals(StreamQuality.UHD, ServerQuality.guess("Avatar UHD", ""))
    }

    @Test
    fun hdPorResolucionYFuente() {
        assertEquals(StreamQuality.HD, ServerQuality.guess("Avatar 1080p", ""))
        assertEquals(StreamQuality.HD, ServerQuality.guess("Avatar 720p", ""))
        assertEquals(StreamQuality.HD, ServerQuality.guess("Avatar Web-DL", ""))
        assertEquals(StreamQuality.HD, ServerQuality.guess("Avatar WEBRip", ""))
    }

    @Test
    fun sinCalidadDevuelveNull() {
        assertNull(ServerQuality.guess("streamwish", "https://sbplay.one/embed/abc"))
        assertNull(ServerQuality.guess("", "https://cd-srv/stream/1234.mp4"))
    }

    @Test
    fun monogramaTaxaYCapitulo() {
        assertEquals("A", ServerQuality.monogram("1x02 · Avatar"))
        assertEquals("L", ServerQuality.monogram("La Casa de Papel"))
        assertEquals("P", ServerQuality.monogram("Pelis 2"))
    }

    @Test
    fun monogramaEpSinLetra() {
        assertEquals("EP", ServerQuality.monogram("1234"))
    }

    @Test
    fun elColorDelMonogramaEsEstable() {
        assertEquals(
            ServerQuality.monogramColorIndex("StreamWish"),
            ServerQuality.monogramColorIndex("StreamWish")
        )
    }
}