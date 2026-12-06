package com.example.tvyg.xuperpro

import android.content.Context
import android.util.Log
import com.example.tvyg.xuper.XuperChapter
import com.example.tvyg.xuper.XuperLiveChannel
import com.example.tvyg.xuper.XuperLiveSigner
import com.example.tvyg.xuper.XuperPlayable
import com.example.tvyg.xuper.XuperSearchItem
import com.example.tvyg.xuper.XuperSeries
import com.example.tvyg.xuperpro.XuperProProtocol.array
import com.example.tvyg.xuperpro.XuperProProtocol.obj
import com.example.tvyg.xuperpro.XuperProProtocol.objects
import com.example.tvyg.xuperpro.XuperProProtocol.string
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Cliente nativo de Xuper Pro (xuper-pro-main 1.1.1) para TV en vivo.
 *
 * Es una fuente adicional: no comparte sesión ni preferencias con [XuperPlugin]
 * y deja intacto el Xuper actual. Reproduce el flujo `v3/snToken` → `v8/active`
 * → `getNextColumns` → `v6/getLiveData` y firma los directos con el mismo
 * `sign_o3` que exige el CDN.
 */
class XuperProPlugin(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val rateLock = Mutex()
    private var lastCallMs = 0L

    @Volatile
    private var cachedSession: Session? = null

    @Volatile
    private var cachedLiveChannels: List<XuperLiveChannel>? = null

    @Volatile
    private var liveComplete = false

    private val liveLock = Mutex()
    private val liveEnrichLock = Mutex()
    private var liveColumns: List<LiveCategory> = emptyList()
    private var liveAllColumnId = 0
    private var liveBase: LinkedHashMap<String, XuperLiveChannel>? = null
    private val liveLoadedColumns = mutableSetOf<Int>()
    private val liveSweptGroups = HashMap<String, MutableSet<String>>()

    private val livePlayCache = ConcurrentHashMap<String, CachedPlayable>()

    private data class Session(
        val userId: String,
        val userToken: String,
        val portalCode: String,
        val sn: String
    )

    private data class LiveCategory(val columnId: Int, val rawName: String) {
        val name: String
            get() = if (rawName == ALL_CHANNELS) "Todos" else rawName
    }

    private data class CachedPlayable(val playable: XuperPlayable, val validUntilMs: Long)

    // --------------------------------------------------------------- Directos

    suspend fun liveChannels(force: Boolean = false): List<XuperLiveChannel> {
        cachedLiveChannels?.takeIf { !force && it.isNotEmpty() }?.let { return it }

        if (!force) {
            readPersistedLiveCatalog()?.let { stored ->
                liveBase = LinkedHashMap<String, XuperLiveChannel>().apply {
                    stored.forEach { put(it.code, it) }
                }
                liveColumns = emptyList()
                liveComplete = true
                cachedLiveChannels = stored
                return stored
            }
        }

        return liveLock.withLock {
            cachedLiveChannels?.takeIf { !force && it.isNotEmpty() }?.let { return@withLock it }
            loadLiveBase()
        }
    }

    private suspend fun loadLiveBase(): List<XuperLiveChannel> {
        val portalCode = ensureSession().portalCode.ifBlank { DEFAULT_PORTAL_CODE }
        val answer = call(
            "getNextColumns",
            JsonObject().apply {
                addProperty("columnCode", "${portalCode}_live")
                addProperty("pageNum", 1)
                addProperty("pageSize", CATEGORY_PAGE_SIZE)
                addProperty("version", "")
            }
        )
        val categories = answer.array("recommendList")?.objects().orEmpty().mapNotNull { raw ->
            val columnId = raw.string("columnId").toIntOrNull()?.takeIf { it > 0 }
                ?: return@mapNotNull null
            val name = raw.string("name").trim()
            if (name.isBlank()) null else LiveCategory(columnId, name)
        }
        val all = categories.firstOrNull { it.rawName == ALL_CHANNELS }
            ?: categories.firstOrNull()
            ?: throw XuperProException("no_live_list", "Xuper Pro no publicó la lista de canales")

        val channels = LinkedHashMap<String, XuperLiveChannel>()
        for (raw in liveCategoryChannels(all.columnId)) {
            addLiveRow(channels, raw, category = null)
        }

        readPersistedLiveCatalog(ignoreAge = true)?.forEach { old ->
            val current = channels[old.code] ?: return@forEach
            channels[old.code] = current.copy(groups = (current.groups + old.groups).distinct())
        }

        val hasCategories = categories.any { it.columnId != all.columnId }
        liveColumns = categories
        liveAllColumnId = all.columnId
        liveLoadedColumns.clear()
        liveSweptGroups.clear()
        liveBase = channels
        liveComplete = !hasCategories

        val snapshot = channels.values.toList()
        if (snapshot.isEmpty()) throw XuperProException("no_live_list", "Xuper Pro no devolvió canales en vivo")
        cachedLiveChannels = snapshot
        if (!hasCategories) saveLiveCatalog(snapshot)
        return snapshot
    }

    suspend fun enrichLiveCategories(
        onProgress: suspend (List<XuperLiveChannel>) -> Unit = {}
    ): List<XuperLiveChannel> {
        if (liveComplete) return cachedLiveChannels.orEmpty()
        if (liveBase == null || liveColumns.isEmpty()) liveChannels(force = false)
        val columns = liveColumns
        val channels = liveBase ?: return cachedLiveChannels.orEmpty()

        return liveEnrichLock.withLock {
            if (liveComplete) return@withLock cachedLiveChannels.orEmpty()
            var sinceProgress = 0
            for (category in columns) {
                if (category.columnId == liveAllColumnId) continue
                if (category.columnId in liveLoadedColumns) continue
                val rows = try {
                    liveCategoryChannels(category.columnId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    continue
                }
                liveLoadedColumns.add(category.columnId)
                for (raw in rows) {
                    addLiveRow(channels, raw, category.name)
                    val code = raw.string("channelCode").trim()
                    if (code.isNotBlank()) {
                        liveSweptGroups.getOrPut(code) { mutableSetOf() }.add(category.name)
                    }
                }
                if (++sinceProgress >= PROGRESS_EVERY) {
                    sinceProgress = 0
                    onProgress(channels.values.toList())
                }
            }

            for (code in channels.keys.toList()) {
                val seen = liveSweptGroups[code] ?: continue
                channels[code] = channels.getValue(code).copy(groups = seen.toList())
            }

            val snapshot = channels.values.toList()
            liveComplete = true
            cachedLiveChannels = snapshot
            saveLiveCatalog(snapshot)
            onProgress(snapshot)
            snapshot
        }
    }

    private fun addLiveRow(
        channels: LinkedHashMap<String, XuperLiveChannel>,
        raw: JsonObject,
        category: String?
    ) {
        val code = raw.string("channelCode").trim()
        val title = raw.string("name").trim()
        if (code.isBlank() || title.isBlank()) return
        val current = channels[code]
        val number = listOf("channelNumber", "fixedChannelNumber")
            .map { raw.string(it).toIntOrNull() ?: 0 }
            .firstOrNull { it in 1..9999 } ?: 0
        val logo = raw.string("posterUrl").ifBlank {
            raw.array("posterList")?.objects()?.firstOrNull()
                ?.let { it.string("fileUrl").ifBlank { it.string("url") } }
                .orEmpty()
        }
        val groups = when {
            category.isNullOrBlank() -> current?.groups.orEmpty()
            else -> (current?.groups.orEmpty() + category).distinct()
        }
        channels[code] = XuperLiveChannel(
            code = code,
            title = current?.title?.takeIf { it.isNotBlank() } ?: title,
            number = current?.number?.takeIf { it > 0 } ?: number,
            logo = current?.logo?.takeIf { it.isNotBlank() } ?: logo,
            groups = groups
        )
    }

    private suspend fun liveCategoryChannels(columnId: Int): List<JsonObject> {
        val rows = mutableListOf<JsonObject>()
        for (page in 1..MAX_PAGES) {
            val answer = call(
                "v6/getLiveData",
                JsonObject().apply {
                    addProperty("columnId", columnId)
                    addProperty("pageNum", page)
                    addProperty("pageSize", PAGE_SIZE)
                    addProperty("dataVersion", "")
                    addProperty("expireTimeStr", "")
                }
            )
            val pageRows = answer.array("channelList")?.objects().orEmpty()
            rows += pageRows
            if (pageRows.size < PAGE_SIZE) break
        }
        return rows
    }

    // --------------------------------------------------------------- Resolve (Live)
    suspend fun resolveLive(code: String, force: Boolean = false): XuperPlayable {
        val channelCode = XuperProProtocol.liveCode(XuperProProtocol.wrapLive(code))
            ?: throw XuperProException("bad_live_code", "Código de canal de Xuper Pro no válido")
        val now = System.currentTimeMillis()
        if (!force) {
            livePlayCache[channelCode]?.takeIf { it.validUntilMs > now }?.let { return it.playable }
        }

        val play = call(
            "v4/startPlayLive",
            JsonObject().apply {
                addProperty("channelCode", channelCode)
                addProperty("columnId", 0)
                addProperty("type", "1")
            }
        )
        val signal = XuperProProtocol.selectLiveSignal(play)
            ?: throw XuperProException("no_live_signal", "Xuper Pro no devolvió la señal del canal")
        val slb = call("v15/getSlbInfo", XuperProProtocol.liveSlbBean(channelCode))
        val cdn = XuperProProtocol.selectLiveCdn(slb)
            ?: throw XuperProException("no_live_cdn", "Xuper Pro no expuso un CDN de directo")
        val token = XuperProProtocol.liveToken(cdn.auth)
            ?: throw XuperProException("no_live_token", "El CDN de directo no trae token")
        val moment = System.currentTimeMillis()
        val sign2 = XuperLiveSigner.sign(token, moment)
        val playCode = signal.playCode.ifBlank { channelCode }
        val url = "http://${cdn.host}/live/$playCode.m3u8"
        val headers = mapOf(
            "Content-Auth" to "${cdn.auth}&sign2_method=sign_o3&instance=0" +
                    "&start_moment=$moment&sign2=$sign2",
            "Content-License" to signal.license,
            "User-Agent" to XuperProProtocol.USER_AGENT_CDN,
            "App" to XuperProProtocol.APP_ID,
            "App-Version" to XuperProProtocol.LIVE_APP_VERSION_HEADER,
            "X-Buffer" to XuperProProtocol.LIVE_X_BUFFER
        )
        val playable = XuperPlayable(url, headers, XuperProProtocol.liveExpiresInSeconds(slb))
        val safeSeconds = playable.expiresInSeconds?.toLong()?.coerceAtMost(CACHE_MAX_SECONDS)
            ?: CACHE_MAX_SECONDS
        livePlayCache[channelCode] = CachedPlayable(
            playable,
            moment + safeSeconds * 1000L - CACHE_MARGIN_MS
        )
        return playable
    }

    // --------------------------------------------------------------- VOD
    private val chapterCache = java.util.concurrent.ConcurrentHashMap<String, List<XuperChapter>>()

    suspend fun findMovie(name: String, originalName: String, year: Int): XuperSearchItem? =
        findBest(listOf(name, originalName).filter { it.isNotBlank() }, year, wantSeries = false)

    suspend fun findSeriesSeasons(name: String, originalName: String, year: Int): List<XuperSeries> {
        val queries = listOf(name, originalName).filter { it.isNotBlank() }.distinct().take(2)
        if (queries.isEmpty()) return emptyList()
        val items = try { search(queries.first()) } catch (_: Exception) { return emptyList() }
        val series = items.filter { it.kind == "series" }
        val best = series.sortedByDescending { scoreItem(it, queries.first(), year, true) }.firstOrNull()
            ?: return emptyList()
        val chaptersList = try { chapters(best.ref) } catch (_: Exception) { emptyList() }
        if (chaptersList.isEmpty()) return emptyList()
        val seasonNo = parseSeasonNumber(best.title)
        return listOf(XuperSeries(best.ref, best.title, chaptersList, seasonNo))
    }

    private fun scoreItem(item: XuperSearchItem, query: String, year: Int, wantSeries: Boolean): Int {
        var score = 0
        if ((item.kind == "series") == wantSeries) score += 10
        val qn = query.lowercase().trim()
        val tn = item.title.lowercase().trim()
        if (tn == qn) score += 40 else if (tn.contains(qn)) score += 20
        if (year > 0 && item.year == year.toString()) score += 15
        return score
    }

    private suspend fun findBest(queries: List<String>, year: Int, wantSeries: Boolean): XuperSearchItem? {
        val q = queries.firstOrNull { it.isNotBlank() } ?: return null
        val items = try { search(q) } catch (_: Exception) { return null }
        return items.map { it to scoreItem(it, q, year, wantSeries) }
            .filter { it.second >= 20 }
            .maxByOrNull { it.second }?.first
    }

    private suspend fun search(query: String): List<XuperSearchItem> {
        val answer = call("v3/searchByName", JsonObject().apply {
            addProperty("value", query)
            addProperty("type", "0")
            addProperty("columnId", "")
            addProperty("filter", "")
            addProperty("pageNum", 1)
            addProperty("pageSize", 20)
        })
        val raw = mutableListOf<JsonObject>()
        for (group in answer.array("searchItemList")?.objects().orEmpty()) {
            raw.addAll(group.array("itemList")?.objects().orEmpty())
        }
        if (raw.isEmpty()) raw.addAll(answer.array("assetList")?.objects().orEmpty())
        return raw.mapNotNull { item ->
            val id = item.string("contentId").trim()
            if (id.isBlank()) return@mapNotNull null
            val title = listOf("name", "viewPoint", "alias").map { item.string(it) }.firstOrNull { it.isNotBlank() } ?: id
            val programType = item.string("programType").ifBlank { "movie" }
            val kind = if (programType in setOf("teleplay", "series", "variety")) "series" else "movie"
            val year = item.string("releaseTime").take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
            val episodes = item.string("volumnCount").toIntOrNull() ?: item.string("updateCount").toIntOrNull() ?: 0
            XuperSearchItem(id, title, kind, year, episodes, XuperProProtocol.encodeRef(id, programType))
        }
    }

    suspend fun chapters(ref: String): List<XuperChapter> {
        val parsed = XuperProProtocol.decodeRef(ref) ?: throw XuperProException("bad_ref", "Referencia inválida")
        val key = XuperProProtocol.encodeRef(parsed.contentId, parsed.programType)
        chapterCache[key]?.let { return it }
        val answer = call("v4/getItemData", JsonObject().apply {
            addProperty("contentId", parsed.contentId)
            addProperty("type", "0")
            addProperty("sortType", "0")
            addProperty("language", "en")
            addProperty("macAddr", XuperProProtocol.FIXED_MAC)
        })
        val data = answer.obj("assetData") ?: return emptyList()
        val list = data.array("simpleProgramList")?.objects().orEmpty().mapNotNull { raw ->
            val number = raw.string("seriesNumber").toIntOrNull() ?: return@mapNotNull null
            XuperChapter(number, raw.string("contentId"), raw.string("name"), raw.string("duration"))
        }.filter { it.contentId.isNotBlank() }
        if (list.isNotEmpty()) chapterCache[key] = list
        return list
    }

    suspend fun resolve(ref: String): XuperPlayable {
        val parsed = XuperProProtocol.decodeRef(ref) ?: throw XuperProException("bad_ref", "Referencia inválida")
        val chapterList = if (parsed.isSeries) chapters(ref) else emptyList()
        val chapter = if (parsed.isSeries) chapterList.firstOrNull { it.number == parsed.episode } ?: chapterList.firstOrNull() else null
        val contentId = chapter?.contentId?.takeIf { it.isNotBlank() } ?: parsed.contentId
        val seriesContentId = if (chapter != null) parsed.contentId else ""
        val play = call("v10/startPlayVOD", JsonObject().apply {
            addProperty("contentId", contentId)
            addProperty("seriesContentId", seriesContentId)
            addProperty("startTime", 0)
            addProperty("type", "1")
            addProperty("columnId", 0)
            addProperty("authType", "")
        })
        try {
            Log.d("TvygXuperPro", "resolve ref=$ref parsed=$parsed contentId=$contentId seriesContentId=$seriesContentId playKeys=${play.keySet()}")
            val episodes = play.array("episodeList")
            Log.d("TvygXuperPro", "episodeList size=${episodes?.size() ?: 0}")
            val episode = XuperProProtocol.selectPlaybackEpisode(play, parsed.episode.takeIf { it > 0 })
                ?: throw XuperProException("no_media", "Sin episodio en respuesta")
            Log.d("TvygXuperPro", "episode keys=${episode.keySet()} mediaListSize=${episode.array("mediaList")?.size() ?: 0}")
            val tracks = XuperProProtocol.selectVodTracks(episode)
            if (tracks.isEmpty()) {
                Log.w("TvygXuperPro", "no tracks. episode dump=${episode.toString().take(1200)}")
                throw XuperProException("no_media", "Sin tracks reproducibles")
            }
            val slb = call("v15/getSlbInfo", XuperProProtocol.slbBeanVod())
            val cdn = XuperProProtocol.selectVodCdn(slb) ?: throw XuperProException("no_cdn", "Sin CDN VOD")
            val track = tracks.first()
            val ext = if (track.videoFormat.equals("ts", true)) "ts" else "mp4"
            val url = "${cdn.base}/vod/${track.contentId}_media.$ext"
            val headers = mapOf(
                "Content-Auth" to cdn.auth,
                "Content-License" to track.license,
                "User-Agent" to XuperProProtocol.USER_AGENT_CDN,
                "App" to XuperProProtocol.APP_ID,
                "App-Version" to XuperProProtocol.APK_VERSION
            )
            return XuperPlayable(url, headers, XuperProProtocol.vodExpiresInSeconds(cdn.auth))
        } catch (e: XuperProException) {
            throw e
        }
    }

    private fun parseSeasonNumber(title: String): Int? {
        val t = title.uppercase()
        Regex("T(\\d{1,2})").find(t)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        Regex("TEMPORADA\\s*(\\d{1,2})").find(t)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return null
    }

    // --------------------------------------------------------------- Sesión

    private suspend fun ensureSession(allowRenew: Boolean = true): Session {
        cachedSession?.let { return it }
        val saved = Session(
            prefs.getString(KEY_USER_ID, "").orEmpty(),
            prefs.getString(KEY_USER_TOKEN, "").orEmpty(),
            prefs.getString(KEY_PORTAL_CODE, "").orEmpty(),
            prefs.getString(KEY_SN, "").orEmpty()
        )
        if (saved.userId.isNotBlank() && saved.userToken.isNotBlank() && saved.sn.isNotBlank()) {
            cachedSession = saved
            return saved
        }

        try {
            if (saved.sn.isNotBlank()) {
                val answer = rawCall(
                    "v8/active",
                    XuperProProtocol.activeBean(""),
                    Session("", "", "", saved.sn),
                    authenticated = false
                )
                val userId = answer.string("userId")
                val userToken = answer.string("userToken")
                if (userId.isNotBlank() && userToken.isNotBlank()) {
                    val session = Session(userId, userToken, portalCodeOf(answer), saved.sn)
                    saveSession(session)
                    return session
                }
                clearCredentials()
            }

            val device = loadDevice() ?: XuperProProtocol.buildFingerprint().also { saveDevice(it) }
            val tokenAnswer = rawCall(
                "v3/snToken",
                device,
                Session("", "", "", ""),
                authenticated = false
            )
            val snToken = tokenAnswer.string("snToken")
            if (snToken.isBlank()) throw XuperProException("snToken_failed", "Xuper Pro no devolvió identidad")
            val sn = (tokenAnswer.string("sn").takeIf { it.isNotBlank() }
                ?: XuperProProtocol.md5(snToken + XuperProProtocol.SNTOKEN_SALT)).lowercase()
            prefs.edit().putString(KEY_SN, sn).apply()

            val active = rawCall(
                "v8/active",
                XuperProProtocol.activeBean(snToken),
                Session("", "", "", sn),
                authenticated = false
            )
            val userId = active.string("userId")
            val userToken = active.string("userToken")
            if (userId.isBlank() || userToken.isBlank()) {
                throw XuperProException("active_failed", "Xuper Pro no activó la sesión")
            }
            val session = Session(userId, userToken, portalCodeOf(active), sn)
            saveSession(session)
            return session
        } catch (e: XuperProException) {
            if (e.code == XuperProProtocol.PORTAL_VERSION_DISABLED && allowRenew) {
                Log.w("TvygXuperPro", "portal200001 en activación: regenerando identidad y reintentando")
                prefs.edit()
                    .remove(KEY_DEVICE)
                    .remove(KEY_SN)
                    .remove(KEY_USER_ID)
                    .remove(KEY_USER_TOKEN)
                    .remove(KEY_PORTAL_CODE)
                    .apply()
                cachedSession = null
                return ensureSession(allowRenew = false)
            }
            throw e
        }
    }

    private fun portalCodeOf(answer: JsonObject): String =
        answer.array("portalCodeList")?.objects()?.firstOrNull()
            ?.string("portalCode")?.trim().orEmpty()
            .ifBlank { answer.string("portalCode").trim() }

    private fun loadDevice(): JsonObject? {
        val raw = prefs.getString(KEY_DEVICE, "").orEmpty()
        if (raw.isBlank()) return null
        return runCatching { JsonParser().parse(raw).asJsonObject }.getOrNull()
    }

    private fun saveDevice(device: JsonObject) {
        prefs.edit().putString(KEY_DEVICE, device.toString()).apply()
    }

    private fun saveSession(session: Session) {
        prefs.edit()
            .putString(KEY_USER_ID, session.userId)
            .putString(KEY_USER_TOKEN, session.userToken)
            .putString(KEY_PORTAL_CODE, session.portalCode)
            .putString(KEY_SN, session.sn)
            .apply()
        cachedSession = session
    }

    private fun clearCredentials() {
        prefs.edit()
            .remove(KEY_USER_ID)
            .remove(KEY_USER_TOKEN)
            .remove(KEY_PORTAL_CODE)
            .remove(KEY_SN)
            .apply()
        cachedSession = null
    }

    // --------------------------------------------------------------- Llamadas

    private suspend fun call(path: String, bean: JsonObject, authenticated: Boolean = true): JsonObject {
        var last: XuperProException? = null
        for (attempt in 0..1) {
            try {
                val session = ensureSession()
                return rawCall(path, bean, session, authenticated)
            } catch (e: XuperProException) {
                last = e
                Log.w("TvygXuperPro", "llamada $path falló intento=$attempt autenticada=$authenticated code=${e.code} msg=${e.message}")
                if (e.code == XuperProProtocol.PORTAL_VERSION_DISABLED) {
                    if (attempt == 1) throw e
                    prefs.edit()
                        .remove(KEY_DEVICE)
                        .remove(KEY_SN)
                        .remove(KEY_USER_ID)
                        .remove(KEY_USER_TOKEN)
                        .remove(KEY_PORTAL_CODE)
                        .apply()
                    cachedSession = null
                    continue
                }
                if (e.code !in XuperProProtocol.DEAD_SESSION_CODES || attempt == 1) throw e
                clearCredentials()
            }
        }
        throw last ?: XuperProException("unknown", "Xuper Pro no respondió")
    }

    private suspend fun rawCall(
        path: String,
        bean: JsonObject,
        session: Session,
        authenticated: Boolean
    ): JsonObject {
        val body = if (authenticated) {
            XuperProProtocol.buildBodyWithPortal(
                bean,
                session.userId,
                session.userToken,
                session.portalCode,
                session.sn
            )
        } else {
            XuperProProtocol.buildBody(bean, "", "", session.sn, authenticated = false)
        }
        val wire = XuperProProtocol.encryptBody(body)
        val response = rateLock.withLock {
            val wait = XuperProProtocol.MIN_CALL_SPACING_MS - (System.currentTimeMillis() - lastCallMs)
            if (wait > 0) delay(wait)
            lastCallMs = System.currentTimeMillis()
            post(path, wire)
        }
        return XuperProProtocol.parseEnvelope(response, path)
    }

    private fun post(path: String, wire: String): String {
        val requestHeaders = XuperProProtocol.requestHeaders()
        val headers = Headers.Builder()
            .add("apk", XuperProProtocol.APP_ID)
            .add("apkVer", XuperProProtocol.APK_VER_HEADER)
            .add("spkgVer", XuperProProtocol.SPKG_VER)
            .add("User-Agent", XuperProProtocol.USER_AGENT)
            .add("Content-Type", "application/json;charset=utf-8")
            .add("X-Request-Trace", requestHeaders.getValue("X-Request-Trace"))
            .add("X-Client-Meta", requestHeaders.getValue("X-Client-Meta"))
            .build()
        val requestBody = RequestBody.create(MEDIA_TYPE, wire)
        var lastError: IOException? = null
        for (host in arrayOf(XuperProProtocol.HOST_PRIMARY, XuperProProtocol.HOST_FALLBACK)) {
            try {
                val request = Request.Builder()
                    .url("https://$host/api/portalCore/$path")
                    .headers(headers)
                    .post(requestBody)
                    .build()
                client.newCall(request).execute().use { response ->
                    val text = response.body()?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Xuper Pro HTTP ${response.code()}")
                    return text
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Xuper Pro no respondió")
    }

    // ------------------------------------------------------- Caché de directos

    private fun readPersistedLiveCatalog(ignoreAge: Boolean = false): List<XuperLiveChannel>? {
        val raw = prefs.getString(KEY_LIVE_CATALOG, null) ?: return null
        return try {
            val root = JSONObject(raw)
            if (!ignoreAge && System.currentTimeMillis() - root.optLong("savedAtMs") > CATALOG_TTL_MS) return null
            val array = root.optJSONArray("channels") ?: return null
            (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val code = row.optString("code").trim()
                val title = row.optString("title").trim()
                if (code.isBlank() || title.isBlank()) return@mapNotNull null
                val groups = row.optJSONArray("groups")?.let { stored ->
                    (0 until stored.length()).map { stored.optString(it).trim() }.filter(String::isNotBlank)
                }.orEmpty()
                XuperLiveChannel(
                    code = code,
                    title = title,
                    number = row.optInt("number").coerceAtLeast(0),
                    logo = row.optString("logo"),
                    groups = groups.distinct()
                )
            }.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    private fun saveLiveCatalog(channels: List<XuperLiveChannel>) {
        try {
            val array = JSONArray()
            channels.forEach { channel ->
                array.put(JSONObject().apply {
                    put("code", channel.code)
                    put("title", channel.title)
                    put("number", channel.number)
                    put("logo", channel.logo)
                    put("groups", JSONArray(channel.groups))
                })
            }
            val root = JSONObject().apply {
                put("savedAtMs", System.currentTimeMillis())
                put("channels", array)
            }
            prefs.edit().putString(KEY_LIVE_CATALOG, root.toString()).apply()
        } catch (e: Exception) {
            // La próxima apertura repetirá la carga.
        }
    }

    companion object {
        private const val PREFS_NAME = "xuper_pro_plugin_v1"
        private const val KEY_DEVICE = "device"
        private const val KEY_SN = "sn"
        private const val KEY_USER_ID = "userId"
        private const val KEY_USER_TOKEN = "userToken"
        private const val KEY_PORTAL_CODE = "portalCode"
        private const val KEY_LIVE_CATALOG = "live_catalog_v1"

        private const val ALL_CHANNELS = "ChannelList"
        private const val DEFAULT_PORTAL_CODE = "masnew"
        private const val CATEGORY_PAGE_SIZE = 200
        private const val PAGE_SIZE = 500
        private const val MAX_PAGES = 10
        private const val PROGRESS_EVERY = 4
        private const val CACHE_MAX_SECONDS = 300L
        private const val CACHE_MARGIN_MS = 30_000L
        private val CATALOG_TTL_MS = TimeUnit.HOURS.toMillis(12)
        private val MEDIA_TYPE = MediaType.parse("application/json;charset=utf-8")
    }
}
