package com.example.tvyg.extract

/**
 * Coordina la resolución de un stream de reproducción.
 *
 * Dada la URL que entrega una lista M3U/Xtream, decide si se puede reproducir
 * directamente (con las cabeceras que exige el proveedor) o si hay que extraerla
 * de una página de alojamiento antes.
 */
object StreamResolver {

    /** El resultado de la resolución: la URL definitiva y sus cabeceras. */
    data class Resolved(
        val url: String,
        val headers: Map<String, String>,
        /** true si hubo que extraer la URL de una página (no es la original). */
        val extracted: Boolean
    )

    /**
     * Resuelve [url] para reproducirla.
     *
     * @param existingHeadera cabeceras que ya declaraba la lista para este canal.
     * @return [Resolved] con la URL y cabeceras finales, o null si no se pudo
     *   resolver nada (p. ej. el extractor no encontró un stream).
     */
    fun resolve(url: String, existingHeaders: Map<String, String> = emptyMap()): Resolved? =
        when (StreamClassifier.classify(url)) {
            // Stream directo: solo hay que asegurarse de las cabeceras del proveedor.
            StreamType.HLS, StreamType.MP4 -> {
                val headers = ProviderHeaders.forUrl(url, existingHeaders)
                Resolved(url, headers, extracted = false)
            }

            // Proveedor conocido (filemoon, streamwish, vidhide, voe, dood…):
            // se extrae la URL del stream real de su página.
            StreamType.CUSTOM -> {
                val extracted = HttpExtractor.extract(url, existingHeaders)
                if (extracted != null) {
                    Resolved(extracted.url, extracted.headers, extracted = true)
                } else {
                    // Si el extractor falla, se intenta reproducir la URL tal cual
                    // por si el proveedor entrega el vídeo sin firmar (best effort).
                    Resolved(url, ProviderHeaders.forUrl(url, existingHeaders), extracted = false)
                }
            }

            // Página sin marca de proveedor conocido: se toca tal cual y se
            // reproduciría directamente. Evita un GET de hasta 30 s sobre una URL
            // que quizá ya es un stream viable.
            StreamType.EMBED ->
                Resolved(url, ProviderHeaders.forUrl(url, existingHeaders), extracted = false)
        }
}
