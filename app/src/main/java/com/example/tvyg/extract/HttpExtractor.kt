package com.example.tvyg.extract

import com.example.tvyg.m3u.HttpConfig
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mozilla.javascript.Context
import java.util.concurrent.TimeUnit

/**
 * Resuelve un stream de vídeo real a partir de una página de alojamiento.
 *
 * Cuando [StreamClassifier] dice que la URL es un proveedor [StreamType.CUSTOM]
 * (filemoon, streamwish, vidhide…) o una página [StreamType.EMBED], no hay un
 * `.m3u8`/`.mp4` directo que reproducir: el vídeo vive dentro de la página y hay
 * que bajarla, seguir los iframes y dar con la URL del stream con sus cabeceras.
 *
 * Es el equivalente, adaptado a OkHttp y al modelo de TVYG, de los extractores
 * `u11` (filemoon), `ym3` (streamwish) y `e64` (vidhide) de la app de
 * referencia. No hace falta un WebView: la extracción es puramente HTTP + regex.
 */
object HttpExtractor {

    private const val UA_CHROME_130 =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(HttpConfig.CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(HttpConfig.READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** El stream ya resuelto, o null si no se consiguió extraer nada. */
    data class Extracted(
        val url: String,
        val headers: Map<String, String>,
        val type: StreamType
    )

    /**
     * Intenta resolver [url] en un stream real. Devuelve null si no se encontró
     * nada que reproducir (falla el extractor).
     */
    fun extract(url: String, extraHeaders: Map<String, String> = emptyMap()): Extracted? {
        val lower = url.lowercase()
        return when {
            lower.contains("mystream") || lower.contains("streamwish") ||
                lower.contains("vidhide") || lower.contains("vidhidepro") -> {
                extractWithPatterns(url, extraHeaders, browserHeaders(url))
            }

            lower.contains("filemoon") || lower.contains("filelions") -> {
                extractWithPatterns(url, extraHeaders, browserHeaders(url))
            }

            lower.contains("voe") -> extractVoe(url, extraHeaders)

            lower.contains("dood") -> extractDood(url, extraHeaders)

            lower.contains("rocketcine") || lower.contains("cuevana3") ||
                lower.contains("tomatomatela") || lower.contains("redirect") -> {
                extractRedirect(url, extraHeaders)
            }

            // Backend Bix: páginas multi-servidor (`riolame/server-nuevo-v2`) que
            // anuncian los hosts de reproducción reales (Streamwish, Vidhide…).
            lower.contains("riolame") || lower.contains("server-nuevo") -> {
                extractRiolame(url, extraHeaders)
            }

            // Backend Bix: páginas de reproducción H5 que guardan el stream tras
            // un token (`STREAM_TOKEN`) consultable vía `?action=get_stream`.
            lower.contains("h5_player") || lower.contains("api.cilo.lat") -> {
                extractH5Player(url, extraHeaders)
            }

            else -> extractWithPatterns(url, extraHeaders, browserHeaders(url))
        }
    }

    /** Una opción de servidor que ofrece un episodio del backend. */
    data class ServerOption(val name: String, val url: String)

    /**
     * Enumeración de servidores de reproducción de un episodio.
     *
     * El backend sirve dos formas de `file_url`:
     *  - `api.cilo.lat/h5_player?id=…`: un único servidor.
     *  - `riolame.online/server-nuevo-v2/?d=…`: una página que anuncia varios
     *    servidores (`data-name`/`data-link`). Aquí se devuelven todos para que
     *    la UI deje elegir; con una sola entrada el caller reproduce directo.
     */
    fun listServers(
        url: String,
        @Suppress("UNUSED_PARAMETER") extraHeaders: Map<String, String> = emptyMap()
    ): List<ServerOption> {
        val lower = url.lowercase()
        return when {
            lower.contains("riolame") || lower.contains("server-nuevo") ->
                listRiolameServers(url)
            else -> singleServer(url)
        }
    }

    /** Un episodio sin lista de servidores: uno solo, la propia URL. */
    private fun singleServer(url: String): List<ServerOption> =
        listOf(ServerOption("Auto", url))

    /** Los servidores que anuncia la página `riolame/server-nuevo-v2`. */
    private fun listRiolameServers(url: String): List<ServerOption> {
        val html = getText(url, browserHeaders(url)) ?: return singleServer(url)
        val servers = parseServerList(html)
        return if (servers.isEmpty()) singleServer(url) else servers
    }

    /**
     * Extrae los servidores de una página multi-servidor del backend. Cada uno
     * se anuncia con `data-link` (URL del embed) y `data-name` (etiqueta), que
     * pueden aparecer en cualquiera de los dos órdenes.
     */
    internal fun parseServerList(html: String): List<ServerOption> {
        val pairs = LinkedHashMap<String, String>() // link -> name
        Regex(
            "data-link=[\"']([^\"']+)[\"'][^>]*data-name=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { pairs[it.groupValues[1]] = it.groupValues[2] }
        Regex(
            "data-name=[\"']([^\"']+)[\"'][^>]*data-link=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { pairs[it.groupValues[2]] = it.groupValues[1] }
        return pairs.map { (link, name) ->
            ServerOption(name.ifBlank { "Servidor" }, link)
        }
    }

    /**
     * Resuelve una página multi-servidor probando cada uno hasta dar con un
     * stream utilizable (estos embeds ya los entienden los demás extractores).
     */
    private fun extractRiolame(url: String, extraHeaders: Map<String, String>): Extracted? {
        for (server in listRiolameServers(url)) {
            extract(server.url, extraHeaders)?.let { return it }
        }
        return null
    }

    /**
     * Extractores de las páginas `h5_player` del backend Bix (tipo
     * `https://api.cilo.lat/h5_player?id=…`).
     *
     * La página de reproducción no contiene el `.m3u8` directamente: lo guarda
     * tras una constante `STREAM_TOKEN` y expone un segundo endpoint
     * (`h5_player.html?action=get_stream&stream_token=…`) que devuelve JSON con
     * el `streamUrl` real. Este método hace exactamente esos dos pasos con HTTP.
     */
    private fun extractH5Player(url: String, @Suppress("UNUSED_PARAMETER") extraHeaders: Map<String, String>): Extracted? {
        // Las cabeceras declaradas por el backend para estos embeds suelen ser
        // plantillas vacías (Host/Referer/Origin a "example.com") que, si se
        // inyectan en la petición, rompen el CDN (403). El `.m3u8` firmado por
        // token funciona sin cabeceras, así que aquí solo se conserva el UA.
        val requestHeaders = ProviderHeaders.forUrl(url, emptyMap())
        val html = getText(url, requestHeaders) ?: return null

        val token = parseH5Token(html) ?: return null

        // El origen del `h5_player` (host + esquema) donde vive el get_stream.
        val schemeHost = Regex("^(https?://[^/]+)").find(url)?.groupValues?.get(1)
            ?: return null
        val getStreamUrl = "$schemeHost/h5_player.html?" +
            "action=get_stream&stream_token=" +
            java.net.URLEncoder.encode(token, "UTF-8")

        val json = getText(getStreamUrl, requestHeaders) ?: return null
        val streamUrl = parseStreamUrl(json) ?: return null

        // El JSON viene escapado (`https:\/\/…`).
        val unescaped = streamUrl.replace("\\/", "/")
        val type = if (unescaped.contains("m3u8", ignoreCase = true) ||
            StreamClassifier.isHls(unescaped)
        ) {
            StreamType.HLS
        } else {
            StreamType.MP4
        }
        // Única cabecera que se entrega al reproductor: el CDN no exige más y
        // enviar las plantillas del backend solo provocaría rechazos.
        val playHeaders = mapOf("User-Agent" to ProviderHeaders.CHROME_UA)
        return Extracted(unescaped, playHeaders, type)
    }

    /** Extrae la constante `STREAM_TOKEN` de la página del reproductor H5. */
    internal fun parseH5Token(html: String): String? =
        Regex(
            "STREAM_TOKEN\\s*=\\s*[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    /** Extrae `streamUrl` del JSON que devuelve `?action=get_stream`. */
    internal fun parseStreamUrl(json: String): String? =
        Regex(
            "\"streamUrl\"\\s*:\\s*\"([^\"]+)\"",
            RegexOption.IGNORE_CASE
        ).find(json)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    /** Regla general: GET de la página, extraer la primera URL `.m3u8`/`.mp4` robusta. */
    private fun extractWithPatterns(
        url: String,
        extraHeaders: Map<String, String>,
        headers: Map<String, String>
    ): Extracted? {
        val html = try {
            getText(url, headers)
        } catch (e: IOException) {
            return null
        } ?: return null

        if (isGeoBlocked(html)) return null

        // 1) Stream directo visible en el HTML.
        findStreamInHtml(html, url)?.let { return it }

        // 2) Embeds protegidos con JS (StreamWish/VidHide): el `.m3u8` no está
        //    en el HTML en bruto, vive en un packer `eval(function(p,a,c,k,e,d`).
        //    Se desempaqueta con Rhino y se releen los `links.hls2/hls4`.
        extractWithPacker(html, url, extraHeaders)?.let { return it }

        // 3) Sin stream directo, a lo mejor hay un iframe que lo tiene.
        return followIframe(html, url, extraHeaders)
    }

    /** true si el alojador bloquea por región o la página ya no existe. */
    private fun isGeoBlocked(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("not available in your country") ||
            lower.contains("file not found") || lower.contains("video not found")
    }

    /**
     * Desempaqueta el bloque ofuscado `eval(function(p,a,c,k,e,d)…` de los
     * proveedores StreamWish/VidHide y busca el stream en el JS resultante.
     *
     * El packer (Dean Edwards, base62) no deja el `.m3u8` a la vista: lo codifica
     * en un payload que solo se vuelve legible al ejecutar la función. Se evalúa
     * el IIFE con Rhino (motor JavaScript JVM, sin WebView) y se relee el código
     * desempaquetado buscando `links.hls2/hls4`, `sources` o un `.m3u8` directo.
     */
    private fun extractWithPacker(
        html: String,
        pageUrl: String,
        extraHeaders: Map<String, String>
    ): Extracted? {
        val unpacked = unpackPacker(html) ?: return null
        findStreamInHtml(unpacked, pageUrl)?.let { return it }
        return followIframe(unpacked, pageUrl, extraHeaders)
    }

    /**
     * Devuelve el JavaScript desempaquetado del packer `eval(function(p,a,c,k,e,d`
     * de [html], o null si no hay tal bloque o falla su ejecución.
     */
    internal fun unpackPacker(html: String): String? {
        val marker = "function(p,a,c,k,e,d"
        val start = html.indexOf(marker)
        if (start < 0) return null
        val evalStart = html.lastIndexOf("eval(", start)
        if (evalStart < 0) return null
        // Índice del '(' que abre el argumento de eval(...) (5º carácter de "eval(").
        val openIdx = html.indexOf('(', evalStart)
        val closeIdx = matchingParen(html, openIdx) ?: return null
        // El IIFE empieza en `function` y termina justo antes del ')' del eval.
        val iife = html.substring(start, closeIdx)
        return runJs("(" + iife + ")")
    }

    /** Índice del `)` que cierra el paréntesis abierto en [openIdx], o null. */
    internal fun matchingParen(s: String, openIdx: Int): Int? {
        var depth = 0
        var i = openIdx
        while (i < s.length) {
            when (s[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return null
    }

    /** Ejecuta [expression] con Rhino y devuelve su valor de retorno como texto. */
    private fun runJs(expression: String): String? = try {
        val cx = Context.enter()
        try {
            // Modo interpretado: más seguro y estable en Android.
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()
            val result = cx.evaluateString(scope, expression, "packer", 1, null)
            result?.toString()
        } finally {
            Context.exit()
        }
    } catch (e: Exception) {
        null
    }

    private fun extractVoe(url: String, extraHeaders: Map<String, String>): Extracted? {
        val headers = HashMap<String, String>()
        headers["User-Agent"] = ProviderHeaders.CHROME_UA
        headers.putAll(extraHeaders)
        val html = getText(url, headers) ?: return null
        return findStreamInHtml(html, url)
    }

    /** Dood: la página `/e/` contiene un token con el que firmar la URL móvil. */
    private fun extractDood(url: String, extraHeaders: Map<String, String>): Extracted? {
        val base = url.lowercase().let {
            when {
                it.contains("/d/") -> url.replace("/d/", "/e/")
                it.contains("doodstream.com") -> url.replace("doodstream.com", "dood.li")
                else -> url
            }
        }
        val headers = ProviderHeaders.forUrl(base, extraHeaders)
        val html = getText(base, headers) ?: return null

        val mobileUrl = Regex("<meta[^>]*\\bsrc=(['\"])([^'\"]+)['\"]", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(2)

        val pass = Regex("(pass|token)\\s*[:=]\\s*['\"]([0-9a-zA-Z]+)['\"]", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(2)

        val videoUrl = mobileUrl ?: Regex("https?://[^'\"\\s]+\\.(?:mp4|m3u8)[^'\"\\s]*", RegexOption.IGNORE_CASE)
            .find(html)?.value

        if (videoUrl == null) return null
        val finalUrl = if (pass != null && !videoUrl.contains("token")) {
            if (videoUrl.contains('?')) "$videoUrl&token=$pass" else "$videoUrl?token=$pass"
        } else {
            videoUrl
        }
        return Extracted(finalUrl, ProviderHeaders.forUrl(base, extraHeaders), StreamType.MP4)
    }

    /**
     * Cuevana3/tomatomatela: para estos a veces hace falta cargar la página del
     * embed y dejar que siga sus redirects; aquí se hace la petición GET con las
     * cabeceras de navegador y se busca el stream en la respuesta final.
     */
    private fun extractRedirect(url: String, extraHeaders: Map<String, String>): Extracted? {
        val headers = ProviderHeaders.forUrl(url, extraHeaders)
        val html = getText(url, headers) ?: return null
        return findStreamInHtml(html, url)
    }

    /** Sigue el primer iframe no publicitario y busca el stream en su página. */
    private fun followIframe(
        html: String,
        originalUrl: String,
        extraHeaders: Map<String, String>
    ): Extracted? {
        val iframe = Regex(
            "<iframe[^>]*\\ssrc=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(html).firstOrNull { src ->
            val s = src.groupValues[1]
            !s.contains("googlesyndication") && !s.contains("doubleclick") &&
                !s.contains("ads")
        }?.groupValues?.get(1) ?: return null

        val resolved = resolveRelativeUrl(originalUrl, iframe)
        val headers = ProviderHeaders.forUrl(resolved, extraHeaders)
        val iframeHtml = getText(resolved, headers) ?: return null
        return findStreamInHtml(iframeHtml, resolved)
    }

    /**
     * Busca la URL de stream en [html] con los patrones de streamwish/filemoon:
     * `var links`, `sources`, `file: "…m3u8…"` y, en último término, la primera
     * URL `.m3u8`/`.mp4` que aparezca.
     */
    internal fun findStreamInHtml(html: String, pageUrl: String): Extracted? {
        val patterns = listOf(
            Regex("var\\s+links\\s*=\\s*\\{([^}]+)\\}", RegexOption.IGNORE_CASE),
            Regex("sources\\s*:\\s*\\[\\s*\\{[^}]*?['\"]?file['\"]?\\s*:\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE),
            Regex("['\"]?file['\"]?\\s*:\\s*['\"](https?://[^'\"]+\\.m3u8[^'\"]*)['\"]", RegexOption.IGNORE_CASE)
        )

        for (pattern in patterns) {
            val match = pattern.find(html) ?: continue
            val candidate = extractUrlFromMatch(match)
            if (candidate != null) return buildResult(candidate, pageUrl)
        }

        return findAnyStreamUrl(html, pageUrl)
    }

    private fun extractUrlFromMatch(match: MatchResult): String? {
        // `var links = { "hls2": "...", "hls4": "..." }`
        val body = match.value
        val keyed = listOf(
            Regex("['\"]hls2['\"]\\s*:\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE),
            Regex("['\"]hls4['\"]\\s*:\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE)
        )
        for (k in keyed) {
            k.find(body)?.let { if (it.groupValues[1].isNotBlank()) return it.groupValues[1] }
        }
        // Fuente única (`source: "…"` o `sources:[{file:…}]`).
        if (match.groupValues.size > 1 && match.groupValues[1].isNotBlank()) {
            return match.groupValues[1]
        }
        return null
    }

    private fun findAnyStreamUrl(html: String, pageUrl: String): Extracted? {
        val urlPattern = Regex(
            "https?://[^'\"\\s<>\\)]+?\\.(?:m3u8|mp4)[^'\"\\s<>\\)]*",
            RegexOption.IGNORE_CASE
        )
        // Se prefiere la variante más informativa (master/index/playlist).
        val matches = urlPattern.findAll(html).map { it.value }.toList()
        val preferred = matches.filter { it.contains("master") || it.contains("index") || it.contains("playlist") }
        val selected = (preferred + matches).firstOrNull() ?: return null
        return buildResult(selected, pageUrl)
    }

    private fun buildResult(rawUrl: String, pageUrl: String): Extracted {
        var url = rawUrl.trim('"', '\'', '\\')
        // El fragmento (#…) no viaja en la petición y solo estorbaría al player.
        val hash = url.indexOf('#')
        if (hash >= 0) url = url.substring(0, hash)
        val type = if (url.contains("m3u8", ignoreCase = true) ||
            StreamClassifier.isHls(url)
        ) {
            StreamType.HLS
        } else {
            StreamType.MP4
        }
        return Extracted(url, ProviderHeaders.forUrl(url, ProviderHeaders.forUrl(pageUrl)), type)
    }

    /** Resuelve un enlace relativo del iframe contra la página que lo contiene. */
    private fun resolveRelativeUrl(baseUrl: String, target: String): String {
        if (target.startsWith("http://") || target.startsWith("https://")) return target
        val schemeHost = Regex("^(https?://[^/]+)").find(baseUrl)?.groupValues?.get(1) ?: return target
        if (target.startsWith("/")) return schemeHost + target
        return schemeHost + "/" + target
    }

    private fun browserHeaders(pageUrl: String): Map<String, String> {
        val headers = HashMap<String, String>()
        headers["User-Agent"] = UA_CHROME_130
        headers["Accept"] =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7"
        headers["Accept-Language"] = "es-CO,es-419;q=0.9,es;q=0.8,en;q=0.7"
        headers["Cache-Control"] = "no-cache"
        headers["Pragma"] = "no-cache"
        ProviderHeaders.forUrl(pageUrl).let { headers.putAll(it) }
        return headers
    }

    /** GET con cabeceras; devuelve el cuerpo como texto o null si no hay 2xx. */
    private fun getText(url: String, headers: Map<String, String>): String? {
        val builder = Request.Builder().url(url)
        for ((key, value) in headers) builder.header(key, value)
        val request = builder.build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body()?.string()
        }
    }
}
