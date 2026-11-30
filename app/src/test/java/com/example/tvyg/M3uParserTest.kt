package com.example.tvyg

import com.example.tvyg.m3u.M3uParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    @Test
    fun `lee los atributos de EXTINF`() {
        val channels = M3uParser.parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="la1.es" tvg-logo="http://logo/1.png" group-title="Nacionales",La 1
            http://servidor/la1
            """.trimIndent()
        )

        assertEquals(1, channels.size)
        assertEquals("La 1", channels[0].name)
        assertEquals("la1.es", channels[0].tvgId)
        assertEquals("http://logo/1.png", channels[0].logo)
        assertEquals("Nacionales", channels[0].group)
        assertEquals("http://servidor/la1", channels[0].url)
    }

    @Test
    fun `lee el numero de canal en sus distintas grafias`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1 tvg-chno="379",RCN HD
            http://servidor/rcn
            #EXTINF:-1 tvg-num="380",RCN HD+
            http://servidor/rcn2
            #EXTINF:-1 channel-number="381",RCN FHD
            http://servidor/rcn3
            #EXTINF:-1 tvg-chno="382.0",RCN Novelas
            http://servidor/rcn4
            """.trimIndent()
        )

        assertEquals(listOf(379, 380, 381, 382), channels.map { it.number })
    }

    @Test
    fun `sin numero de canal queda a cero`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1 tvg-id="x",Canal
            http://servidor/canal
            #EXTINF:-1 tvg-chno="no-es-un-numero",Otro
            http://servidor/otro
            """.trimIndent()
        )

        assertEquals(listOf(0, 0), channels.map { it.number })
    }

    @Test
    fun `el nombre conserva las comas`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1 tvg-id="x",Canal 5, HD
            http://servidor/5
            """.trimIndent()
        )

        assertEquals("Canal 5, HD", channels[0].name)
    }

    @Test
    fun `EXTGRP define la categoria en linea aparte`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1,Canal
            #EXTGRP:Deportes
            http://servidor/canal
            """.trimIndent()
        )

        assertEquals("Deportes", channels[0].group)
    }

    @Test
    fun `sin categoria se usa el texto por defecto`() {
        val channels = M3uParser.parse("#EXTINF:-1,Canal\nhttp://servidor/canal")

        assertEquals("Sin categoría", channels[0].group)
    }

    @Test
    fun `una lista plana sin EXTINF usa el nombre del fichero`() {
        val channels = M3uParser.parse("http://servidor/ruta/canal7.m3u8?token=abc")

        assertEquals(1, channels.size)
        assertEquals("canal7.m3u8", channels[0].name)
    }

    // ------------------------------------------------ Directivas (P3)

    @Test
    fun `EXTVLCOPT aporta user agent y referer`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1,Canal
            #EXTVLCOPT:http-user-agent=Mozilla/5.0 Prueba
            #EXTVLCOPT:http-referrer=https://portal.example/
            http://servidor/canal
            """.trimIndent()
        )

        assertEquals("Mozilla/5.0 Prueba", channels[0].headers["User-Agent"])
        assertEquals("https://portal.example/", channels[0].headers["Referer"])
    }

    @Test
    fun `los parametros tras la barra vertical se vuelven cabeceras`() {
        val channels = M3uParser.parse(
            "#EXTINF:-1,Canal\n" +
                    "http://servidor/canal|User-Agent=AgenteX&Referer=https://portal.example/"
        )

        // La URL queda limpia: es la clave de favoritos y del canal en curso.
        assertEquals("http://servidor/canal", channels[0].url)
        assertEquals("AgenteX", channels[0].headers["User-Agent"])
        assertEquals("https://portal.example/", channels[0].headers["Referer"])
    }

    @Test
    fun `los valores porcentuales se descodifican y los signos mas se respetan`() {
        val channels = M3uParser.parse(
            "http://a/1|Referer=https%3A%2F%2Fportal.example%2F\n" +
                    "http://b/2|User-Agent=Agente+Con+Mas"
        )

        assertEquals("https://portal.example/", channels[0].headers["Referer"])
        // Sin '%' no se descodifica: URLDecoder convertiría los '+' en espacios.
        assertEquals("Agente+Con+Mas", channels[1].headers["User-Agent"])
    }

    @Test
    fun `KODIPROP aporta el DRM`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1,Canal
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            #KODIPROP:inputstream.adaptive.license_key=https://licencias.example/wv
            http://servidor/canal
            """.trimIndent()
        )

        assertEquals("com.widevine.alpha", channels[0].licenseType)
        assertEquals("https://licencias.example/wv", channels[0].licenseKey)
    }

    @Test
    fun `las directivas no se arrastran al canal siguiente`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1,Con cabecera
            #EXTVLCOPT:http-user-agent=AgenteX
            http://servidor/1
            #EXTINF:-1,Sin cabecera
            http://servidor/2
            """.trimIndent()
        )

        assertEquals("AgenteX", channels[0].headers["User-Agent"])
        assertTrue(channels[1].headers.isEmpty())
    }

    @Test
    fun `las directivas desconocidas se ignoran`() {
        val channels = M3uParser.parse(
            """
            #EXTINF:-1,Canal
            #EXTVLCOPT:network-caching=1000
            #EXTHTTP:{"cookie":"x"}
            http://servidor/canal
            """.trimIndent()
        )

        assertEquals(1, channels.size)
        assertTrue(channels[0].headers.isEmpty())
    }

    // ------------------------------------------------------- EPG (P3)

    @Test
    fun `lee la url de la guia de la cabecera`() {
        val url = M3uParser.parseEpgUrl(
            """
            #EXTM3U url-tvg="http://guia.example/epg.xml.gz" x-tvg-url="http://otra/epg.xml"
            #EXTINF:-1,Canal
            http://servidor/canal
            """.trimIndent()
        )

        assertEquals("http://guia.example/epg.xml.gz", url)
    }

    @Test
    fun `de varias guias encadenadas se toma la primera`() {
        val url = M3uParser.parseEpgUrl(
            """#EXTM3U x-tvg-url="http://uno/epg.xml,http://dos/epg.xml""""
        )

        assertEquals("http://uno/epg.xml", url)
    }

    @Test
    fun `sin cabecera EXTM3U no hay guia`() {
        assertNull(M3uParser.parseEpgUrl("#EXTINF:-1,Canal\nhttp://servidor/canal"))
    }

    @Test
    fun `sin atributo de guia devuelve nulo`() {
        assertNull(M3uParser.parseEpgUrl("#EXTM3U\n#EXTINF:-1,Canal\nhttp://servidor/canal"))
    }
}
