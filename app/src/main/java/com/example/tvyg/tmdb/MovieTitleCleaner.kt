package com.example.tvyg.tmdb

import java.util.Locale

/**
 * Limpia un nombre de película tal y como viene en una lista IPTV para
 * quedarnos con el título que TMDB entiende.
 *
 * "Avatar.2009.1080p.BluRay.x264" -> "Avatar" (año 2009)
 * "Interstellar (2014) 1080p"     -> "Interstellar" (año 2014)
 * "El Señor de los Anillos: La Comunidad del Anillo 2001" -> título + año
 */
object MovieTitleCleaner {

    private val yearInParens = Regex("""\(?(\d{4})\)?""")
    private val qualityTags = listOf(
        "1080p", "720p", "4k", "2160p", "bluray", "brrip", "bdrip", "webdl",
        "webrip", "web", "hdtv", "h264", "h265", "x264", "x265", "hevc",
        "aac", "ac3", "dts", "dts-hd", "truehd", "5.1", "7.1", "2ch",
        "yify", "rarbg", "xvid", "divx", "mp4", "mkv", "avi", "repack",
        "proper", "extended", "remastered", "directors cut", "dc", "uncut",
        "subtitled", "dual audio", "latino", "castellano", "esp"
    )

    data class Cleaned(val title: String, val year: Int?)

    /** Devuelve el título limpio y, si lo hay, el año encontrado. */
    fun clean(raw: String): Cleaned {
        var text = raw.trim()
        if (text.isBlank()) return Cleaned("", null)

        // Quita los corchetes de sonido/idioma: "[ENG]", "[Español]".
        text = text.replace(Regex("""\[[^\]]*\]"""), " ")
        // Quita sufijos tipo "IMAX", "BD", "DVDRip".
        text = text.replace(Regex("""\b(bd|imax|dvdrip|dvdr)\b""", RegexOption.IGNORE_CASE), " ")

        // Un primer año entre paréntesis: "Título (2014)".
        val yearInParens = yearInParens.find(text)?.groupValues?.get(1)?.toIntOrNull()

        // Sustituye signos de puntuación por espacios para separar palabras.
        text = text.replace(Regex("""[._\-]"""), " ")

        var year: Int? = yearInParens

        // Después de separar, vuelve a buscar el año suelto.
        val foundYear = Regex("""\b(19\d{2}|20\d{2})\b""").find(text)?.value?.toIntOrNull()
        if (year == null) year = foundYear

        // Quita todo token que parezca un año (aparece pegado o suelto).
        text = text.replace(Regex("""\b(19\d{2}|20\d{2})\b"""), " ")

        // Quita las etiquetas de calidad.
        text = qualityTags.fold(text) { acc, tag ->
            acc.replace(Regex("""\b$tag\b""", RegexOption.IGNORE_CASE), " ")
        }

        // Comprime espacios y recorta.
        text = text.replace(Regex("""\s+"""), " ").trim()

        // La primera letra en mayúsculas para que parezca un título de cine.
        // Se deja en minúscula a TMDB decidir; aquí solo se normaliza espacios.
        text = text.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
        }

        return Cleaned(text, year)
    }

    /** Año válido para acotar la búsqueda (TMDB espera 1900..2100 aprox). */
    fun plausibleYear(year: Int?): Int? = year?.takeIf { it in 1900..2100 }
}
