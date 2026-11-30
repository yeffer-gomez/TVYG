package com.example.tvyg

import com.example.tvyg.epg.EpgGuide
import com.example.tvyg.epg.EpgProgramme
import com.example.tvyg.epg.XmltvParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * El parseo del XML necesita el runtime de Android, así que aquí se cubre la
 * conversión de fechas de XMLTV y la resolución de "ahora / luego", que son las
 * dos piezas donde es fácil equivocarse.
 */
class XmltvParserTest {

    @Test
    fun `interpreta la hora sin desplazamiento como UTC`() {
        // 2024-01-01 12:00:00 UTC
        assertEquals(1_704_110_400_000L, XmltvParser.parseTime("20240101120000"))
    }

    @Test
    fun `resta el desplazamiento positivo para llegar a UTC`() {
        // Las 12:00 en +0100 son las 11:00 UTC
        assertEquals(1_704_106_800_000L, XmltvParser.parseTime("20240101120000 +0100"))
    }

    @Test
    fun `suma el desplazamiento negativo`() {
        // Las 12:00 en -0500 son las 17:00 UTC
        assertEquals(1_704_128_400_000L, XmltvParser.parseTime("20240101120000 -0500"))
    }

    @Test
    fun `acepta la forma corta sin segundos`() {
        assertEquals(1_704_110_400_000L, XmltvParser.parseTime("202401011200"))
    }

    @Test
    fun `devuelve cero si la fecha no es utilizable`() {
        assertEquals(0L, XmltvParser.parseTime(""))
        assertEquals(0L, XmltvParser.parseTime("2024"))
        assertEquals(0L, XmltvParser.parseTime("sin fecha"))
    }

    // ------------------------------------------------ Ahora y luego

    private val guide = EpgGuide(
        mapOf(
            "la1.es" to listOf(
                EpgProgramme("la1.es", "Telediario", 1_000L, 2_000L),
                EpgProgramme("la1.es", "El tiempo", 2_000L, 3_000L)
            )
        )
    )

    @Test
    fun `resuelve el programa en emision y el siguiente`() {
        val slot = guide.nowAndNext("la1.es", now = 1_500L)

        assertEquals("Telediario", slot.now?.title)
        assertEquals("El tiempo", slot.next?.title)
    }

    @Test
    fun `en el ultimo programa no hay siguiente`() {
        val slot = guide.nowAndNext("la1.es", now = 2_500L)

        assertEquals("El tiempo", slot.now?.title)
        assertNull(slot.next)
    }

    @Test
    fun `antes de que empiece la guia solo hay siguiente`() {
        val slot = guide.nowAndNext("la1.es", now = 500L)

        assertNull(slot.now)
        assertEquals("Telediario", slot.next?.title)
    }

    @Test
    fun `terminada la guia no hay nada`() {
        val slot = guide.nowAndNext("la1.es", now = 9_000L)

        assertNull(slot.now)
        assertNull(slot.next)
    }

    @Test
    fun `un canal sin guia o sin identificador no falla`() {
        assertNull(guide.nowAndNext("desconocido.es", now = 1_500L).now)
        assertNull(guide.nowAndNext("", now = 1_500L).now)
    }

    @Test
    fun `el progreso se calcula sobre la duracion del programa`() {
        val programme = EpgProgramme("x", "Programa", 1_000L, 2_000L)

        assertEquals(0, programme.progress(1_000L))
        assertEquals(50, programme.progress(1_500L))
        assertEquals(100, programme.progress(5_000L))
    }
}
