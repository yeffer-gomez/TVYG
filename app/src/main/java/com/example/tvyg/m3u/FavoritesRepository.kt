package com.example.tvyg.m3u

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Favoritos marcados con la estrella, guardados por sección (los canales de TV
 * y las películas no comparten lista).
 *
 * Se identifican por su URL: es lo único estable entre recargas de una lista M3U,
 * donde el orden y los nombres pueden cambiar. Junto a la URL se guardan también
 * los datos de pantalla del canal (nombre, portada, grupo) la última vez que se
 * marcó, para poder pintar la tarjeta en el chip de Favoritos aunque el título
 * ya no esté en la lista TMDB cargada.
 *
 * Se obtiene con [get]: hay una sola instancia por sección para toda la app. Con
 * una instancia por pantalla, el conjunto cacheado en memoria de la rejilla se
 * quedaba desactualizado al marcar un favorito desde el reproductor.
 */
class FavoritesRepository private constructor(context: Context, section: Section) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val key = "favorites_${section.key}"
    private val detailsKey = "favorites_details_${section.key}"

    /**
     * Conjunto inmutable que se reemplaza entero al marcar o desmarcar. Así
     * [isFavorite] se puede llamar desde el hilo de filtrado sin bloqueos ni
     * riesgo de modificación concurrente.
     */
    @Volatile
    private var urls: Set<String> =
        // La copia es obligatoria: el Set que devuelve getStringSet no debe mutarse.
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    /** Detalles del favorito (la versión guardada al marcarlo), reciente primero. */
    @Volatile
    private var details: List<M3uChannel> = readDetails()

    fun isFavorite(channel: M3uChannel): Boolean = urls.contains(channel.url)

    /** @return true si queda marcado como favorito. */
    @Synchronized
    fun toggle(channel: M3uChannel): Boolean {
        val current = urls
        val nowFavorite = !current.contains(channel.url)
        urls = if (nowFavorite) current + channel.url else current - channel.url
        prefs.edit().putStringSet(key, HashSet(urls)).apply()

        details = if (nowFavorite) {
            listOf(channel) + details.filterNot { it.url == channel.url }
        } else {
            details.filterNot { it.url == channel.url }
        }
        prefs.edit().putString(detailsKey, JSONArray(details.map { it.toJson() }).toString()).apply()
        return nowFavorite
    }

    /**
     * Los canales marcados, de más reciente a más antiguo. Los favoritos viejos
     * (guardados solo como URL) salen sin datos: la pantalla los completa contra
     * su lista cargada o los omite si no puede pintarlos.
     */
    fun channels(): List<M3uChannel> {
        val seen = HashSet<String>()
        val result = ArrayList<M3uChannel>()
        details.forEach { if (seen.add(it.url)) result.add(it) }
        urls.forEach { if (seen.add(it)) result.add(M3uChannel(name = "", url = it)) }
        return result
    }

    fun isEmpty(): Boolean = urls.isEmpty()

    private fun readDetails(): List<M3uChannel> {
        val raw = prefs.getString(detailsKey, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                (array.opt(index) as? JSONObject)?.toChannel()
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
        private const val PREFS_NAME = "IptvFavorites"

        private val instances = mutableMapOf<Section, FavoritesRepository>()

        @Synchronized
        fun get(context: Context, section: Section): FavoritesRepository =
            instances.getOrPut(section) { FavoritesRepository(context, section) }
    }
}