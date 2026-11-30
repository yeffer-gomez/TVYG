package com.example.tvyg

import android.content.Context
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import org.json.JSONArray
import org.json.JSONObject

/**
 * Últimos canales vistos de una sección, del más reciente al más antiguo.
 *
 * Cada entrada guarda el canal completo (URL + nombre + portada + grupo): las
 * listas de películas/series vienen de TMDB y son efímeras, así que un título
 * buscado y reproducido (p. ej. Futurama) debe poder seguir viéndose en el chip
 * de Recientes aunque ya no esté en la lista cargada.
 *
 * [filter] conserva el comportamiento de resolución contra una lista (TV en
 * vivo); [channels] devuelve los canales guardados para pintarlos directamente.
 *
 * Instancia única por sección, igual que [com.example.tvyg.m3u.FavoritesRepository].
 */
class RecentsRepository private constructor(context: Context, section: Section) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val key = "recents_${section.key}"

    /** Inmutable y @Volatile para poder leerlo desde el hilo de filtrado. */
    @Volatile
    private var entries: List<M3uChannel> = read()

    /** Los canales de [channels] que se han visto, en orden de reciente a antiguo. */
    fun filter(channels: List<M3uChannel>): List<M3uChannel> {
        val recent = entries
        if (recent.isEmpty()) return emptyList()

        val byUrl = channels.associateBy { it.url }
        return recent.mapNotNull { byUrl[it.url] }
    }

    /** Los canales vistos con sus datos guardados, de reciente a antiguo. */
    fun channels(): List<M3uChannel> = entries

    fun isEmpty(): Boolean = entries.isEmpty()

    /** Lo pone el primero; si ya estaba, sube en lugar de duplicarse. */
    @Synchronized
    fun record(channel: M3uChannel) {
        if (channel.url.isBlank()) return

        entries = (listOf(channel) + entries.filterNot { it.url == channel.url }).take(MAX_ENTRIES)
        prefs.edit().putString(key, JSONArray(entries.map { it.toJson() }).toString()).apply()
    }

    private fun read(): List<M3uChannel> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                when (val element = array.opt(index)) {
                    // Formato antiguo: cada entrada era solo una URL.
                    is String -> M3uChannel(name = "", url = element).takeIf { it.url.isNotBlank() }
                    is JSONObject -> element.toChannel()
                    else -> null
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun M3uChannel.toJson(): JSONObject = JSONObject().apply {
        put("url", url)
        put("name", name)
        put("logo", logo)
        put("group", group)
    }

    private fun JSONObject.toChannel(): M3uChannel? = M3uChannel(
        name = optString("name"),
        url = optString("url"),
        logo = optString("logo"),
        group = optString("group")
    ).takeIf { it.url.isNotBlank() }

    companion object {
        private const val PREFS_NAME = "IptvRecents"
        private const val MAX_ENTRIES = 50

        private val instances = mutableMapOf<Section, RecentsRepository>()

        @Synchronized
        fun get(context: Context, section: Section): RecentsRepository =
            instances.getOrPut(section) { RecentsRepository(context, section) }
    }
}