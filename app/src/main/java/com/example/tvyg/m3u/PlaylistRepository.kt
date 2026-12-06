package com.example.tvyg.m3u

import android.content.Context
import com.example.tvyg.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Guarda las listas IPTV del usuario en SharedPreferences y mantiene una caché
 * en disco del contenido descargado de cada lista.
 *
 * Las listas M3U son propias de cada [Section]: las de TV en vivo y las de
 * películas no se mezclan. Las cuentas **Xtream son comunes a todas**, porque un
 * mismo portal sirve TV, películas y series y no tendría sentido pedir usuario y
 * contraseña una vez por sección.
 */
class PlaylistRepository(context: Context, private val section: Section = Section.LIVE) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cacheDir = File(appContext.cacheDir, "playlists").apply { mkdirs() }

    private val keyPlaylists = KEY_PLAYLISTS + section.prefsSuffix
    private val keySelected = KEY_SELECTED + section.prefsSuffix

    init {
        // Antes Xuper no era una fuente elegible: su lista se añadía a la que
        // hubiera. Para que TV en vivo arranque en Xuper una vez, se reapunta la
        // selección guardada. Solo se hace una vez; después manda lo que elija el
        // usuario en «Listas».
        if (section == Section.LIVE && !prefs.getBoolean(KEY_XUPER_DEFAULT_DONE, false)) {
            setSelectedPlaylistId(Playlist.XUPER_LIVE_ID)
            prefs.edit().putBoolean(KEY_XUPER_DEFAULT_DONE, true).apply()
        }
    }

    /**
     * Lista que se carga al abrir la sección si el usuario no ha elegido otra,
     * o null si la sección no trae ninguna de fábrica (Series).
     */
    val defaultPlaylist: Playlist? = if (section.hasDefaultPlaylist) {
        Playlist(
            id = section.defaultId,
            name = appContext.getString(section.defaultNameRes),
            url = section.defaultUrl
        )
    } else {
        null
    }

    /**
     * Fuente de TV en vivo de Xuper. No se guarda como una lista IPTV: existe
     * siempre y va la primera, para que al abrir la sección se cargue sola.
     */
    val xuperPlaylist: Playlist? = if (section == Section.LIVE) {
        Playlist.xuperLive(appContext.getString(R.string.xuper_playlist_name))
    } else {
        null
    }

    /**
     * Fuente adicional de TV en vivo de Xuper Pro. Convive con [xuperPlaylist]
     * y tampoco se guarda como lista IPTV.
     */
    val xuperProPlaylist: Playlist? = if (section == Section.LIVE) {
        Playlist.xuperProLive(appContext.getString(R.string.xuper_pro_playlist_name))
    } else {
        null
    }

    fun isDefault(playlist: Playlist): Boolean = playlist.id == section.defaultId

    /** Las M3U de esta sección más todas las cuentas Xtream. */
    fun getPlaylists(): List<Playlist> = readPlaylists(keyPlaylists) + readPlaylists(KEY_XTREAM)

    /**
     * Lo que ofrece el selector de listas: Xuper (solo TV), la lista de fábrica
     * y las guardadas por el usuario, en ese orden y sin identificadores repetidos.
     */
    fun availablePlaylists(): List<Playlist> =
        mergePlaylistSources(xuperPlaylist, defaultPlaylist, getPlaylists(), xuperProPlaylist)

    /** Añade una lista nueva (o actualiza la existente con la misma URL) y la devuelve. */
    fun addPlaylist(playlist: Playlist): Playlist {
        val key = storageKey(playlist.type)
        val playlists = readPlaylists(key).toMutableList()

        val existingIndex = playlists.indexOfFirst {
            it.url.equals(playlist.url, ignoreCase = true) &&
                    it.username.equals(playlist.username, ignoreCase = true)
        }
        val saved = if (existingIndex >= 0) {
            playlist.copy(id = playlists[existingIndex].id)
                .also { playlists[existingIndex] = it }
        } else {
            playlist.also { playlists.add(it) }
        }

        save(key, playlists)
        return saved
    }

    /** Crea una lista M3U por URL o desde un fichero del dispositivo. */
    fun newM3uPlaylist(name: String, url: String) =
        Playlist(id = UUID.randomUUID().toString(), name = name, url = url)

    fun newXtreamPlaylist(name: String, host: String, username: String, password: String) =
        Playlist(
            id = UUID.randomUUID().toString(),
            name = name,
            url = host,
            type = PlaylistType.XTREAM,
            username = username,
            password = password
        )

    fun removePlaylist(playlist: Playlist) {
        val key = storageKey(playlist.type)
        save(key, readPlaylists(key).filterNot { it.id == playlist.id })

        // Una cuenta Xtream deja caché en las tres secciones.
        Section.entries.forEach { clearCache(playlist, it) }

        if (getSelectedPlaylistId() == playlist.id) {
            prefs.edit().remove(keySelected).apply()
        }
    }

    fun getSelectedPlaylistId(): String? = prefs.getString(keySelected, null)

    /**
     * Lista activa de la sección: la elegida por el usuario o la primera de
     * [availablePlaylists] (Xuper en TV en vivo). Null solo si no hay ninguna.
     */
    fun selectedPlaylist(): Playlist? {
        val playlists = availablePlaylists()
        val selectedId = getSelectedPlaylistId()

        if (selectedId != null) {
            playlists.firstOrNull { it.id == selectedId }?.let { return it }
        }
        return playlists.firstOrNull()
    }

    fun setSelectedPlaylistId(id: String?) {
        prefs.edit().apply {
            if (id == null) remove(keySelected) else putString(keySelected, id)
        }.apply()
    }

    // ---------------------------------------------------------------- Caché

    /**
     * Contenido cacheado, o null si no existe o si ya ha caducado. El TTL es lo
     * que hace que las listas se refresquen solas al entrar en la sección, sin
     * que el usuario tenga que pedirlo desde el menú.
     */
    fun readCache(playlist: Playlist): String? {
        val file = cacheFile(playlist, section)
        if (!file.exists() || file.length() == 0L) return null
        if (System.currentTimeMillis() - file.lastModified() > CACHE_TTL_MS) return null

        return try {
            file.readText()
        } catch (e: Exception) {
            null
        }
    }

    fun writeCache(playlist: Playlist, content: String) {
        try {
            cacheFile(playlist, section).writeText(content)
        } catch (e: Exception) {
            // Si no se puede cachear, simplemente se volverá a descargar la próxima vez
        }
    }

    fun clearCache(playlist: Playlist, forSection: Section = section) {
        try {
            cacheFile(playlist, forSection).delete()
        } catch (e: Exception) {
            // Ignorado
        }
    }

    /** La sección va en el nombre: una cuenta Xtream cachea tres contenidos distintos. */
    private fun cacheFile(playlist: Playlist, forSection: Section) =
        File(cacheDir, "${playlist.id}_${forSection.key}.m3u")

    // ------------------------------------------------------ Persistencia

    private fun storageKey(type: PlaylistType) =
        if (type == PlaylistType.XTREAM) KEY_XTREAM else keyPlaylists

    private fun readPlaylists(key: String): List<Playlist> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                val url = item.optString("url")
                if (id.isEmpty() || url.isEmpty()) return@mapNotNull null

                Playlist(
                    id = id,
                    name = item.optString("name").ifEmpty { url },
                    url = url,
                    type = PlaylistType.fromKey(item.optString("type")),
                    username = item.optString("username"),
                    password = item.optString("password")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(key: String, playlists: List<Playlist>) {
        val array = JSONArray()
        playlists.forEach { playlist ->
            array.put(
                JSONObject().apply {
                    put("id", playlist.id)
                    put("name", playlist.name)
                    put("url", playlist.url)
                    put("type", playlist.type.name)
                    put("username", playlist.username)
                    put("password", playlist.password)
                }
            )
        }
        prefs.edit().putString(key, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "IptvPlaylists"
        private const val KEY_PLAYLISTS = "playlists"
        private const val KEY_SELECTED = "selected_playlist"
        private const val KEY_XUPER_DEFAULT_DONE = "xuper_live_default_v1"

        /** Común a todas las secciones: una cuenta Xtream las sirve todas. */
        private const val KEY_XTREAM = "playlists_xtream_accounts"

        /** Pasado este tiempo la lista se vuelve a descargar sola. */
        private val CACHE_TTL_MS = TimeUnit.HOURS.toMillis(12)
    }
}
