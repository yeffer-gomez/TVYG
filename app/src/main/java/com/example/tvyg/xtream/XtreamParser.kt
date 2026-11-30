package com.example.tvyg.xtream

import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Playlist
import org.json.JSONArray
import org.json.JSONObject

/**
 * Convierte las respuestas JSON del panel Xtream en los mismos modelos que
 * produce el parser de M3U, para que la interfaz no tenga que distinguir de
 * dónde vienen los canales.
 *
 * Aquí no hay nada de red: así se puede cubrir con tests.
 *
 * Un catálogo necesita dos peticiones (categorías y contenidos), así que se
 * guardan juntas en un "sobre" ([envelope]) y es eso lo que se cachea en disco.
 */
object XtreamParser {

    /** Empaqueta las dos respuestas del catálogo en un único texto cacheable. */
    fun envelope(categoriesJson: String, itemsJson: String): String =
        JSONObject()
            .put(FIELD_CATEGORIES, categoriesJson)
            .put(FIELD_ITEMS, itemsJson)
            .toString()

    /** `[{category_id, category_name}]` → mapa id → nombre. */
    fun parseCategories(json: String): Map<String, String> {
        val array = toArray(json) ?: return emptyMap()

        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("category_id")
            val name = item.optString("category_name")
            if (id.isEmpty() || name.isEmpty()) null else id to name
        }.toMap()
    }

    fun parseLiveStreams(envelope: String, playlist: Playlist): List<M3uChannel> =
        parseStreams(envelope) { item, categories ->
            val streamId = item.optString("stream_id")
            if (streamId.isEmpty()) return@parseStreams null

            M3uChannel(
                name = item.optString("name"),
                url = optUrl(item) ?: XtreamApi.liveStreamUrl(playlist, streamId),
                logo = item.optString("stream_icon"),
                group = categories[item.optString("category_id")] ?: DEFAULT_GROUP,
                // El identificador de EPG es el mismo concepto que tvg-id en M3U,
                // así que la guía ya implementada funciona sin cambios.
                tvgId = item.optString("epg_channel_id"),
                // El panel numera los canales igual que `tvg-chno` en una lista M3U.
                number = item.optInt("num", 0).coerceAtLeast(0)
            )
        }

    fun parseVodStreams(envelope: String, playlist: Playlist): List<M3uChannel> =
        parseStreams(envelope) { item, categories ->
            val streamId = item.optString("stream_id")
            if (streamId.isEmpty()) return@parseStreams null

            M3uChannel(
                name = item.optString("name"),
                url = optUrl(item)
                    ?: XtreamApi.movieUrl(playlist, streamId, item.optString("container_extension")),
                logo = item.optString("stream_icon"),
                group = categories[item.optString("category_id")] ?: DEFAULT_GROUP
            )
        }

    fun parseSeries(envelope: String): List<XtreamSeries> {
        val sobre = toObject(envelope) ?: return emptyList()
        val categories = parseCategories(sobre.optString(FIELD_CATEGORIES))
        val array = toArray(sobre.optString(FIELD_ITEMS)) ?: return emptyList()

        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("series_id")
            val name = item.optString("name")
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null

            XtreamSeries(
                id = id,
                name = name,
                cover = item.optString("cover"),
                category = categories[item.optString("category_id")] ?: DEFAULT_GROUP
            )
        }
    }

    /**
     * `get_series_info` devuelve los episodios agrupados por temporada en un
     * objeto cuyas claves son los números de temporada. Algunos paneles usan un
     * array plano, así que se aceptan las dos formas.
     */
    fun parseEpisodes(json: String, playlist: Playlist): List<XtreamEpisode> {
        val root = toObject(json) ?: return emptyList()
        val episodes = mutableListOf<XtreamEpisode>()

        when (val seasons = root.opt("episodes")) {
            is JSONObject -> seasons.keys().forEach { season ->
                val array = seasons.optJSONArray(season) ?: return@forEach
                episodes += readEpisodes(array, season.toIntOrNull() ?: 0, playlist)
            }

            is JSONArray -> episodes += readEpisodes(seasons, 0, playlist)
        }

        return episodes.sortedWith(compareBy({ it.season }, { it.number }))
    }

    private fun readEpisodes(
        array: JSONArray,
        fallbackSeason: Int,
        playlist: Playlist
    ): List<XtreamEpisode> = (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id")
        if (id.isEmpty()) return@mapNotNull null

        val number = item.optString("episode_num").toIntOrNull() ?: 0
        XtreamEpisode(
            id = id,
            title = item.optString("title").ifEmpty { "Episodio $number" },
            season = item.optString("season").toIntOrNull() ?: fallbackSeason,
            number = number,
            url = optUrl(item)
                ?: XtreamApi.episodeUrl(playlist, id, item.optString("container_extension"))
        )
    }

    /**
     * La fuente que declara el propio panel, si la trae.
     *
     * No todos los portales sirven los streams por las rutas fijas de Xtream:
     * muchos apuntan a otro CDN y lo indican aquí, así que esta URL manda sobre
     * la que sabríamos construir. `direct_source` es el campo canónico y `url`
     * el que usan las APIs que solo imitan el panel.
     *
     * Un `null` del JSON llega hasta aquí como la cadena "null", que no es una
     * URL reproducible; cuenta como vacío.
     */
    private fun optUrl(item: JSONObject): String? =
        sequenceOf("direct_source", "url")
            .map { item.optString(it).trim() }
            .firstOrNull { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    private inline fun parseStreams(
        envelope: String,
        toChannel: (JSONObject, Map<String, String>) -> M3uChannel?
    ): List<M3uChannel> {
        val sobre = toObject(envelope) ?: return emptyList()
        val categories = parseCategories(sobre.optString(FIELD_CATEGORIES))
        val array = toArray(sobre.optString(FIELD_ITEMS)) ?: return emptyList()

        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            toChannel(item, categories)?.takeIf { it.name.isNotEmpty() }
        }
    }

    /** Un portal con la cuenta caducada responde un objeto de error, no un array. */
    private fun toArray(json: String): JSONArray? =
        runCatching { JSONArray(json) }.getOrNull()

    private fun toObject(json: String): JSONObject? =
        runCatching { JSONObject(json) }.getOrNull()

    private const val FIELD_CATEGORIES = "categories"
    private const val FIELD_ITEMS = "items"
    private const val DEFAULT_GROUP = "Sin categoría"
}
