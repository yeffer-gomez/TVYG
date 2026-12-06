package com.example.tvyg.xuperpro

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
 * Protocolo Xuper Pro (xuper-pro-main): hosts/versiones/crypto alineados con el plugin 1.1.1.
 */
internal object XuperProProtocol {
    const val HOST_PRIMARY = "fuxok.nguvmqhpk.com"
    const val HOST_FALLBACK = "mptec.dhkrxuzcy.com"
    const val APP_ID = "com.android.msandroid"
    const val APK_VERSION = "49920"
    const val APK_VER_HEADER = "49920"
    const val SPKG_VER = "2025-08-07 05:40:11_36_16_"
    const val USER_AGENT = "okhttp/3.12.12"
    const val USER_AGENT_CDN = "Ranger/4.9.4-17294ac0"
    const val FIXED_MAC = "02:00:00:00:00:00"
    const val SNTOKEN_SALT = "ntFT65w6itH!lHCPw7D=@qnsFC5adD28"
    // magisKey real del plugin 1.1.1, recuperado del secreto sellado del manifiesto.
    const val MAGIS_KEY_HEX = "db5ddfdb869cff5e1beffe1cd37fdadb4f7fdfcdde69dd5b"
    const val CLIENT_META_CIPHERTEXT = "p1dfai0pRX+vtZos8omatm5pbt9aDCA47wvSGInW+lEfTemVH4UvXg=="

    const val LIVE_ROOT_SUFFIX = "live"
    const val LIVE_URL_PREFIX = "xupro_live:"
    const val VOD_URL_PREFIX = "xupro:"
    const val LIVE_APP_VERSION_HEADER = "49920"
    const val LIVE_X_BUFFER = "0"
    const val MIN_CALL_SPACING_MS = 400L
    val DEAD_SESSION_CODES = setOf("aaa100027", "aaa100028")
    const val PORTAL_VERSION_DISABLED = "portal200001"

    private val secureRandom = SecureRandom()
    private val desKey by lazy { SecretKeySpec(hexToBytes(MAGIS_KEY_HEX), "DESede") }

    /** Semilla de `X-Client-Meta`, cifrada con la misma clave que el cuerpo. */
    private val clientSeed by lazy {
        try {
            val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, desKey)
            String(cipher.doFinal(base64Decode(CLIENT_META_CIPHERTEXT)), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }

    private val LIVE_CODE = Regex("[A-Za-z0-9._~-]{1,2000}")
    private val ID_CODE = Regex("[A-Za-z0-9._~-]{1,2000}")

    /**
     * Cabeceras por petición que exige xuper-pro-main: un trace UUID v4 y un
     * MD5 de `trace + semilla`. Sin ellas el portal puede rechazar la llamada.
     */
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

    fun wrapLive(code: String): String = LIVE_URL_PREFIX + code

    fun liveCode(url: String): String? =
        url.takeIf { it.startsWith(LIVE_URL_PREFIX) }
            ?.removePrefix(LIVE_URL_PREFIX)
            ?.takeIf { LIVE_CODE.matches(it) }

    // VOD/series refs (simple: wrap contentId + type + episode encoded like Xuper)
    const val REF_PREFIX = "xupro1:"
    fun wrapVod(ref: String): String = VOD_URL_PREFIX + ref
    fun unwrapVod(url: String): String? =
        url.takeIf { it.startsWith(VOD_URL_PREFIX) }?.removePrefix(VOD_URL_PREFIX)
    fun encodeRef(contentId: String, programType: String = "movie", episode: Int = 0): String =
        "$REF_PREFIX${programType.ifBlank { "movie" }}:$episode:$contentId"
    data class XuperRef(val contentId: String, val programType: String, val episode: Int) {
        val isSeries: Boolean get() = programType in setOf("teleplay", "series", "variety")
    }
    fun decodeRef(ref: String): XuperRef? {
        if (!ref.startsWith(REF_PREFIX)) return null
        val parts = ref.removePrefix(REF_PREFIX).split(":", limit = 3)
        if (parts.size < 3 || parts[2].isBlank()) return null
        val ptype = parts[0].ifBlank { "movie" }
        val ep = parts[1].toIntOrNull() ?: 0
        val cid = parts[2]
        return XuperRef(cid, ptype, ep)
    }
    fun withEpisode(ref: String, episode: Int): String? =
        decodeRef(ref)?.let { encodeRef(it.contentId, it.programType, episode) }

    // ---------------- crypto
    fun hexToBytes(value: String): ByteArray {
        val clean = value.trim()
        require(clean.length % 2 == 0) { "hex impar" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    fun encryptBody(body: JsonObject): String {
        val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, desKey)
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val padded = cipher.doFinal(bytes)
        val base64 = ByteString.of(*padded).base64()
        return bytesToHex(base64.toByteArray(Charsets.US_ASCII))
    }

    fun decryptBlob(wireHex: String): String {
        val base64 = String(hexToBytes(wireHex), Charsets.US_ASCII)
        val raw = base64Decode(base64)
        val cipher = Cipher.getInstance("DESede/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, desKey)
        return String(cipher.doFinal(raw), Charsets.UTF_8)
    }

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

    // body helpers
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

    fun buildBody(bean: JsonObject, userId: String, userToken: String, sn: String, authenticated: Boolean): JsonObject {
        val body = JsonObject()
        if (authenticated) {
            body.addProperty("portalCode", "") // filled by caller context if needed? plugin uses v8/login differently; for normal calls we need portalCode from session
            body.addProperty("userId", userId)
            body.addProperty("userToken", userToken)
        }
        for ((key, value) in bean.entrySet()) body.add(key, value)
        addDeviceFields(body, sn)
        return body
    }

    fun buildBodyWithPortal(bean: JsonObject, userId: String, userToken: String, portalCode: String, sn: String): JsonObject {
        val body = JsonObject()
        body.addProperty("portalCode", portalCode)
        body.addProperty("userId", userId)
        body.addProperty("userToken", userToken)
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

    fun parseEnvelope(text: String, path: String = ""): JsonObject {
        val outer = JsonParser().parse(text).asJsonObject
        val code = outer.string("returnCode")
        if (code.isNotBlank() && code != "0") {
            val message = outer.string("msg").ifBlank { outer.string("message") }
            Log.w("TvygXuperPro", "portal error path=$path returnCode=$code msg=$message raw=${text.take(600)}")
            throw XuperProException(code, message.ifBlank { "XuperPro devolvió $code" })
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
    fun JsonObject.array(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray
    fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject
    fun JsonArray.objects(): List<JsonObject> =
        mapNotNull { element: JsonElement? -> element?.takeIf { it.isJsonObject }?.asJsonObject }

    // live slb helpers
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

    private val LIVE_TOKEN = Regex("token=([0-9A-Fa-f]{32})")
    private val LIVE_HOST = Regex("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")

    fun liveToken(auth: String): String? = LIVE_TOKEN.find(auth)?.groupValues?.getOrNull(1)

    private fun bareHost(address: String): String =
        when {
            address.startsWith("http://", true) -> address.removePrefix("http://")
            address.startsWith("https://", true) -> address.removePrefix("https://")
            else -> address
        }.substringBefore('/').substringBefore('?').trim()

    private fun isCflUrl(url: String): Boolean {
        val query = url.substringAfterLast('?', url)
        return query.split('&').any { it.trim() == "sign_type=cfl" }
    }

    fun selectLiveCdn(slb: JsonObject): XuperProLiveCdn? {
        for (cdn in slb.array("cdn_list")?.objects().orEmpty()) {
            if (cdn.string("tag") != "live") continue
            val auth = cdn.array("url_list")?.objects().orEmpty().firstOrNull { entry ->
                val url = entry.string("url")
                (isCflUrl(url) || entry.string("sign_type") == "cfl") && liveToken(url) != null
            }?.string("url") ?: continue
            val host = bareHost(cdn.string("main_addr"))
            if (!LIVE_HOST.matches(host)) continue
            return XuperProLiveCdn(host, auth)
        }
        return null
    }

    fun liveExpiresInSeconds(slb: JsonObject): Int =
        (slb.string("invalidTime").toLongOrNull() ?: 300L).coerceIn(30L, 86400L).toInt()

    fun selectLiveSignal(play: JsonObject): XuperProLiveSignal? {
        var firstLicense = ""
        for (row in play.array("liveAddressList")?.objects().orEmpty()) {
            val license = row.string("license")
            val playCode = row.string("playCode")
            if (firstLicense.isBlank() && license.isNotBlank()) firstLicense = license
            if (playCode.isNotBlank() && license.isNotBlank()) {
                return XuperProLiveSignal(playCode, license)
            }
        }
        return XuperProLiveSignal("", firstLicense).takeIf { it.license.isNotBlank() }
    }

    // ---- VOD helpers (similar to XuperProtocol but for Pro flows) ----
    fun slbBeanVod(): JsonObject = JsonObject().apply {
        addProperty("hasPay", "0")
        addProperty("userIdentity", "1")
        addProperty("type", "merge")
        addProperty("appVer", APK_VERSION)
        addProperty("lang", "es")
        addProperty("encMediaSupported", 1)
        add("liveCodeList", JsonArray()) // empty for vod
        addProperty("appParams", "")
        addProperty("reserve1", FIXED_MAC)
        addProperty("pipFlag", "0")
    }

    private val EXPIRED = Regex("expired=(\\d+)")
    fun vodExpiresInSeconds(auth: String): Int? {
        val value = EXPIRED.find(auth)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        val left = value - System.currentTimeMillis() / 1000L - 300L
        return left.coerceIn(30L, 86400L).toInt()
    }

    private fun withScheme(address: String): String {
        val clean = address.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        return when {
            clean.startsWith("http://", true) || clean.startsWith("https://", true) -> clean
            else -> "https://$clean"
        }
    }

    fun selectVodCdn(slb: JsonObject): XuperProVodCdn? {
        for (cdn in slb.array("cdn_list")?.objects().orEmpty()) {
            if (cdn.string("tag") != "vod") continue
            val cfl = cdn.array("url_list")?.objects().orEmpty().firstOrNull { entry ->
                val url = entry.string("url")
                (isCflUrl(url) || entry.string("sign_type") == "cfl") && entry.string("tag") == "free"
            } ?: continue
            val base = withScheme(cdn.string("main_addr")).ifBlank { withScheme(cdn.string("spared_addr")) }
            if (base.isBlank()) continue
            return XuperProVodCdn(base, cfl.string("url"))
        }
        return null
    }

    data class XuperProVodTrack(val contentId: String, val videoFormat: String, val duration: String, val license: String)

    fun selectVodTracks(episode: JsonObject): List<XuperProVodTrack> {
        fun parseMediaList(list: com.google.gson.JsonArray?): List<XuperProVodTrack> {
            return list?.objects().orEmpty().mapNotNull { media ->
                val cid = media.string("contentId")
                if (cid.isBlank()) return@mapNotNull null
                val license = media.array("licenseList")?.objects()?.firstOrNull()?.string("license").orEmpty()
                    .ifBlank { media.string("license") }
                    .ifBlank { media.string("mediaLicense") }
                if (license.isBlank()) return@mapNotNull null
                val fmt = media.string("videoFormat").ifBlank { media.string("format") }
                val dur = media.string("duration")
                XuperProVodTrack(cid, fmt, dur, license)
            }
        }

        val direct = parseMediaList(episode.array("mediaList"))
        if (direct.isNotEmpty()) return direct.sortedBy { if (it.videoFormat.equals("mp4", true)) 0 else 1 }

        // Formato observado en algunos ports: totalMovieList[].movieList[]
        val movies = mutableListOf<XuperProVodTrack>()
        for (tm in episode.array("totalMovieList")?.objects().orEmpty()) {
            movies += parseMediaList(tm.array("movieList"))
        }
        return movies.sortedBy { if (it.videoFormat.equals("mp4", true)) 0 else 1 }
    }

    fun selectPlaybackEpisode(play: JsonObject, chapterNumber: Int?): JsonObject? {
        val rows = play.array("episodeList")?.objects().orEmpty()
        if (rows.isNotEmpty()) {
            if (chapterNumber != null && chapterNumber > 0) {
                rows.firstOrNull { it.string("seriesNumber").toIntOrNull() == chapterNumber }?.let { return it }
            }
            return rows.firstOrNull()
        }
        // Algunas respuestas pueden traer el episodio directamente en el root
        if (play.has("mediaList") && play.get("mediaList").isJsonArray) return play
        return null
    }
}

data class XuperProLiveCdn(val host: String, val auth: String)
data class XuperProLiveSignal(val playCode: String, val license: String)
data class XuperProVodCdn(val base: String, val auth: String)
data class XuperProException(val code: String, override val message: String) : Exception(message)