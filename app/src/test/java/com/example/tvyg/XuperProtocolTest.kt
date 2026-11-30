package com.example.tvyg

import com.example.tvyg.xuper.XuperLiveSigner
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuper.XuperRef
import com.example.tvyg.xuper.XuperSearchItem
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regresión del protocolo Xuper sin red: formato del cuerpo, refs y selección. */
class XuperProtocolTest {

    @Test
    fun `cuerpo cifrado hace ida y vuelta`() {
        val body = JsonObject().apply {
            addProperty("portalCode", "masnew")
            addProperty("value", "Sola")
        }
        val wire = XuperProtocol.encryptBody(body)
        assertEquals(body.toString(), XuperProtocol.decryptBlob(wire))
    }

    @Test
    fun `referencias se envuelven para el store y se cambia el capitulo`() {
        val ref = XuperProtocol.encodeRef("ABC123", "teleplay", 0)
        assertEquals("magis1:teleplay:0:ABC123", ref)
        assertEquals(XuperRef("ABC123", "teleplay", 0), XuperProtocol.decodeRef(ref))
        assertEquals("magis1:teleplay:4:ABC123", XuperProtocol.withEpisode(ref, 4))
        assertNull(XuperProtocol.unwrap("https://cdn.host/vod/x.mp4"))
        assertEquals(ref, XuperProtocol.unwrap(XuperProtocol.wrap(ref)))
    }

    @Test
    fun `solo se acepta una coincidencia clara de titulo`() {
        val item = XuperSearchItem(
            id = "ABC",
            title = "Sola",
            kind = "movie",
            year = "2023",
            ref = XuperProtocol.encodeRef("ABC")
        )
        val good = XuperProtocol.matchScore(item, "Sola", "", 2023, false)
        assertTrue(good >= XuperProtocol.MIN_MATCH_SCORE)
        assertFalse(XuperProtocol.matchScore(item, "Sola en el Búnker", "", 2023, false) >= XuperProtocol.MIN_MATCH_SCORE)
        assertFalse(XuperProtocol.matchScore(item, "Otra película", "", 0, true) >= XuperProtocol.MIN_MATCH_SCORE)
    }

    @Test
    fun `el sufijo de temporada no rompe el matching de series`() {
        val item = XuperSearchItem(
            id = "T1",
            title = "Breaking Bad T1",
            kind = "series",
            year = "2008",
            ref = XuperProtocol.encodeRef("T1", "teleplay")
        )
        assertEquals("breaking bad", XuperProtocol.comparableTitle(item.title))
        val score = XuperProtocol.matchScore(item, "Breaking Bad", "", 2008, true)
        assertTrue(score >= XuperProtocol.MIN_MATCH_SCORE)
    }

    @Test
    fun `el numero de temporada se lee del titulo de xuper`() {
        assertEquals(5, XuperProtocol.seasonNumber("Breaking Bad T5"))
        assertEquals(2, XuperProtocol.seasonNumber("Breaking Bad temporada 2"))
        assertNull(XuperProtocol.seasonNumber("Breaking Bad"))
    }

    @Test
    fun `se conservan todas las temporadas aunque solo una coincida con el ano`() {
        val seasons = listOf(
            "Breaking Bad T1" to "2008", "Breaking Bad T2" to "2009",
            "Breaking Bad T3" to "2010", "Breaking Bad T4" to "2009",
            "Breaking Bad T5" to "2012"
        ).mapIndexed { index, (title, year) ->
            XuperSearchItem(
                id = "S$index", title = title, kind = "series", year = year,
                ref = XuperProtocol.encodeRef("S$index", "teleplay")
            ) to if (index == 0) 7 else 5
        }
        val chosen = XuperProtocol.chooseSeriesSeasons(seasons)
        assertEquals(listOf(1, 2, 3, 4, 5), chosen.map { XuperProtocol.seasonNumber(it.first.title) })
    }

    @Test
    fun `un capitulo ambiguo no se reproduce`() {
        val rows = JsonParser().parse("""[
            {"episodeNumber":3,"programContentId":"A","totalMovieList":[]},
            {"episodeNumber":3,"programContentId":"B","totalMovieList":[]}
        ]""".trimIndent()).asJsonArray.map { it.asJsonObject }
        val ambiguous = com.example.tvyg.xuper.XuperChapter(3, "", "03")
        assertNull(XuperProtocol.selectPlaybackEpisode(rows, ambiguous))
    }

    @Test
    fun `un capitulo unico se acepta aunque el portal diga episodio 1`() {
        val rows = JsonParser().parse("""[
            {"episodeNumber":1,"programContentId":"CAP7","totalMovieList":[]}
        ]""".trimIndent()).asJsonArray.map { it.asJsonObject }
        val chapter = com.example.tvyg.xuper.XuperChapter(7, "CAP7", "07")
        val selected = XuperProtocol.selectPlaybackEpisode(rows, chapter)
        assertNotNull(selected)
        assertEquals("CAP7", selected!!["programContentId"].asString)
    }

    @Test
    fun `selecciona el CDN vod libre con token cfl`() {
        val slb = JsonParser().parse("""
            {"cdn_list":[
              {"tag":"live","main_addr":"live.host","url_list":[]},
              {"tag":"vod","main_addr":"cdn.host","spared_addr":"backup.host",
               "url_list":[{"tag":"free","url":"client_ip=1&expired=9999999999&sign_type=cfl"}]}
            ]}
        """.trimIndent()).asJsonObject
        val cdn = XuperProtocol.selectCdn(slb)
        assertNotNull(cdn)
        assertEquals("https://cdn.host", cdn!!.base)
        assertEquals("client_ip=1&expired=9999999999&sign_type=cfl", cdn.auth)
        assertEquals(86400, XuperProtocol.expiresInSeconds(cdn.auth))
    }

    @Test
    fun `el token cfl tambien se detecta detras de interrogacion`() {
        val slb = JsonParser().parse("""
            {"cdn_list":[{"tag":"vod","main_addr":"cdn.host",
             "url_list":[{"tag":"free","url":"https://cdn.host/auth?client_ip=1&sign_type=cfl"}]}]}
        """.trimIndent()).asJsonObject
        assertNotNull(XuperProtocol.selectCdn(slb))
    }

    @Test
    fun `las urls de directo conservan un codigo estable`() {
        val code = "cyx_5D7BA85AE3F8A2A0921E_720p"
        assertEquals("xuperlive:$code", XuperProtocol.wrapLive(code))
        assertEquals(code, XuperProtocol.liveCode(XuperProtocol.wrapLive(code)))
        assertNull(XuperProtocol.liveCode("https://cdn/live/$code.m3u8"))
        assertNull(XuperProtocol.liveCode("xuperlive:"))
    }

    @Test
    fun `la senal de directo elige playCode y licencia`() {
        val play = JsonParser().parse("""
            {"liveAddressList":[
              {"playCode":"","license":""},
              {"playCode":"CH_720p","license":"app_id=x&token=ABC","tag":"free"}
            ]}
        """.trimIndent()).asJsonObject
        val signal = XuperProtocol.selectLiveSignal(play)
        assertNotNull(signal)
        assertEquals("CH_720p", signal!!.playCode)
        assertEquals("app_id=x&token=ABC", signal.license)
    }

    @Test
    fun `el cdn de directo se elige por sign_type cfl y raiz del servidor`() {
        val slb = JsonParser().parse("""
            {"invalidTime":"14400","cdn_list":[
              {"tag":"live","main_addr":"otro.host","url_list":[
                {"url":"token=AAA&sign_type=cs"}]},
              {"tag":"live","main_addr":"http://niguof.ejemplo.com/v3/youshi/","url_list":[
                {"url":"token=FE8953E59424792FA388EB8D901D2221&sign_type=cfl&tag=free"}]}
            ]}
        """.trimIndent()).asJsonObject
        val cdn = XuperProtocol.selectLiveCdn(slb)
        assertNotNull(cdn)
        assertEquals("niguof.ejemplo.com", cdn!!.host)
        assertEquals("FE8953E59424792FA388EB8D901D2221", XuperProtocol.liveToken(cdn.auth))
        assertEquals(14400, XuperProtocol.liveExpiresInSeconds(slb))
    }

    @Test
    fun `la peticion slb de directo lleva el codigo del canal`() {
        val bean = XuperProtocol.liveSlbBean("CANAL_1")
        assertEquals("CANAL_1", bean.getAsJsonArray("liveCodeList")[0].asString)
        assertFalse(bean.has("contentId"))
    }

    @Test
    fun `la firma de directo coincide con la del plugin`() {
        // Vector calculado con el propio sign_o3 del plugin para no depender de red.
        assertEquals(
            "dcd2c4eaa9c8816db8ebdf3aa6939f3e",
            XuperLiveSigner.sign("28AE06149B7885B2B033BC2C7B8D962F", 1700000000000L)
        )
    }

    @Test
    fun `h264 mp4 gana sobre h265 ts`() {
        val episode = JsonParser().parse("""
            {"totalMovieList":[{"movieList":[
              {"contentId":"viejo","videoFormat":"ts","encodeFormat":"h265","licenseList":[{"license":"L1"}]},
              {"contentId":"mejor","videoFormat":"mp4","encodeFormat":"h264","licenseList":[{"license":"L2"}]}
            ]}]}
        """.trimIndent()).asJsonObject
        val ranked = XuperProtocol.rankedMedia(episode)
        assertEquals("mejor", ranked.first()["contentId"].asString)
        assertEquals("L2", XuperProtocol.licenseOf(ranked.first()))
    }
}
