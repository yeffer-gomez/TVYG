package com.example.tvyg.extract

import java.util.Locale

/**
 * Tipo de contenido de una URL de reproducción.
 *
 * Es el resultado de mirar la URL y decidir si es un stream directo que el
 * reproductor puede abrir tal cual, o una página de alojamiento (embed) que hay
 * que resolver antes, o uno de los proveedores que exigen cabeceras concretas.
 *
 * @see StreamClassifier
 */
enum class StreamType {
    /** Stream HLS directo (`.m3u8` o variante de query). */
    HLS,

    /** Vídeo MP4 directo. */
    MP4,

    /** Proveedor que exige cabeceras (Origin/Referer/User-Agent) o extracción. */
    CUSTOM,

    /** Página de alojamiento que hay que abrir/revisar antes de llegar al stream. */
    EMBED
}

/**
 * Clasifica una URL de vídeo en [StreamType].
 *
 * Puerta de entrada del motor de extracción: decide si la URL es reproducible
 * directamente o hay que pasarla por el extractor.
 */
object StreamClassifier {

    private val KNOWN_EMBED_MARKERS = listOf(
        "streamwish", "vidhide", "vidhidepro", "filemoon", "filelions",
        "voe", "dood", "doodstream", "luluvdo", "rocketcine", "cuevana3",
        "tomatomatela", "mystream", "anime", "fembed", "mixdrop", "m3u8embed",
        "h5_player", "h5_player.html", "api.cilo.lat", "streamsito"
    )

    private val NON_STREAM_EXTENSIONS = listOf(
        ".html", ".htm", ".php", ".asp", ".aspx", ".jsp", ".js", ".css",
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".svg", ".json",
        ".xml", ".txt", ".vtt", ".srt", ".xmltv", ".webm", ".ogg", ".oga",
        ".wav", ".flac", ".aac", ".mp3", ".ogg", ".swf"
    )

    /**
     * Detecta si [url] es un stream HLS. Equivalente a `e32.hh()` de la app de
     * referencia: mira la extensión y, a falta de esta, los indicios en la query
     * (`.m3u8`, `format=m3u8`, etc.) o en la ruta (`/hls/`, `master`, …).
     */
    fun isHls(url: String?): Boolean {
        if (url.isNullOrBlank()) return false

        val lower = url.trim().lowercase(Locale.ROOT)
        // Se descarta el fragmento (#...) tal cual hace la referencia.
        val noFragment = if ('#' in lower) lower.substring(0, lower.indexOf('#')) else lower

        val queryIndex = noFragment.indexOf('?')
        val path = if (queryIndex >= 0) noFragment.substring(0, queryIndex) else noFragment
        val query = if (queryIndex >= 0) noFragment.substring(queryIndex + 1) else ""

        if (path.endsWith(".m3u8")) return true

        for (ext in NON_STREAM_EXTENSIONS) {
            if (path.endsWith(ext)) return false
        }

        if (query.contains(".m3u8") ||
            query.contains("format=m3u8") ||
            query.contains("type=m3u8") ||
            query.contains("ext=m3u8") ||
            query.contains("mime=application/x-mpegurl") ||
            query.contains("mime=application/vnd.apple.mpegurl") ||
            query.contains("response-content-type=application/vnd.apple.mpegurl") ||
            query.contains("response-content-type=application/x-mpegurl")
        ) {
            return true
        }

        return path.contains("m3u8") && (
            path.contains("/hls/") || path.contains("/hls2/") || path.contains("hls2") ||
                path.contains("master") || path.contains("playlist") ||
                path.contains("chunklist") || path.contains("index") || path.contains("manifest")
            )
    }

    /**
     * Clasifica [url] en un [StreamType].
     *
     * @param currentType tipo ya conocido (por ejemplo de una pasada anterior);
     *   se usa como respaldo cuando la URL no ofrece pistas.
     */
    fun classify(url: String?, currentType: String? = null): StreamType {
        if (url.isNullOrBlank()) return StreamType.EMBED

        val lower = url.lowercase(Locale.ROOT)

        if (KNOWN_EMBED_MARKERS.any { lower.contains(it) }) {
            if (isHls(url) || lower.contains(".mp4") || lower.contains("video.mp4")) {
                // Un proveedor conocido que apunta a un stream directo.
                return if (lower.contains(".mp4") || lower.contains("video.mp4")) {
                    StreamType.MP4
                } else {
                    StreamType.HLS
                }
            }
            return StreamType.CUSTOM
        }

        if (isHls(url)) return StreamType.HLS
        if (lower.contains(".mp4") || lower.contains("video.mp4") || lower.contains("googlevideo.com")) {
            return StreamType.MP4
        }

        // Sin pistas fiables y con un tipo previo, se respeta; si no, embed.
        return when (currentType?.lowercase(Locale.ROOT)) {
            "hls" -> StreamType.HLS
            "mp4" -> StreamType.MP4
            "custom" -> StreamType.CUSTOM
            else -> StreamType.EMBED
        }
    }
}
