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
    XUPER,

    /**
     * Fuente adicional de TV en vivo portada de `xuper-pro-main`. Convive con
     * [XUPER] como otra entrada seleccionable y tampoco se guarda en disco.
     */
    XUPER_PRO;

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

    /** Fuente de TV en vivo de Xuper Pro, adicional a [isXuper]. */
    val isXuperPro: Boolean get() = type == PlaylistType.XUPER_PRO

    /** Cualquiera de las dos fuentes virtuales de Xuper. */
    val isXuperFamily: Boolean get() = isXuper || isXuperPro

    /** true si el fichero viene del almacenamiento del dispositivo, no de la red. */
    val isLocalFile: Boolean get() = url.startsWith("content://")

    override fun toString(): String = name

    companion object {
        /** Identificador estable de la fuente Xuper; no colisiona con ninguna lista guardada. */
        const val XUPER_LIVE_ID = "xuper-live"

        /** Identificador estable de la fuente Xuper Pro; convive con la de Xuper. */
        const val XUPER_PRO_LIVE_ID = "xuper-pro-live"

        fun xuperLive(name: String) = Playlist(
            id = XUPER_LIVE_ID,
            name = name,
            url = "",
            type = PlaylistType.XUPER
        )

        fun xuperProLive(name: String) = Playlist(
            id = XUPER_PRO_LIVE_ID,
            name = name,
            url = "",
            type = PlaylistType.XUPER_PRO
        )
    }
}

/**
 * Orden del selector: Xuper y Xuper Pro (si la sección los ofrece), lista de
 * fábrica y listas guardadas, sin repetir identificadores. Es una función pura
 * para poder comprobar el orden sin levantar Android.
 */
fun mergePlaylistSources(
    xuper: Playlist?,
    default: Playlist?,
    saved: List<Playlist>,
    xuperPro: Playlist? = null
): List<Playlist> = (listOfNotNull(xuper, xuperPro, default) + saved).distinctBy { it.id }
