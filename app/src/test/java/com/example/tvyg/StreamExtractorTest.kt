package com.example.tvyg

import com.example.tvyg.extract.ProviderHeaders
import com.example.tvyg.extract.StreamClassifier
import com.example.tvyg.extract.StreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamClassifierTest {

    @Test
    fun `reconoce m3u8 directo`() {
        assertTrue(StreamClassifier.isHls("https://cdn.ejemplo/video/master.m3u8"))
        assertTrue(StreamClassifier.isHls("https://host/playlist/index.m3u8?token=abc"))
    }

    @Test
    fun `reconoce m3u8 por query`() {
        assertTrue(StreamClassifier.isHls("https://host/api?format=m3u8"))
        assertTrue(StreamClassifier.isHls("https://host/video?type=m3u8&x=1"))
    }

    @Test
    fun `rechaza extensiones no stream`() {
        assertFalse(StreamClassifier.isHls("https://host/pagina.html"))
        assertFalse(StreamClassifier.isHls("https://host/img.png"))
        assertFalse(StreamClassifier.isHls(""))
        assertFalse(StreamClassifier.isHls(null))
    }

    @Test
    fun `clasifica mp4 directo`() {
        assertEquals(StreamType.MP4, StreamClassifier.classify("https://host/video.mp4?dl=1"))
    }

    @Test
    fun `clasifica proveedor custom`() {
        assertEquals(StreamType.CUSTOM, StreamClassifier.classify("https://filemoon.sx/e/xyz"))
        assertEquals(StreamType.CUSTOM, StreamClassifier.classify("https://streamwish.to/e/xyz"))
    }

    @Test
    fun `clasifica pagina embed`() {
        assertEquals(StreamType.EMBED, StreamClassifier.classify("https://host/pelicula/123"))
    }
}

class ProviderHeadersTest {

    @Test
    fun `filemoon pide referer origin y user agent de navegador`() {
        val headers = ProviderHeaders.forUrl("https://filemoon.sx/e/AbC123")
        assertEquals("Mozilla/5.0", headers["User-Agent"]!!.substring(0, 11))
        assertEquals("https://filemoon.sx", headers["Referer"])
        assertEquals("https://filemoon.sx", headers["Origin"])
    }

    @Test
    fun `las cabeceras declaradas por la lista tienen prioridad`() {
        val headers = ProviderHeaders.forUrl(
            "https://filemoon.sx/e/AbC123",
            existing = mapOf("Referer" to "https://miportal/")
        )
        assertEquals("https://miportal/", headers["Referer"])
    }

    @Test
    fun `un m3u8 normal no pide origen`() {
        val headers = ProviderHeaders.forUrl("https://cdn.midominio/video/master.m3u8")
        assertTrue(headers["Origin"] == null)
    }
}
