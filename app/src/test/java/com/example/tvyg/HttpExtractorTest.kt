package com.example.tvyg

import com.example.tvyg.extract.HttpExtractor
import com.example.tvyg.extract.StreamType
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpExtractorTest {

    @Test
    fun `extrae stream de var links hls2`() {
        val html = """
            <html><script>
              var links = {
                "hls2": "https://cdn.streamwish/a/master.m3u8?token=xyz",
                "hls4": "https://cdn.streamwish/b/master.m3u8?token=xyz"
              };
            </script></html>
        """.trimIndent()
        val result = HttpExtractor.findStreamInHtml(html, "https://streamwish.to/e/abc")!!
        assertEquals("https://cdn.streamwish/a/master.m3u8?token=xyz", result.url)
        assertEquals(StreamType.HLS, result.type)
    }

    @Test
    fun `extrae stream de file`() {
        val html = """const source = {"file":"https://host/playlist/index.m3u8"};"""
        val result = HttpExtractor.findStreamInHtml(html, "https://host/e/1")!!
        assertEquals("https://host/playlist/index.m3u8", result.url)
    }

    @Test
    fun `encuentra un m3u8 suelto en la pagina`() {
        val html = """<video src="https://cdn.host/video/master.m3u8#xy"></video>"""
        val result = HttpExtractor.findStreamInHtml(html, "https://host/e/2")!!
        assertEquals("https://cdn.host/video/master.m3u8", result.url)
    }

    @Test
    fun `devuelve null si no hay stream`() {
        val result = HttpExtractor.findStreamInHtml("<html>sin video</html>", "https://host/e/3")
        assertEquals(null, result)
    }

    @Test
    fun `h5 player extrae el token del reproductor`() {
        val html = """
            <script>
            const STREAM_TOKEN = "C/oRduxaC3jDRSblQAx0KUA==";
            const OTHER = "ignored";
            </script>
        """.trimIndent()
        assertEquals("C/oRduxaC3jDRSblQAx0KUA==", HttpExtractor.parseH5Token(html))
    }

    @Test
    fun `h5 player devuelve null sin token`() {
        assertEquals(null, HttpExtractor.parseH5Token("<html>sin token</html>"))
    }

    @Test
    fun `h5 player extrae el streamUrl del json`() {
        val json = """{"error":false,"streamUrl":"https:\/\/cdn.host\/video\/master.m3u8?token=x"}"""
        assertEquals("https:\\/\\/cdn.host\\/video\\/master.m3u8?token=x", HttpExtractor.parseStreamUrl(json))
    }

    @Test
    fun `lista servidores de una pagina riolame`() {
        val html = """
            <div class="servers">
              <button data-link="https://callistanise.com/embed/abc?popop=streamwish" data-name="vidhide">Vidhide</button>
              <button data-name="streamwish" data-link="https://vibuxer.com/e/xyz?popop=streamwish">Streamwish</button>
            </div>
        """.trimIndent()
        val servers = HttpExtractor.parseServerList(html)
        assertEquals(2, servers.size)
        assertEquals("vidhide", servers[0].name)
        assertEquals("https://callistanise.com/embed/abc?popop=streamwish", servers[0].url)
        assertEquals("streamwish", servers[1].name)
        assertEquals("https://vibuxer.com/e/xyz?popop=streamwish", servers[1].url)
    }

    @Test
    fun `pagina riolame sin servidores devuelve lista vacia`() {
        assertEquals(0, HttpExtractor.parseServerList("<html>sin servidores</html>").size)
    }

    @Test
    fun `episodio h5_player ofrece un unico servidor auto`() {
        val url = "https://api.cilo.lat/h5_player?id=abc"
        val servers = HttpExtractor.listServers(url, emptyMap())
        assertEquals(1, servers.size)
        assertEquals("Auto", servers[0].name)
        assertEquals(url, servers[0].url)
    }

    @Test
    fun `desempaqueta el packer de streamwish y encuentra el hls2`() {
        // Réplica del packer de Dean Edwards que usan StreamWish/VidHide: el
        // `.m3u8` no está en el HTML, se reconstruye al ejecutar la función.
        val html =
            "<script>eval(function(p,a,c,k,e,d){while(c--)if(k[c])" +
                "p=p.replace(new RegExp('\\\\b'+c.toString(a)+'\\\\b','g'),k[c]);" +
                "return p}('0 1={\"2\":\"3://4.5.6/7/8.9\"};',10,10," +
                "'var|links|hls2|https|cdn|example|com|video|master|m3u8'.split('|'),0,{}))</script>"
        val unpacked = HttpExtractor.unpackPacker(html)!!
        assertEquals("var links={\"hls2\":\"https://cdn.example.com/video/master.m3u8\"};", unpacked)

        val result = HttpExtractor.findStreamInHtml(unpacked, "https://streamwish.to/e/abc")!!
        assertEquals("https://cdn.example.com/video/master.m3u8", result.url)
    }

    @Test
    fun `devuelve null si no hay packer`() {
        assertEquals(null, HttpExtractor.unpackPacker("<html>sin packer</html>"))
        assertEquals(null, HttpExtractor.unpackPacker("<script>var a=1;</script>"))
    }
}
