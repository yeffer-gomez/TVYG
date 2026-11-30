package com.example.tvyg.m3u

/** De dónde salen los canales de una lista. */
enum class PlaylistType {
    /** Un fichero M3U, por URL http(s) o elegido del almacenamiento (content://). */
    M3U,

    /** Un portal Xtream Codes, que sirve TV, películas y series con una sola cuenta. */
    XTREAM,

    /**
     * La lista interna de TV en vivo de XuperPlugin. No es una lista IPTV del
     * usuario ni se guarda en disco: se ofrece siempre como fuente inicial.
     */
    XUPER;

    companion object {
        fun fromKey(key: String?): PlaylistType =
            entries.firstOrNull { it.name == key } ?: M3U
    }
}

/**
 * Una lista IPTV guardada por el usuario.
 * [id] es un identificador estable usado también como nombre del archivo de caché.
 */
data class Playlist(
    val id: String,
    val name: String,
    /** M3U: URL o URI del fichero. Xtream: URL base del portal. */
    val url: String,
    val type: PlaylistType = PlaylistType.M3U,
    val username: String = "",
    val password: String = ""
) {
    val isXtream: Boolean get() = type == PlaylistType.XTREAM

    /** Fuente de TV en vivo servida por XuperPlugin, no una lista guardada. */
    val isXuper: Boolean get() = type == PlaylistType.XUPER

    /** true si el fichero viene del almacenamiento del dispositivo, no de la red. */
    val isLocalFile: Boolean get() = url.startsWith("content://")

    override fun toString(): String = name

    companion object {
        /** Identificador estable de la fuente Xuper; no colisiona con ninguna lista guardada. */
        const val XUPER_LIVE_ID = "xuper-live"

        fun xuperLive(name: String) = Playlist(
            id = XUPER_LIVE_ID,
            name = name,
            url = "",
            type = PlaylistType.XUPER
        )
    }
}

/**
 * Orden del selector: Xuper (si la sección lo ofrece), lista de fábrica y
 * listas guardadas, sin repetir identificadores. Es una función pura para poder
 * comprobar que Xuper va siempre primero en TV sin levantar Android.
 */
fun mergePlaylistSources(
    xuper: Playlist?,
    default: Playlist?,
    saved: List<Playlist>
): List<Playlist> = (listOfNotNull(xuper, default) + saved).distinctBy { it.id }
