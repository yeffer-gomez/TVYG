package com.example.tvyg

import kotlin.math.abs

/** Calidad que se deduce de la etiqueta o URL de un servidor. */
enum class StreamQuality { CAM, HD, UHD }

/**
 * Datos de presentación de una fila de servidor/capítulo, derivados del nombre
 * y la URL: calidad (HD · CAM · 4K), monograma del proveedor y su color.
 */
object ServerQuality {

    private val CAM_TOKENS = listOf("cam", "telesync", "hdcam", " ts", ".ts")
    private val UHD_TOKENS = listOf("4k", "uhd", "2160")
private val HD_TOKENS = listOf(
    "1080", "720", "fhd", "full hd", "web-dl", "webdl", "web rip", "webrip",
    "bluray", "brrip", "bdrip", "hdtv", "hdrip", "hd", "hq"
)

    /**
     * Calidad a partir del nombre y la URL. Orden importante: CAM primero para
     * que "HD CAM" sea CAM; si no hay pistas, null (sin etiqueta).
     */
    fun guess(name: String, url: String): StreamQuality? {
        val tokens = "$name $url".lowercase()
        if (CAM_TOKENS.any { tokens.contains(it) }) return StreamQuality.CAM
        if (UHD_TOKENS.any { tokens.contains(it) }) return StreamQuality.UHD
        if (HD_TOKENS.any { tokens.contains(it) }) return StreamQuality.HD
        return null
    }

    /**
     * Inicial del proveedor. En los capítulos ("1x02 · Título"), la inicial del
     * título del episodio; en los servidores, la del nombre. Si no hay letra,
     * "EP" por defecto.
     */
    fun monogram(label: String): String {
        val clean = label.trim()
            .replace(Regex("^\\d+[xX]\\d+\\s*[·.]\\s*"), "")
            .trim()
        val first = clean.firstOrNull()
        return if (first != null && first.isLetter()) first.uppercase() else "EP"
    }

    /** Índice de color del monograma, estable para un mismo proveedor. */
    fun monogramColorIndex(label: String): Int = abs(label.hashCode()) % MONOGRAM_COLORS.size

    val MONOGRAM_COLORS = intArrayOf(
        R.color.tv_primary,
        R.color.tv_accent,
        R.color.tv_star,
        R.color.quality_cam,
        R.color.quality_4k,
        R.color.quality_hd
    )
}