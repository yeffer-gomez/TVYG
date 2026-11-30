package com.example.tvyg.m3u

import java.net.URLDecoder

/**
 * Parser de listas M3U / M3U8 extendidas (formato IPTV).
 *
 * Soporta:
 *  - #EXTM3U url-tvg="..."   (guía XMLTV de la lista, ver [parseEpgUrl])
 *  - #EXTINF:-1 tvg-id="" tvg-name="" tvg-logo="" group-title="",Nombre del canal
 *  - #EXTGRP:Categoria  (categoría en línea aparte)
 *  - #EXTVLCOPT:http-user-agent=... / http-referrer=... / http-origin=...
 *  - #KODIPROP:inputstream.adaptive.license_type / license_key / stream_headers
 *  - URLs con parámetros colgando: http://…/stream|User-Agent=X&Referer=Y
 *  - Listas simples: una URL por línea, sin cabeceras #EXTINF
 *  - Cualquier otra línea de opciones se ignora
 */
object M3uParser {

    private val attributeRegex = Regex("""([\w-]+)\s*=\s*"([^"]*)"""")

    /**
     * URL de la guía XMLTV declarada en la cabecera `#EXTM3U`, si la hay.
     * Solo mira la primera línea, así que es barato llamarlo aparte del parseo.
     */
    fun parseEpgUrl(content: String): String? {
        val header = content.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        if (!header.startsWith("#EXTM3U", ignoreCase = true)) return null

        val attributes = parseAttributes(header)
        val raw = attributes["url-tvg"] ?: attributes["x-tvg-url"] ?: attributes["tvg-url"]

        // Algunas listas encadenan varias guías separadas por comas; se usa la primera.
        return raw?.split(',')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("http", ignoreCase = true) }
    }

    fun parse(content: String): List<M3uChannel> {
        val channels = mutableListOf<M3uChannel>()
        var pending = PendingChannel()

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.isEmpty() -> return@forEach

                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attributes = parseAttributes(line)
                    pending = PendingChannel(
                        name = extractDisplayName(line, attributes),
                        logo = attributes["tvg-logo"] ?: attributes["logo"] ?: "",
                        group = attributes["group-title"] ?: "",
                        tvgId = attributes["tvg-id"] ?: "",
                        number = parseNumber(attributes),
                        hasInfo = true
                    )
                }

                line.startsWith("#EXTGRP", ignoreCase = true) -> {
                    val group = line.substringAfter(':', "").trim()
                    if (group.isNotEmpty()) pending.group = group
                }

                line.startsWith("#EXTVLCOPT", ignoreCase = true) ->
                    applyVlcOption(pending, line.substringAfter(':', "").trim())

                line.startsWith("#KODIPROP", ignoreCase = true) ->
                    applyKodiProp(pending, line.substringAfter(':', "").trim())

                // Cualquier otro comentario/directiva se ignora
                line.startsWith("#") -> return@forEach

                else -> {
                    val (url, urlHeaders) = splitUrlOptions(line)
                    channels.add(pending.toChannel(url, urlHeaders))
                    pending = PendingChannel()
                }
            }
        }

        return channels
    }

    /** Datos acumulados entre un `#EXTINF` y la URL que lo sigue. */
    private class PendingChannel(
        var name: String = "",
        var logo: String = "",
        var group: String = "",
        var tvgId: String = "",
        var number: Int = 0,
        var hasInfo: Boolean = false
    ) {
        val headers = mutableMapOf<String, String>()
        var licenseType: String = ""
        var licenseKey: String = ""

        fun toChannel(url: String, urlHeaders: Map<String, String>) = M3uChannel(
            name = if (hasInfo && name.isNotEmpty()) name else fallbackName(url),
            url = url,
            logo = logo,
            group = group.ifEmpty { "Sin categoría" },
            tvgId = tvgId,
            number = number,
            // Lo que cuelga de la URL manda: es lo más específico del canal.
            headers = headers + urlHeaders,
            licenseType = licenseType,
            licenseKey = licenseKey
        )
    }

    /**
     * Número de canal declarado en el `#EXTINF`. Cada exportador usa un atributo
     * distinto para lo mismo, y algunas listas lo escriben con decimales
     * ("379.0"), así que se toma solo la parte entera.
     */
    private fun parseNumber(attributes: Map<String, String>): Int {
        val raw = attributes["tvg-chno"]
            ?: attributes["tvg-num"]
            ?: attributes["channel-number"]
            ?: attributes["chno"]
            ?: return 0
        return raw.trim().substringBefore('.').toIntOrNull()?.takeIf { it > 0 } ?: 0
    }

    private fun applyVlcOption(pending: PendingChannel, option: String) {
        val key = option.substringBefore('=').trim().lowercase()
        val value = option.substringAfter('=', "").trim()
        if (value.isEmpty()) return

        when (key) {
            "http-user-agent" -> pending.headers["User-Agent"] = value
            "http-referrer", "http-referer" -> pending.headers["Referer"] = value
            "http-origin" -> pending.headers["Origin"] = value
        }
    }

    private fun applyKodiProp(pending: PendingChannel, property: String) {
        val key = property.substringBefore('=').trim().lowercase()
        val value = property.substringAfter('=', "").trim()
        if (value.isEmpty()) return

        // La propiedad llega con prefijo (inputstream.adaptive.license_key y
        // variantes según la versión de Kodi), así que se compara por el final.
        when {
            key.endsWith("license_type") -> pending.licenseType = value
            key.endsWith("license_key") -> pending.licenseKey = value
            key.endsWith("stream_headers") || key.endsWith("manifest_headers") ->
                pending.headers.putAll(parseParameters(value))
        }
    }

    /** Separa `http://host/stream|User-Agent=X&Referer=Y` en URL y cabeceras. */
    private fun splitUrlOptions(line: String): Pair<String, Map<String, String>> {
        val pipe = line.indexOf('|')
        if (pipe < 0) return line to emptyMap()

        val url = line.substring(0, pipe).trim()
        return url to parseParameters(line.substring(pipe + 1))
    }

    /** `User-Agent=X&Referer=Y` → cabeceras HTTP con el nombre normalizado. */
    private fun parseParameters(raw: String): Map<String, String> =
        raw.split('&').mapNotNull { part ->
            val name = part.substringBefore('=').trim()
            val value = part.substringAfter('=', "").trim()
            if (name.isEmpty() || value.isEmpty()) null else headerName(name) to decode(value)
        }.toMap()

    private fun headerName(name: String): String = when (name.lowercase()) {
        "user-agent" -> "User-Agent"
        "referer", "referrer" -> "Referer"
        "origin" -> "Origin"
        "cookie" -> "Cookie"
        else -> name
    }

    /**
     * Solo se descodifica lo que viene porcentual: `URLDecoder` convertiría los
     * `+` de un User-Agent normal en espacios y lo dejaría inservible.
     */
    private fun decode(value: String): String {
        if (!value.contains('%')) return value
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun parseAttributes(line: String): Map<String, String> {
        return attributeRegex.findAll(line)
            .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
    }

    /**
     * El nombre visible es todo lo que sigue a la primera coma que no está dentro
     * de un atributo entre comillas (se toma la primera y no la última porque el
     * propio nombre puede llevar comas: "Canal 5, HD"). Si no hay, se usa tvg-name.
     */
    private fun extractDisplayName(line: String, attributes: Map<String, String>): String {
        var insideQuotes = false
        var commaIndex = -1
        for (i in line.indices) {
            when (line[i]) {
                '"' -> insideQuotes = !insideQuotes
                ',' -> if (!insideQuotes) {
                    commaIndex = i
                    break
                }
            }
        }
        val name = if (commaIndex >= 0) line.substring(commaIndex + 1).trim() else ""
        return when {
            name.isNotEmpty() -> name
            !attributes["tvg-name"].isNullOrBlank() -> attributes["tvg-name"]!!
            else -> ""
        }
    }

    private fun fallbackName(url: String): String {
        val lastSegment = url.substringAfterLast('/').substringBefore('?')
        return if (lastSegment.isNotBlank()) lastSegment else url
    }
}
