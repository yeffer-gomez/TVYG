package com.example.tvyg.xuper

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Protocolo del portal Xuper, reimplementado a partir del plugin API 9.
 *
 * Todo el cuerpo viaja como hex del texto Base64 de un bloque DESede cifrado.
 * Las claves del JSON importan: el runtime añade primero `portalCode/userId/
 * userToken`, después los campos de la llamada y por último los del dispositivo;
 * estos últimos sobrescriben duplicados (por ejemplo `reserve1`).
 */
internal object XuperProtocol {

    const val HOST_PRIMARY = "osuhk.m3x8o50te.com"
    const val HOST_FALLBACK = "oogoy.f30c96w8.com"
    const val APP_ID = "com.android.msandroid"
    // Versión de cliente vigente en el portal. La anterior (49902/43404) fue
    // retirada: el servidor respondía portal200001 ("versión ya no disponible").
    const val APK_VERSION = "49920"
    const val APK_VER_HEADER = "49920"
    const val SPKG_VER = "2025-08-07 05:40:11_36_16_"
    const val PORTAL_CODE = "masnew"
    const val USER_AGENT = "okhttp/3.12.12"
    const val USER_AGENT_CDN = "Ranger/4.9.4-17294ac0"
    const val FIXED_MAC = "02:00:00:00:00:00"
    const val SNTOKEN_SALT = "ntFT65w6itH!lHCPw7D=@qnsFC5adD28"
    // Clave de transporte que el portal acepta junto a 49920 (la antigua
    // e7af1ed7… también devolvía portal200001).
    const val MAGIS_KEY_HEX = "db5ddfdb869cff5e1beffe1cd37fdadb4f7fdfcdde69dd5b"
    const val CLIENT_META_CIPHERTEXT = "p1dfai0pRX+vtZos8omatm5pbt9aDCA47wvSGInW+lEfTemVH4UvXg=="
    const val REF_PREFIX = "magis1:"
    const val URL_PREFIX = "xuper:"
    const val LIVE_URL_PREFIX = "xuperlive:"
    const val LIVE_ROOT = "masnew_live"
    const val LIVE_APP_VERSION_HEADER = "49920"
    const val LIVE_X_BUFFER = "0"
    const val MIN_CALL_SPACING_MS = 400L
    val DEAD_SESSION_CODES = setOf("aaa100027", "aaa100028")
    const val PORTAL_VERSION_DISABLED = "portal200001"

    private val secureRandom = SecureRandom()
    private val desKey by lazy { SecretKeySpec(hexToBytes(MAGIS_KEY_HEX), "DESede") }

    /** Semilla descifrada de `X-Client-Meta`, igual que en Xuper Pro. */
    private val clientSeed by lazy {
        try {
            val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, desKey)
            String(cipher.doFinal(base64Decode(CLIENT_META_CIPHERTEXT)), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w("TvygXuper", "No se pudo descifrar clientSeed", e)
            ""
        }
    }

    fun requestHeaders(): Map<String, String> {
        val hex = randomHex(16).toCharArray()
        hex[12] = '4'
        hex[16] = "89ab"[(hex[16].digitToInt(16) and 3)]
        val trace = buildString(36) {
            append(hex.concatToString(0, 8)); append('-')
            append(hex.concatToString(8, 12)); append('-')
            append(hex.concatToString(12, 16)); append('-')
            append(hex.concatToString(16, 20)); append('-')
            append(hex.concatToString(20, 32))
        }
        return mapOf(
            "X-Request-Trace" to trace,
            "X-Client-Meta" to md5(trace + clientSeed)
        )
    }

    // ------------------------------------------------------------ Referencias

    fun wrap(ref: String): String = URL_PREFIX + ref

    fun unwrap(url: String): String? =
        url.takeIf { it.startsWith(URL_PREFIX) }?.removePrefix(URL_PREFIX)

    fun encodeRef(contentId: String, programType: String = "movie", episode: Int = 0): String =
        "$REF_PREFIX${programType.ifBlank { "movie" }}:$episode:$contentId"

    fun decodeRef(ref: String): XuperRef? {
        if (!ref.startsWith(REF_PREFIX)) return null
        val parts = ref.split(":", limit = 4)
        if (parts.size < 4 || parts[3].isBlank()) return null
        return XuperRef(
            contentId = parts[3],
            programType = parts[1].ifBlank { "movie" },
            episode = parts[2].toIntOrNull() ?: 0
        )
    }

    /** Cambia el capítulo de una referencia de serie sin perder su contentId. */
    fun withEpisode(ref: String, episode: Int): String? =
        decodeRef(ref)?.let { encodeRef(it.contentId, it.programType, episode) }

    private val LIVE_CODE = Regex("[A-Za-z0-9._~-]{1,2000}")

    /** Un canal en vivo se guarda como `xuperlive:<código>` para no perder su identidad al firmar. */
    fun wrapLive(code: String): String = LIVE_URL_PREFIX + code

    fun liveCode(url: String): String? =
        url.takeIf { it.startsWith(LIVE_URL_PREFIX) }
            ?.removePrefix(LIVE_URL_PREFIX)
            ?.takeIf { LIVE_CODE.matches(it) }

    // ---------------------------------------------------------------Crypto

    fun hexToBytes(value: String): ByteArray {
        val clean = value.trim()
        require(clean.length % 2 == 0) { "hex impar" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    /** Bloque DESede → Base64 → hex del texto Base64 (lo que espera el portal). */
    fun encryptBody(body: JsonObject): String {
        val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, desKey)
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val padded = cipher.doFinal(bytes)
        val base64 = ByteString.of(*padded).base64()
        return bytesToHex(base64.toByteArray(Charsets.US_ASCII))
    }

    /** Hex → texto Base64 → DESede → JSON interior. */
    fun decryptBlob(wireHex: String): String {
        val base64 = String(hexToBytes(wireHex), Charsets.US_ASCII)
        val raw = base64Decode(base64)
        val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, desKey)
        return String(cipher.doFinal(raw), Charsets.UTF_8)
    }

    /** Base64 estándar sin depender de `java.util.Base64` (API 26). */
    private fun base64Decode(text: String): ByteArray {
        val chars = text.filterNot { it.isWhitespace() }
        require(chars.length % 4 == 0) { "base64 de respuesta inválido" }
        val out = ByteArray(chars.length / 4 * 3)
        var outIndex = 0
        var index = 0
        while (index < chars.length) {
            val chunk = chars.substring(index, index + 4)
            val padding = chunk.count { it == '=' }
            require(padding <= 2) { "base64 de respuesta inválido" }
            val value = chunk.fold(0L) { acc, ch ->
                val digit = when (ch) {
                    in 'A'..'Z' -> ch - 'A'
                    in 'a'..'z' -> ch - 'a' + 26
                    in '0'..'9' -> ch - '0' + 52
                    '+' -> 62
                    '/' -> 63
                    '=' -> 0
                    else -> error("base64 de respuesta inválido")
                }
                (acc shl 6) or digit.toLong()
            }
            out[outIndex++] = (value shr 16).toByte()
            if (padding < 2) out[outIndex++] = (value shr 8).toByte()
            if (padding == 0) out[outIndex++] = value.toByte()
            index += 4
        }
        return out.copyOf(outIndex)
    }

    fun md5(value: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return bytesToHex(bytes)
    }

    // ---------------------------------------------------------------Cuerpo

    /** Campos fijos del dispositivo que el plugin añade a TODAS las llamadas. */
    fun addDeviceFields(body: JsonObject, sn: String) {
        body.addProperty("loginType", "2")
        body.addProperty("appLanguage", "en")
        body.addProperty("hardwareInfo", "ranchu")
        body.addProperty("model", "sdk_gphone64_arm64")
        body.addProperty("product", "sdk_gphone64_arm64")
        body.addProperty("cpu", "arm64-v8a")
        body.addProperty("B29", "")
        body.addProperty("reserve1", "")
        body.addProperty("deviceToken", "")
        body.addProperty("drmId", "")
        body.addProperty("sdkVer", 36)
        body.addProperty("apkVersion", APK_VERSION)
        body.addProperty("sysVersion", SPKG_VER)
        body.addProperty("appId", APP_ID)
        body.addProperty("sn", sn)
    }

    /**
     * Orden: credenciales, campos de la llamada, dispositivo. Gson conserva el
     * orden de inserción, así que el JSON cifrado coincide con el del plugin.
     */
    fun buildBody(bean: JsonObject, userId: String, userToken: String, sn: String, authenticated: Boolean): JsonObject {
        val body = JsonObject()
        if (authenticated) {
            body.addProperty("portalCode", PORTAL_CODE)
            body.addProperty("userId", userId)
            body.addProperty("userToken", userToken)
        }
        for ((key, value) in bean.entrySet()) body.add(key, value)
        addDeviceFields(body, sn)
        return body
    }

    fun activeBean(snToken: String): JsonObject = JsonObject().apply {
        addProperty("snToken", snToken)
        addProperty("authVersion", "")
        addProperty("authCode", "")
        addProperty("preCode", "")
        addProperty("macAddr", FIXED_MAC)
        addProperty("reserve1", "")
        addProperty("openNum", 4)
        addProperty("channel", "default")
        addProperty("matadata", "")
        addProperty("signdata", "")
    }

    fun slbBean(): JsonObject = JsonObject().apply {
        addProperty("hasPay", "0")
        addProperty("userIdentity", "1")
        addProperty("type", "merge")
        addProperty("appVer", APK_VERSION)
        addProperty("lang", "es")
        addProperty("encMediaSupported", 1)
        add("liveCodeList", JsonArray().apply { add("masnew_live") })
        addProperty("appParams", "")
        addProperty("reserve1", FIXED_MAC)
        addProperty("pipFlag", "0")
    }

    /** La lista de canales se pide con el código concreto, no con la raíz `masnew_live`. */
    fun liveSlbBean(code: String): JsonObject = JsonObject().apply {
        addProperty("hasPay", "0")
        addProperty("userIdentity", "1")
        addProperty("type", "merge")
        addProperty("appVer", APK_VERSION)
        addProperty("lang", "es")
        addProperty("encMediaSupported", 1)
        add("liveCodeList", JsonArray().apply { add(code) })
        addProperty("appParams", "")
        addProperty("reserve1", FIXED_MAC)
        addProperty("pipFlag", "0")
    }

    fun buildFingerprint(): JsonObject = JsonObject().apply {
        addProperty("board", "goldfish_arm64")
        addProperty("brand", "google")
        addProperty("cpuAbi", "arm64-v8a")
        addProperty("device", "emu64a")
        addProperty("diskInfo", "8GB")
        addProperty("display", "sdk_gphone64_arm64")
        addProperty("fingerprint", "google/sdk_gphone64_arm64/emu64a:14/UE1A.230829.036/11228894:user/release-keys")
        addProperty("hardware", "ranchu")
        addProperty("host", "abfarm")
        addProperty("manufacturer", "Google")
        addProperty("ramSize", "4GB")
        addProperty("romSize", "8GB")
        addProperty("tags", "release-keys")
        addProperty("verId", "")
        addProperty("androidId", randomHex(8))
        addProperty("cpuId", randomHex(8))
        addProperty("serialNumber", randomHex(8))
        addProperty("etheMac", randomMac())
        addProperty("gatewayMac", randomMac())
        addProperty("wifiMac", randomMac())
    }

    fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return bytesToHex(bytes)
    }

    fun randomMac(): String = randomHex(6).chunked(2).joinToString(":")

    // ------------------------------------------------------------Respuesta

    /** Acepta `data` cifrado (string), objeto directo o la propia envoltura. */
    fun parseEnvelope(text: String, path: String = ""): JsonObject {
        val outer = JsonParser().parse(text).asJsonObject
        val code = outer.string("returnCode")
        if (code.isNotBlank() && code != "0") {
            val message = outer.string("msg").ifBlank { outer.string("message") }
            Log.w("TvygXuper", "portal error path=$path returnCode=$code msg=$message raw=${text.take(600)}")
            throw XuperException(code, message.ifBlank { "Xuper devolvió $code" })
        }
        val data = outer.get("data")
        return when {
            data != null && data.isJsonPrimitive && data.asJsonPrimitive.isString ->
                JsonParser().parse(decryptBlob(data.asString)).asJsonObject
            data != null && data.isJsonObject -> data.asJsonObject
            else -> outer
        }
    }

    fun JsonObject.string(name: String): String {
        val value = get(name) ?: return ""
        return if (value.isJsonPrimitive) value.asString else ""
    }

    fun JsonObject.int(name: String): Int =
        string(name).toIntOrNull() ?: 0

    fun JsonObject.array(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    fun JsonArray.objects(): List<JsonObject> =
        mapNotNull { element: JsonElement? -> element?.takeIf { it.isJsonObject }?.asJsonObject }

    // --------------------------------------------------------------Búsqueda

    /** Normaliza igual que el backend Bix: sin acentos ni símbolos. */
    fun normalize(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    /**
     * Xuper publica las series una entrada por temporada ("Breaking Bad T1",
     * "… T5"). Se ignora esa cola para comparar con el título de TMDB.
     */
    fun comparableTitle(raw: String): String =
        normalize(raw).replace(Regex("(?: t| temporada| season| s) ?\\d+$"), "").trim()

    /**
     * Número de temporada publicado en el título de Xuper. Xuper crea una
     * entrada distinta por temporada (`Breaking Bad T1`…`T5`) y sin este número
     * no se pueden cruzar sus capítulos con los del backend Bix.
     */
    fun seasonNumber(raw: String): Int? {
        val match = Regex(
            "(?:\\s+t|\\s+temporada|\\s+season|\\s+s)\\s*(\\d+)\\s*$",
            RegexOption.IGNORE_CASE
        ).find(raw.trim())
        return match?.groupValues?.get(1)?.toIntOrNull()
    }

    /**
     * De un `searchByName` con varias entradas por temporada se conservan todas
     * las que superan el umbral y comparten título. Quedarse solo con la mejor
     * puntuación (la del año de estreno) hacía que T2…T5 no aparecieran nunca.
     */
    fun chooseSeriesSeasons(
        scored: List<Pair<XuperSearchItem, Int>>
    ): List<Pair<XuperSearchItem, Int>> {
        val groups = scored.filter { (item, score) ->
            score >= MIN_MATCH_SCORE && item.kind == "series"
        }.groupBy { (item, _) -> comparableTitle(item.title) }
        // El grupo más numeroso es la serie; si empatan dos series distintas,
        // se prefiere la mejor puntuación y, si también empatan, no se elige.
        val ranked = groups.values.sortedWith(
            compareByDescending<List<Pair<XuperSearchItem, Int>>> { it.size }
                .thenByDescending { group -> group.maxOf { it.second } }
        )
        val best = ranked.firstOrNull() ?: return emptyList()
        val runnerUp = ranked.getOrNull(1)
        if (runnerUp != null && runnerUp.size == best.size &&
            runnerUp.maxOf { it.second } == best.maxOf { it.second }
        ) return emptyList()

        return best.groupBy { (item, _) -> seasonNumber(item.title) }
            .entries
            .sortedBy { (number, _) -> number ?: Int.MAX_VALUE }
            .flatMap { (_, entries) ->
                // Dos entradas con el mismo número de temporada son ambiguas.
                if (entries.size > 1 &&
                    entries.map { it.first.year }.distinct().size > 1
                ) emptyList() else listOf(entries.maxByOrNull { it.second }!!)
            }
    }

    private fun allWordsContained(candidate: String, wanted: String): Boolean {
        val c = comparableTitle(candidate).split(' ').filter { it.isNotBlank() }.toSet()
        val w = comparableTitle(wanted).split(' ').filter { it.isNotBlank() }.toSet()
        if (w.size < 2 || w.isEmpty()) return false
        return w.all { it in c }
    }

    /**
     * Puntúa un resultado: coincidencia exacta del título, del título original,
     * año y tipo. Un resultado sin coincidencia clara no se añade a la ficha.
     */
    fun matchScore(item: XuperSearchItem, primary: String, original: String, year: Int, wantSeries: Boolean): Int {
        val titles = listOf(primary, original).filter { it.isNotBlank() }
        var score = 0
        if (titles.any { comparableTitle(it) == comparableTitle(item.title) }) {
            score += 4
        } else if (titles.any { allWordsContained(item.title, it) }) {
            score += 2
        }
        if (year > 0 && item.year.toIntOrNull() == year) score += 2
        score += if ((item.kind == "series") == wantSeries) 1 else -4
        return score
    }

    const val MIN_MATCH_SCORE = 4

    // ------------------------------------------------------------Capítulos

    fun findChapter(chapters: List<XuperChapter>, episode: Int): XuperChapter? =
        if (episode <= 0) chapters.firstOrNull()
        else chapters.firstOrNull { it.number == episode }

    /**
     * Selecciona el track del capítulo pedido. Si la respuesta es ambigua no se
     * elige cualquiera: se devuelve null para no reproducir el episodio erróneo.
     */
    fun selectPlaybackEpisode(rows: List<JsonObject>, chapter: XuperChapter?): JsonObject? {
        if (rows.isEmpty()) return null
        if (chapter == null) return rows.first()
        val number = { row: JsonObject -> row.string("episodeNumber").toIntOrNull() ?: 0 }
        val sameId = if (chapter.contentId.isBlank()) emptyList()
        else rows.filter { it.string("programContentId") == chapter.contentId }

        if (sameId.isNotEmpty()) {
            val byNumber = sameId.filter { number(it) == chapter.number }
            if (byNumber.isNotEmpty()) return byNumber.first()
            // El portal responde `episodeNumber=1` para cualquier capítulo
            // cuando la petición trae un solo vídeo. Si el ID coincide exactly
            // y no hay otra fila, esa coincidencia es concluyente.
            if (sameId.size == 1) return sameId.first()
            return null
        }

        if (chapter.number > 0) {
            val matches = rows.filter { number(it) == chapter.number }
            return if (matches.size == 1) matches.first() else null
        }
        return rows.singleOrNull()
    }

    private fun mediaScore(track: JsonObject): Int {
        val h264 = track.string("encodeFormat").equals("h264", ignoreCase = true)
        val mp4 = track.string("videoFormat").equals("mp4", ignoreCase = true)
        return (if (h264) 0 else 2) + (if (mp4) 0 else 1)
    }

    /** Tracks reproducibles ordenados como el plugin: h264+mp4 primero. */
    fun rankedMedia(episode: JsonObject?): List<JsonObject> {
        if (episode == null) return emptyList()
        val groups = episode.array("totalMovieList")?.objects().orEmpty()
        val tracks = mutableListOf<JsonObject>()
        for (group in groups) {
            for (track in group.array("movieList")?.objects().orEmpty()) {
                if (track.string("contentId").isNotBlank()) tracks += track
            }
        }
        // sortBy es estable: conserva el orden del portal para empatar.
        return tracks.sortedBy { mediaScore(it) }
    }

    fun licenseOf(track: JsonObject): String =
        track.array("licenseList")?.objects()?.firstOrNull()?.string("license").orEmpty()

    private fun withScheme(address: String): String {
        val clean = address.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        return when {
            clean.startsWith("http://", true) || clean.startsWith("https://", true) -> clean
            else -> "https://$clean"
        }
    }

    /**
     * El portal devuelve la autorización como una query plana, sin `?`:
     * `client_ip=1&...&sign_type=cfl&...`. Buscar solo tras `?` descartaba
     * todos los CDN reales. Si la URL trae `?`, se usa solo la query.
     */
    private fun isCfl(url: String): Boolean {
        val query = url.substringAfterLast('?', url)
        return query.split('&').any { it.trim() == "sign_type=cfl" }
    }

    /** Primer CDN `vod/free` con token cfl, con su base y su query de autorización. */
    fun selectCdn(slb: JsonObject): XuperCdn? {
        for (cdn in slb.array("cdn_list")?.objects().orEmpty()) {
            if (cdn.string("tag") != "vod") continue
            val cfl = cdn.array("url_list")?.objects().orEmpty().firstOrNull { entry ->
                (isCfl(entry.string("url")) || entry.string("sign_type") == "cfl") &&
                    entry.string("tag") == "free"
            } ?: continue
            val base = withScheme(cdn.string("main_addr"))
                .takeIf { it.isNotBlank() }
                ?: withScheme(cdn.string("spared_addr")).takeIf { it.isNotBlank() }
                ?: continue
            return XuperCdn(base, cfl.string("url"))
        }
        return null
    }

    /** `v4/startPlayLive` da la licencia; si no trae playCode se usa el del canal. */
    fun selectLiveSignal(play: JsonObject): XuperLiveSignal? {
        var firstLicense = ""
        for (row in play.array("liveAddressList")?.objects().orEmpty()) {
            val license = row.string("license")
            val playCode = row.string("playCode")
            if (firstLicense.isBlank() && license.isNotBlank()) firstLicense = license
            if (playCode.isNotBlank() && license.isNotBlank()) {
                return XuperLiveSignal(playCode, license)
            }
        }
        return XuperLiveSignal("", firstLicense).takeIf { it.license.isNotBlank() }
    }

    private val LIVE_TOKEN = Regex("token=([0-9A-Fa-f]{32})")
    private val LIVE_HOST = Regex("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")

    fun liveToken(auth: String): String? = LIVE_TOKEN.find(auth)?.groupValues?.getOrNull(1)

    private fun bareHost(address: String): String =
        when {
            address.startsWith("http://", true) -> address.removePrefix("http://")
            address.startsWith("https://", true) -> address.removePrefix("https://")
            else -> address
        }.substringBefore('/').substringBefore('?').trim()

    /** Primer CDN `live/cfl` con token y servidor válido, tal como elige el plugin. */
    fun selectLiveCdn(slb: JsonObject): XuperLiveCdn? {
        for (cdn in slb.array("cdn_list")?.objects().orEmpty()) {
            if (cdn.string("tag") != "live") continue
            val auth = cdn.array("url_list")?.objects().orEmpty().firstOrNull { entry ->
                val url = entry.string("url")
                (isCfl(url) || entry.string("sign_type") == "cfl") && liveToken(url) != null
            }?.string("url") ?: continue
            val host = bareHost(cdn.string("main_addr"))
            if (!LIVE_HOST.matches(host)) continue
            return XuperLiveCdn(host, auth)
        }
        return null
    }

    /** `invalidTime` de la señal ya es una duración en segundos, no un instante. */
    fun liveExpiresInSeconds(slb: JsonObject): Int =
        (slb.string("invalidTime").toLongOrNull() ?: 300L).coerceIn(30L, 86400L).toInt()

    private val EXPIRED = Regex("expired=(\\d+)")

    fun expiresInSeconds(auth: String): Int? {
        val value = EXPIRED.find(auth)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        val left = value - System.currentTimeMillis() / 1000L - 300L
        return left.coerceIn(30L, 86400L).toInt()
    }
}
