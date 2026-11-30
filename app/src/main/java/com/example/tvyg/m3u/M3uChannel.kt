package com.example.tvyg.m3u

/**
 * Un canal/elemento de una lista M3U.
 *
 * [headers] y las dos propiedades de DRM salen de las directivas `#EXTVLCOPT`,
 * `#KODIPROP` y de los parámetros que algunas listas cuelgan de la propia URL
 * tras una barra vertical. Sin ellas hay servidores que responden 403 o que
 * entregan un stream cifrado que no se puede descifrar.
 */
data class M3uChannel(
    val name: String,
    val url: String,
    val logo: String = "",
    val group: String = "",
    /** Identificador para cruzar el canal con la guía XMLTV. */
    val tvgId: String = "",
    /** Número que la lista asigna al canal (`tvg-chno` en M3U, `num` en Xtream); 0 si no viene. */
    val number: Int = 0,
    /** Cabeceras HTTP que exige el servidor (User-Agent, Referer, Origin…). */
    val headers: Map<String, String> = emptyMap(),
    /** Sistema DRM declarado: com.widevine.alpha, org.w3.clearkey… */
    val licenseType: String = "",
    /** URL del servidor de licencias, o las claves en el propio valor. */
    val licenseKey: String = "",
    /**
     * Categorías adicionales a las que pertenece el canal. Xuper publica un
     * mismo directo en deportes, país, «más popular»… y duplicarlo en la lista
     * haría que «Todos» mostrase el mismo canal varias veces.
     */
    val groups: List<String> = emptyList()
) {
    /** [group] más [groups], sin vacíos ni repetidos, para pintar y filtrar. */
    val allGroups: List<String>
        get() = (listOf(group) + groups)
            .filter { it.isNotBlank() }
            .distinct()

    fun belongsTo(category: String): Boolean = allGroups.contains(category)
}

/**
 * Categorías presentes en una lista, ordenadas por cantidad de canales.
 * Un canal con varias pertenencias cuenta en todas sin aparecer duplicado.
 */
fun categoryNamesByPopularity(channels: List<M3uChannel>): List<String> {
    // LinkedHashMap conserva el orden de aparición para desempatar igual que
    // antes en las listas IPTV, donde no hay pertenencias múltiples.
    val counts = LinkedHashMap<String, Int>()
    for (channel in channels) {
        for (category in channel.allGroups) {
            counts[category] = (counts[category] ?: 0) + 1
        }
    }
    return counts.entries
        .sortedByDescending { it.value }
        .map { it.key }
}
