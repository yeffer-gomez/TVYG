package com.example.tvyg.epg

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone

/**
 * Parser en streaming de guías XMLTV.
 *
 * Estos ficheros pasan de los 50 MB con facilidad, así que no se carga el
 * documento en memoria: se recorre con XmlPullParser y solo se conservan los
 * programas de los canales que hay en la lista y dentro de la ventana temporal
 * que se va a mostrar.
 */
object XmltvParser {

    /**
     * @param wantedChannelIds identificadores presentes en la lista M3U (tvg-id).
     *        Vacío significa "todos".
     * @param fromMillis / [toMillis] ventana temporal que se conserva.
     */
    fun parse(
        input: InputStream,
        wantedChannelIds: Set<String>,
        fromMillis: Long,
        toMillis: Long
    ): Map<String, List<EpgProgramme>> {
        val byChannel = mutableMapOf<String, MutableList<EpgProgramme>>()

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("programme", true)) {
                readProgramme(parser, wantedChannelIds, fromMillis, toMillis)?.let { programme ->
                    byChannel.getOrPut(programme.channelId) { mutableListOf() }.add(programme)
                }
            }
            event = parser.next()
        }

        return byChannel.mapValues { (_, programmes) -> programmes.sortedBy { it.startMillis } }
    }

    /**
     * Lee un `<programme>` completo. Devuelve null si no interesa, pero consume
     * el elemento igualmente para dejar el parser en posición.
     */
    private fun readProgramme(
        parser: XmlPullParser,
        wantedChannelIds: Set<String>,
        fromMillis: Long,
        toMillis: Long
    ): EpgProgramme? {
        val channelId = parser.getAttributeValue(null, "channel").orEmpty()
        val start = parseTime(parser.getAttributeValue(null, "start").orEmpty())
        val stop = parseTime(parser.getAttributeValue(null, "stop").orEmpty())

        val wanted = channelId.isNotEmpty() &&
                (wantedChannelIds.isEmpty() || channelId in wantedChannelIds) &&
                start > 0L && stop > start &&
                stop >= fromMillis && start <= toMillis

        var title = ""
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    if (wanted && title.isEmpty() && parser.name.equals("title", true)) {
                        title = parser.nextText().trim()
                        // nextText consume el END_TAG del título
                        depth--
                    }
                }

                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return null
            }
        }

        if (!wanted || title.isEmpty()) return null
        return EpgProgramme(channelId, title, start, stop)
    }

    /**
     * Convierte `20240101120000 +0100` (o sin desplazamiento, que se toma como
     * UTC) a milisegundos de época.
     */
    fun parseTime(value: String): Long {
        val trimmed = value.trim()
        val digits = trimmed.takeWhile { it.isDigit() }
        if (digits.length < 12) return 0L

        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        calendar.clear()
        calendar.set(
            digits.substring(0, 4).toInt(),
            digits.substring(4, 6).toInt() - 1,
            digits.substring(6, 8).toInt(),
            digits.substring(8, 10).toInt(),
            digits.substring(10, 12).toInt(),
            if (digits.length >= 14) digits.substring(12, 14).toInt() else 0
        )

        var millis = calendar.timeInMillis

        // "+0100" significa que esa hora local va una hora por delante de UTC.
        val offset = trimmed.drop(digits.length).trim()
        if (offset.length >= 5 && (offset[0] == '+' || offset[0] == '-')) {
            val hours = offset.substring(1, 3).toIntOrNull() ?: 0
            val minutes = offset.substring(3, 5).toIntOrNull() ?: 0
            val sign = if (offset[0] == '+') -1 else 1
            millis += sign * (hours * 3_600_000L + minutes * 60_000L)
        }

        return millis
    }
}
