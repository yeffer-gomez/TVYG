package com.example.tvyg

import com.example.tvyg.m3u.Playlist
import com.example.tvyg.m3u.PlaylistType
import com.example.tvyg.xtream.XtreamApi
import com.example.tvyg.xtream.XtreamParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamParserTest {

    private val account = Playlist(
        id = "1",
        name = "Portal",
        url = "http://portal.example:8080",
        type = PlaylistType.XTREAM,
        username = "usuario",
        password = "clave"
    )

    private val categories = """
        [{"category_id":"1","category_name":"Deportes"},
         {"category_id":"2","category_name":"Cine"}]
    """.trimIndent()

    // ------------------------------------------------------- URLs

    @Test
    fun `normaliza el servidor escrito de cualquier forma`() {
        val forms = listOf(
            "portal.example:8080",
            "http://portal.example:8080",
            "http://portal.example:8080/",
            "http://portal.example:8080/player_api.php?username=x"
        )

        forms.forEach { host ->
            assertEquals(
                "http://portal.example:8080",
                XtreamApi.baseUrl(account.copy(url = host))
            )
        }
    }

    @Test
    fun `construye las urls de reproduccion de cada tipo`() {
        assertEquals(
            "http://portal.example:8080/live/usuario/clave/55.m3u8",
            XtreamApi.liveStreamUrl(account, "55")
        )
        assertEquals(
            "http://portal.example:8080/movie/usuario/clave/77.mkv",
            XtreamApi.movieUrl(account, "77", "mkv")
        )
        assertEquals(
            "http://portal.example:8080/series/usuario/clave/99.mp4",
            XtreamApi.episodeUrl(account, "99", "")
        )
    }

    @Test
    fun `la cuenta se escapa en la query`() {
        val raro = account.copy(username = "us uario", password = "a&b")
        val url = XtreamApi.action(raro, XtreamApi.ACTION_LIVE_STREAMS)

        assertTrue(url.contains("username=us+uario"))
        assertTrue(url.contains("password=a%26b"))
    }

    // ------------------------------------------------- Categorías

    @Test
    fun `lee las categorias`() {
        val parsed = XtreamParser.parseCategories(categories)

        assertEquals(2, parsed.size)
        assertEquals("Deportes", parsed["1"])
    }

    @Test
    fun `una respuesta de error no revienta`() {
        val error = """{"user_info":{"auth":0},"message":"cuenta caducada"}"""

        assertTrue(XtreamParser.parseCategories(error).isEmpty())
        assertTrue(XtreamParser.parseLiveStreams(error, account).isEmpty())
        assertTrue(XtreamParser.parseSeries(error).isEmpty())
        assertTrue(XtreamParser.parseEpisodes(error, account).isEmpty())
    }

    // ------------------------------------------------ Canales en vivo

    @Test
    fun `convierte los canales en vivo`() {
        val streams = """
            [{"name":"La 1","stream_id":55,"stream_icon":"http://logo/1.png",
              "epg_channel_id":"la1.es","category_id":"1","num":379}]
        """.trimIndent()

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals(1, channels.size)
        assertEquals("La 1", channels[0].name)
        assertEquals("http://portal.example:8080/live/usuario/clave/55.m3u8", channels[0].url)
        assertEquals("http://logo/1.png", channels[0].logo)
        assertEquals("Deportes", channels[0].group)
        // El identificador de EPG se mapea a tvgId para que la guía funcione igual.
        assertEquals("la1.es", channels[0].tvgId)
        assertEquals(379, channels[0].number)
    }

    @Test
    fun `un canal sin num queda sin numero`() {
        val streams = """[{"name":"Canal","stream_id":1,"category_id":"1"}]"""

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals(0, channels[0].number)
    }

    @Test
    fun `una categoria desconocida cae en el grupo por defecto`() {
        val streams = """[{"name":"Canal","stream_id":1,"category_id":"999"}]"""

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals("Sin categoría", channels[0].group)
    }

    @Test
    fun `descarta los streams sin nombre o sin identificador`() {
        val streams = """
            [{"name":"","stream_id":1,"category_id":"1"},
             {"name":"Sin id","category_id":"1"},
             {"name":"Bueno","stream_id":3,"category_id":"1"}]
        """.trimIndent()

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals(1, channels.size)
        assertEquals("Bueno", channels[0].name)
    }

    // ------------------------------- Fuente declarada por el portal

    /**
     * Hay portales que solo imitan `player_api.php` y sirven los streams desde
     * otro CDN, no por `/live/usuario/clave/id.m3u8`. La URL que declaran manda
     * sobre la que sabríamos construir; si no, todos sus canales dan 404.
     */
    @Test
    fun `el canal usa la fuente que declara el portal`() {
        val streams = """
            [{"name":"Reforma TV","stream_id":1088,"category_id":"1","direct_source":"",
              "url":"https://cdn.example/ReformaTV/playlist.m3u8"}]
        """.trimIndent()

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals("https://cdn.example/ReformaTV/playlist.m3u8", channels[0].url)
    }

    @Test
    fun `direct_source manda sobre url`() {
        val streams = """
            [{"name":"Canal","stream_id":1,"category_id":"1",
              "direct_source":"http://cdn.example/bueno.m3u8",
              "url":"http://cdn.example/otro.m3u8"}]
        """.trimIndent()

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals("http://cdn.example/bueno.m3u8", channels[0].url)
    }

    /** Un panel Xtream de verdad no declara fuente: se sigue construyendo la ruta. */
    @Test
    fun `sin fuente declarada se construye la ruta estandar`() {
        val streams = """
            [{"name":"Vacía","stream_id":55,"category_id":"1","direct_source":"","url":""},
             {"name":"Nula","stream_id":56,"category_id":"1","direct_source":null,"url":null}]
        """.trimIndent()

        val channels = XtreamParser.parseLiveStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals("http://portal.example:8080/live/usuario/clave/55.m3u8", channels[0].url)
        // Un null del JSON llega como la cadena "null": tampoco es reproducible.
        assertEquals("http://portal.example:8080/live/usuario/clave/56.m3u8", channels[1].url)
    }

    @Test
    fun `la pelicula y el episodio tambien usan la fuente declarada`() {
        val movies = XtreamParser.parseVodStreams(
            XtreamParser.envelope(
                categories,
                """[{"name":"Peli","stream_id":77,"category_id":"2",
                     "direct_source":"http://cdn.example/peli.mkv"}]"""
            ),
            account
        )
        assertEquals("http://cdn.example/peli.mkv", movies[0].url)

        val episodes = XtreamParser.parseEpisodes(
            """{"episodes":{"1":[{"id":"9","episode_num":"1",
                 "direct_source":"http://cdn.example/ep.mkv"}]}}""",
            account
        )
        assertEquals("http://cdn.example/ep.mkv", episodes[0].url)
    }

    // ---------------------------------------------------------- VOD

    @Test
    fun `la pelicula usa su extension de contenedor`() {
        val streams = """
            [{"name":"Película","stream_id":77,"category_id":"2","container_extension":"mkv"}]
        """.trimIndent()

        val movies = XtreamParser.parseVodStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertEquals("http://portal.example:8080/movie/usuario/clave/77.mkv", movies[0].url)
        assertEquals("Cine", movies[0].group)
    }

    @Test
    fun `sin extension se asume mp4`() {
        val streams = """[{"name":"Película","stream_id":77,"category_id":"2"}]"""

        val movies = XtreamParser.parseVodStreams(
            XtreamParser.envelope(categories, streams),
            account
        )

        assertTrue(movies[0].url.endsWith("/77.mp4"))
    }

    // ------------------------------------------------------- Series

    @Test
    fun `convierte el catalogo de series`() {
        val series = """
            [{"series_id":10,"name":"Una serie","cover":"http://cover.jpg","category_id":"2"}]
        """.trimIndent()

        val parsed = XtreamParser.parseSeries(XtreamParser.envelope(categories, series))

        assertEquals(1, parsed.size)
        assertEquals("10", parsed[0].id)
        assertEquals("Una serie", parsed[0].name)
        assertEquals("http://cover.jpg", parsed[0].cover)
        assertEquals("Cine", parsed[0].category)
    }

    @Test
    fun `lee los episodios agrupados por temporada y los ordena`() {
        val info = """
            {"episodes":{
              "2":[{"id":"201","episode_num":"1","title":"Vuelta","season":"2",
                    "container_extension":"mkv"}],
              "1":[{"id":"102","episode_num":"2","title":"Segundo","season":"1",
                    "container_extension":"mp4"},
                   {"id":"101","episode_num":"1","title":"Primero","season":"1",
                    "container_extension":"mp4"}]
            }}
        """.trimIndent()

        val episodes = XtreamParser.parseEpisodes(info, account)

        assertEquals(3, episodes.size)
        assertEquals(listOf("Primero", "Segundo", "Vuelta"), episodes.map { it.title })
        assertEquals(listOf(1, 1, 2), episodes.map { it.season })
        assertEquals(
            "http://portal.example:8080/series/usuario/clave/201.mkv",
            episodes[2].url
        )
    }

    @Test
    fun `acepta los episodios en array plano`() {
        val info = """
            {"episodes":[{"id":"1","episode_num":"1","title":"Único","container_extension":"mp4"}]}
        """.trimIndent()

        val episodes = XtreamParser.parseEpisodes(info, account)

        assertEquals(1, episodes.size)
        assertEquals("Único", episodes[0].title)
    }

    @Test
    fun `un episodio sin titulo recibe uno generico`() {
        val info = """{"episodes":{"1":[{"id":"5","episode_num":"3","season":"1"}]}}"""

        val episodes = XtreamParser.parseEpisodes(info, account)

        assertEquals("Episodio 3", episodes[0].title)
    }
}
