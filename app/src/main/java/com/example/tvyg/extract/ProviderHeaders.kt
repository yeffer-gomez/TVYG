package com.example.tvyg.extract

/**
 * Cabeceras HTTP que exigen los servidores de vídeo según quién los sirva.
 *
 * Muchos alojadores (filemoon, streamwish, vidhide, voe, dood…) rechazan la
 * petición de un reproductor sin `Referer`/`Origin`, o devuelven 403 si no ven
 * un User-Agent de navegador. Estas reglas son el trasvase al mundo M3U/Xtream
 * de la lógica que la app de referencia aplicaba por proveedor, pero devolviendo
 * un simple mapa nombre→valor que [com.example.tvyg.player.ChannelPlayer] ya
 * sabe inyectar en la fuente de datos de media3.
 */
object ProviderHeaders {

    /** User-Agent de escritorio que safari varios de estos alojadores. */
    const val CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"

    private val CUSTOM_WITH_UA = listOf("filemoon", "streamwish", "voe", "dood", "doodstream")

    private val DOOD_DOMAINS = listOf(
        "doodstream.com", "dood.watch", "dood.to", "dood.so", "dood.la",
        "dood.ws", "dood.sh", "dood.li"
    )

    /**
     * Cabeceras recomendadas para reproducir [url].
     *
     * Se combina con [existing]: las que ya traía la lista M3U/Xtream tienen
     * prioridad, solo se añaden las que faltan (por eso un canal que ya declara
     * su propio Referer no lo machaca).
     */
    fun forUrl(url: String, existing: Map<String, String> = emptyMap()): Map<String, String> {
        val lower = url.lowercase()
        val headers = LinkedHashMap<String, String>()

        val referer = refererFor(url)
        val origin = originFor(url)
        val needsUA = CUSTOM_WITH_UA.any { lower.contains(it) } ||
            DOOD_DOMAINS.any { lower.contains(it) }

        if (needsUA) headers["User-Agent"] = CHROME_UA
        if (referer != null) headers["Referer"] = referer
        if (origin != null) headers["Origin"] = origin

        // Lo que ya declara la lista manda sobre la heurística.
        for ((key, value) in existing) {
            headers.remove(key)
            headers[key] = value
        }
        return headers
    }

    /**
     * Referer lógico para un stream servido bajo [url].
     *
     * filemoon/voe/dood sirven el vídeo desde un subdominio distinto al de la
     * página, así que el Referer es la propia URL del embed; para el resto vale
     * el esquema://host de la URL.
     */
    private fun refererFor(url: String): String? {
        val lower = url.lowercase()
        if (lower.contains("filemoon") || lower.contains("streamwish") ||
            lower.contains("vidhide") || lower.contains("voe") ||
            DOOD_DOMAINS.any { lower.contains(it) }
        ) {
            return schemeHost(url) ?: url
        }
        return schemeHost(url)
    }

    private fun originFor(url: String): String? {
        // Solo los que de verdad comprueban CORS/Origin.
        val lower = url.lowercase()
        if (!(lower.contains("filemoon") || lower.contains("voe") ||
                DOOD_DOMAINS.any { lower.contains(it) })
        ) {
            return null
        }
        return schemeHost(url)
    }

    /** `http://host` (o `https://host`) de [url], o null si no se puede extraer. */
    private fun schemeHost(url: String): String? {
        val match = Regex("^(https?://[^/]+)").find(url) ?: return null
        return match.groupValues[1]
    }
}
