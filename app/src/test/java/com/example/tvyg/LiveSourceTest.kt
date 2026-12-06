package com.example.tvyg

import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Playlist
import com.example.tvyg.m3u.PlaylistType
import com.example.tvyg.m3u.categoryNamesByPopularity
import com.example.tvyg.m3u.mergePlaylistSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regresión de las fuentes de TV en vivo y de las categorías de Xuper. */
class LiveSourceTest {

    @Test
    fun `xuper es una fuente virtual estable y va antes que la lista de fabrica`() {
        val xuper = Playlist.xuperLive("Xuper")
        val xuperPro = Playlist.xuperProLive("Xuper Pro")
        val default = Playlist(id = "default-spa", name = "Predeterminada", url = "https://lista")
        val saved = Playlist(id = "guardada", name = "Guardada", url = "https://otra")
        val sources = mergePlaylistSources(xuper, default, listOf(saved, default), xuperPro)

        assertTrue(xuper.isXuper)
        assertFalse(xuper.isXtream)
        assertFalse(xuper.isLocalFile)
        assertTrue(xuperPro.isXuperPro)
        assertTrue(xuperPro.isXuperFamily)
        assertNotEquals(default.id, xuper.id)
        assertNotEquals(xuper.id, xuperPro.id)
        assertEquals(Playlist.XUPER_LIVE_ID, xuper.id)
        assertEquals(Playlist.XUPER_PRO_LIVE_ID, xuperPro.id)
        assertEquals(listOf(xuper, xuperPro, default, saved), sources)
    }

    @Test
    fun `el tipo de xuper se conserva al releerlo de preferencias`() {
        assertEquals(PlaylistType.XUPER, PlaylistType.fromKey("XUPER"))
        assertEquals(PlaylistType.XUPER_PRO, PlaylistType.fromKey("XUPER_PRO"))
        assertEquals(PlaylistType.XTREAM, PlaylistType.fromKey("XTREAM"))
        assertEquals(PlaylistType.M3U, PlaylistType.fromKey("desconocido"))
    }

    @Test
    fun `las categorias salen de todas las pertenencias sin duplicar el canal`() {
        val channels = listOf(
            M3uChannel(
                name = "Uno",
                url = "uno",
                group = "Deportes",
                groups = listOf("Deportes", "México", "Más popular")
            ),
            M3uChannel(
                name = "Dos",
                url = "dos",
                group = "México",
                groups = listOf("México")
            ),
            M3uChannel(name = "Sin categoría", url = "tres")
        )

        assertEquals(
            listOf("México", "Deportes", "Más popular"),
            categoryNamesByPopularity(channels)
        )
        assertEquals(2, channels.count { it.belongsTo("México") })
        assertTrue(channels[0].belongsTo("Deportes"))
        assertFalse(channels[2].belongsTo("Deportes"))
        assertEquals(
            listOf("Deportes", "México"),
            channels[0].copy(group = "Deportes", groups = listOf("Deportes", "México")).allGroups
        )
    }
}
