package com.example.tvyg.xuper

import android.content.Context
import android.util.Log
import com.example.tvyg.xuper.XuperProtocol.array
import com.example.tvyg.xuper.XuperProtocol.obj
import com.example.tvyg.xuper.XuperProtocol.objects
import com.example.tvyg.xuper.XuperProtocol.string
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Cliente nativo de XuperPlugin. Réplica de las partes que usa la app de
 * referencia (sesión de invitado, búsqueda, capítulos y `resolve`), sin motor JS:
 * el plugin está fijado a XuperPlugin 2.7.4 y su secreto ya está resuelto.
 *
 * Las llamadas son suspendidas y blockantes: los callers las ejecutan en
 * `Dispatchers.IO`. No expone ninguna interfaz de plugin genérico.
 */
class XuperPlugin(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** El plugin serializa las llamadas al portal con al menos 400 ms entre ellas. */
    private val rateLock = Mutex()
    private var lastCallMs = 0L

    /** Las credenciales guardadas sirven hasta que el portal diga lo contrario. */
    @Volatile
    private var cachedSession: Session? = null

    /** Capítulos ya consultados: `findSeries` los reutiliza al resolver un capítulo. */
    private val chapterCache = ConcurrentHashMap<String, List<XuperChapter>>()

    /** Catálogo de directos: cambia poco y se reutiliza al volver a entrar en TV. */
    @Volatile
    private var cachedLiveChannels: List<XuperLiveChannel>? = null

    /** false mientras queden columnas de TV por recorrer para completar categorías. */
    @Volatile
    private var liveComplete = false

    private val liveLock = Mutex()
    private val liveEnrichLock = Mutex()
    private var liveColumns: List<LiveCategory> = emptyList()
    private var liveAllColumnId = 0
    private var liveBase: LinkedHashMap<String, XuperLiveChannel>? = null
    private val liveLoadedColumns = mutableSetOf<Int>()

    /**
     * Categorías confirmadas por el barrido de esta sesión, por código de canal.
     * Se mantiene entre reanudaciones para poder descartar las sembradas desde
     * una caché caducada sin perder las columnas ya leídas si hubo cancelación.
     */
    private val liveSweptGroups = HashMap<String, MutableSet<String>>()

    /** Emisiones ya firmadas. El `sign2` caduca, así que se guarda su validez. */
    private val livePlayCache = ConcurrentHashMap<String, CachedPlayable>()

    private data class Session(val userId: String, val userToken: String, val sn: String)

    private data class CachedPlayable(val playable: XuperPlayable, val validUntilMs: Long)

    // ------------------------------------------------------------------ API

    /** Busca una película por título (y título original) y devuelve la mejor coincidencia. */
    suspend fun findMovie(name: String, originalName: String, year: Int): XuperSearchItem? =
        findBest(listOf(name, originalName), year, wantSeries = false)

    /** Capítulos de una serie Xuper (`v4/getItemData`). */
    suspend fun chapters(ref: String): List<XuperChapter> {
        val parsed = XuperProtocol.decodeRef(ref)
            ?: throw XuperException("bad_ref", "Referencia de Xuper no válida")
        // La clave ignora el capítulo: todos los refs de una serie comparten lista.
        val key = XuperProtocol.encodeRef(parsed.contentId, parsed.programType)
        chapterCache[key]?.let { return it }
        val answer = call(
            "v4/getItemData",
            JsonObject().apply {
                addProperty("contentId", parsed.contentId)
                addProperty("type", "0")
                addProperty("sortType", "0")
                addProperty("language", "en")
                addProperty("macAddr", XuperProtocol.FIXED_MAC)
            }
        )
        val data = answer.obj("assetData") ?: return emptyList()
        val list = data.array("simpleProgramList")?.objects().orEmpty().mapNotNull { raw ->
            val number = raw.string("seriesNumber").toIntOrNull() ?: return@mapNotNull null
            XuperChapter(
                number = number,
                contentId = raw.string("contentId"),
                name = raw.string("name"),
                duration = raw.string("duration")
            )
        }.filter { it.contentId.isNotBlank() }
        if (list.isNotEmpty()) chapterCache[key] = list
        return list
    }

    /**
     * Resuelve una referencia a una URL directa del CDN con las cabeceras que
     * exige: `v10/startPlayVOD` elige el track, `v15/getSlbInfo` da el token.
     */
    suspend fun resolve(ref: String): XuperPlayable {
        val parsed = XuperProtocol.decodeRef(ref)
            ?: throw XuperException("bad_ref", "Referencia de Xuper no válida")

        val chapter = if (parsed.isSeries) {
            XuperProtocol.findChapter(chapters(ref), parsed.episode)
        } else {
            null
        }
        val contentId = chapter?.contentId?.takeIf { it.isNotBlank() } ?: parsed.contentId
        val seriesContentId = if (chapter != null) parsed.contentId else ""

        val play = call(
            "v10/startPlayVOD",
            JsonObject().apply {
                addProperty("contentId", contentId)
                addProperty("seriesContentId", seriesContentId)
                addProperty("startTime", 0)
                addProperty("type", "1")
                addProperty("columnId", 0)
                addProperty("authType", "")
            }
        )
        val rows = play.array("episodeList")?.objects().orEmpty()
        val episode = XuperProtocol.selectPlaybackEpisode(rows, chapter)
        val track = XuperProtocol.rankedMedia(episode).firstOrNull()
            ?: throw XuperException("no_media", "Xuper no devolvió media reproducible")
        val license = XuperProtocol.licenseOf(track)
        if (license.isBlank()) {
            throw XuperException("no_license", "Xuper no devolvió licencia para este vídeo")
        }

        val slb = call("v15/getSlbInfo", XuperProtocol.slbBean())
        val cdn = XuperProtocol.selectCdn(slb)
            ?: throw XuperException("no_cdn", "Xuper no expuso un CDN libre")
        val extension = if (track.string("videoFormat").equals("ts", ignoreCase = true)) "ts" else "mp4"
        val url = "${cdn.base}/vod/${track.string("contentId")}_media.$extension"
        val headers = mapOf(
            "Content-Auth" to cdn.auth,
            "Content-License" to license,
            "User-Agent" to XuperProtocol.USER_AGENT_CDN,
            "App" to XuperProtocol.APP_ID,
            "App-Version" to XuperProtocol.APK_VERSION
        )
        return XuperPlayable(url, headers, XuperProtocol.expiresInSeconds(cdn.auth))
    }

    // --------------------------------------------------------------- Directos

    /**
     * Catálogo de TV en vivo. La primera lectura del portal trae la lista
     * completa (`ChannelList`) y ya deja canales pintables; las categorías de
     * cada canal llegan después con [enrichLiveCategories], porque recorrer las
     * 37 columnas añade medio minuto al arranque. El resultado se guarda 12 h
     * en preferencias para que las siguientes aperturas sean instantáneas.
     */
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

    /** Lee `ChannelList` (rápido) y deja preparado el barrido de categorías. */
    private suspend fun loadLiveBase(): List<XuperLiveChannel> {
        val answer = call(
            "getNextColumns",
            JsonObject().apply {
                addProperty("columnCode", XuperProtocol.LIVE_ROOT)
                addProperty("pageNum", 1)
                addProperty("pageSize", LIVE_CATEGORY_PAGE_SIZE)
                addProperty("version", "")
            }
        )
        val categories = answer.array("recommendList")?.objects().orEmpty().mapNotNull { raw ->
            val columnId = raw.string("columnId").toIntOrNull()?.takeIf { it > 0 }
                ?: return@mapNotNull null
            val name = raw.string("name").trim()
            if (name.isBlank()) null else LiveCategory(columnId, name)
        }
        val all = categories.firstOrNull { it.name == LIVE_ALL_CHANNELS }
            ?: throw XuperException("no_live_list", "Xuper no publicó la lista de canales")

        val channels = LinkedHashMap<String, XuperLiveChannel>()
        // Primero la lista completa para conservar su orden y numeración.
        for (raw in liveCategoryChannels(all.columnId)) {
            addLiveRow(channels, raw, category = null)
        }

        // Continuidad: las categorías guardadas, aunque hayan caducado, siguen
        // visibles mientras el barrido de columnas las refresca.
        readPersistedLiveCatalog(ignoreAge = true)?.forEach { old ->
            val current = channels[old.code] ?: return@forEach
            channels[old.code] = current.copy(
                groups = (current.groups + old.groups).distinct()
            )
        }

        val hasCategories = categories.any { it.columnId != all.columnId }
        liveColumns = categories
        liveAllColumnId = all.columnId
        liveLoadedColumns.clear()
        liveSweptGroups.clear()
        liveBase = channels
        liveComplete = !hasCategories

        val snapshot = channels.values.toList()
        if (snapshot.isEmpty()) {
            throw XuperException("no_live_list", "Xuper no devolvió canales en vivo")
        }
        cachedLiveChannels = snapshot
        if (!hasCategories) saveLiveCatalog(snapshot)
        return snapshot
    }

    /**
     * Completa las categorías de los canales leyendo el resto de columnas.
     *
     * Es reanudable: si se cancela al cambiar de lista o salir de la pantalla,
     * la próxima llamada continúa solo con las columnas que falten. [onProgress]
     * recibe avances parciales para que la pantalla pinte las categorías según
     * van llegando, no todas de golpe al final.
     */
    suspend fun enrichLiveCategories(
        onProgress: suspend (List<XuperLiveChannel>) -> Unit = {}
    ): List<XuperLiveChannel> {
        if (liveComplete) return cachedLiveChannels.orEmpty()

        // Esta instancia puede no haber cargado todavía la lista base.
        if (liveBase == null || liveColumns.isEmpty()) liveChannels(force = false)
        val columns = liveColumns
        val channels = liveBase ?: return cachedLiveChannels.orEmpty()

        return liveEnrichLock.withLock {
            if (liveComplete) return@withLock cachedLiveChannels.orEmpty()
            var sinceProgress = 0
            // Categorías vistas en este barrido. Las sembradas desde una caché
            // caducada solo valen de continuidad: si un canal ya no pertenece a
            // una de ellas, no debe quedarse para siempre en el menú.
            for (category in columns) {
                if (category.columnId == liveAllColumnId) continue
                if (category.columnId in liveLoadedColumns) continue
                val rows = try {
                    liveCategoryChannels(category.columnId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Una columna secundaria caída no invalida las ya leídas.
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
                if (++sinceProgress >= LIVE_PROGRESS_EVERY) {
                    sinceProgress = 0
                    onProgress(channels.values.toList())
                }
            }

            // Sustituye las categorías sembradas por las reales en los canales
            // que sí salieron en alguna columna; los que solo están en
            // `ChannelList` conservan lo que se sabía de la sesión anterior.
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

    /** Una columna de TV en vivo del portal (`ChannelList`, Deportes, México…). */
    private data class LiveCategory(val columnId: Int, val name: String)

    /**
     * Incorpora una fila del portal. La primera vez fija título, número y logo;
     * las siguientes solo añaden la categoría, para que un mismo canal no se
     * duplique en «Todos» por salir en varias columnas.
     */
    private fun addLiveRow(
        channels: LinkedHashMap<String, XuperLiveChannel>,
        raw: JsonObject,
        category: String?
    ) {
        val code = raw.string("channelCode").trim()
        val title = raw.string("name").trim()
        if (code.isBlank() || title.isBlank() || XuperProtocol.liveCode(XuperProtocol.wrapLive(code)) == null) {
            return
        }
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

    /** Recorre todas las páginas de una categoría hasta que el portal devuelve una corta. */
    private suspend fun liveCategoryChannels(columnId: Int): List<JsonObject> {
        val rows = mutableListOf<JsonObject>()
        for (page in 1..LIVE_MAX_PAGES) {
            val answer = call(
                "v6/getLiveData",
                JsonObject().apply {
                    addProperty("columnId", columnId)
                    addProperty("pageNum", page)
                    addProperty("pageSize", LIVE_PAGE_SIZE)
                    addProperty("dataVersion", "")
                    addProperty("expireTimeStr", "")
                }
            )
            val pageRows = answer.array("channelList")?.objects().orEmpty()
            rows += pageRows
            if (pageRows.size < LIVE_PAGE_SIZE) break
        }
        return rows
    }

    // ------------------------------------------------------- Caché de directos

    /**
     * Catálogo guardado en preferencias. Es lo que hace instantánea la segunda
     * apertura: sin él habría que repetir el barrido de 37 categorías (~30 s).
     * Se escribe con [JSONObject] y no con Gson porque R8 puede renombrar los
     * campos de una clase usada solo por reflexión.
     */
    private fun readPersistedLiveCatalog(ignoreAge: Boolean = false): List<XuperLiveChannel>? {
        val raw = prefs.getString(KEY_LIVE_CATALOG, null) ?: return null
        return try {
            val root = JSONObject(raw)
            if (!ignoreAge && System.currentTimeMillis() - root.optLong("savedAtMs") > LIVE_CATALOG_TTL_MS) {
                return null
            }
            val array = root.optJSONArray("channels") ?: return null
            (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val code = row.optString("code").trim()
                val title = row.optString("title").trim()
                if (code.isBlank() || title.isBlank()) return@mapNotNull null
                val groups = row.optJSONArray("groups")?.let { stored ->
                    (0 until stored.length())
                        .map { stored.optString(it).trim() }
                        .filter(String::isNotBlank)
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
                array.put(
                    JSONObject().apply {
                        put("code", channel.code)
                        put("title", channel.title)
                        put("number", channel.number)
                        put("logo", channel.logo)
                        put("groups", JSONArray(channel.groups))
                    }
                )
            }
            val root = JSONObject().apply {
                put("savedAtMs", System.currentTimeMillis())
                put("channels", array)
            }
            prefs.edit().putString(KEY_LIVE_CATALOG, root.toString()).apply()
        } catch (e: Exception) {
            // Si no se puede guardar, la próxima apertura repetirá el barrido.
        }
    }

    /**
     * Resuelve un canal en vivo a un `.m3u8` firmado. A diferencia del VOD, el
     * CDN exige un `sign2` recalculado en cada apertura, junto con la licencia
     * que devuelve `v4/startPlayLive`.
     */
    suspend fun resolveLive(code: String, force: Boolean = false): XuperPlayable {
        val channelCode = XuperProtocol.liveCode(XuperProtocol.wrapLive(code))
            ?: throw XuperException("bad_live_code", "Código de canal de Xuper no válido")
        val now = System.currentTimeMillis()
        if (!force) {
            val cached = livePlayCache[channelCode]
            if (cached != null && cached.validUntilMs > now) return cached.playable
        }

        val play = call(
            "v4/startPlayLive",
            JsonObject().apply {
                addProperty("channelCode", channelCode)
                addProperty("columnId", 0)
                addProperty("type", "1")
            }
        )
        val signal = XuperProtocol.selectLiveSignal(play)
            ?: throw XuperException("no_live_signal", "Xuper no devolvió la señal del canal")
        val slb = call("v15/getSlbInfo", XuperProtocol.liveSlbBean(channelCode))
        val cdn = XuperProtocol.selectLiveCdn(slb)
            ?: throw XuperException("no_live_cdn", "Xuper no expuso un CDN de directo")
        val token = XuperProtocol.liveToken(cdn.auth)
            ?: throw XuperException("no_live_token", "El CDN de directo no trae token")
        val moment = System.currentTimeMillis()
        val sign2 = XuperLiveSigner.sign(token, moment)
        val playCode = signal.playCode.ifBlank { channelCode }
        val url = "http://${cdn.host}/live/$playCode.m3u8"
        val headers = mapOf(
            "Content-Auth" to "${cdn.auth}&sign2_method=sign_o3&instance=0" +
                    "&start_moment=$moment&sign2=$sign2",
            "Content-License" to signal.license,
            "User-Agent" to XuperProtocol.USER_AGENT_CDN,
            "App" to XuperProtocol.APP_ID,
            "App-Version" to XuperProtocol.LIVE_APP_VERSION_HEADER,
            "X-Buffer" to XuperProtocol.LIVE_X_BUFFER
        )
        val playable = XuperPlayable(url, headers, XuperProtocol.liveExpiresInSeconds(slb))
        val safeSeconds = playable.expiresInSeconds?.toLong()?.coerceAtMost(LIVE_CACHE_MAX_SECONDS)
            ?: LIVE_CACHE_MAX_SECONDS
        livePlayCache[channelCode] = CachedPlayable(
            playable,
            moment + safeSeconds * 1000L - LIVE_CACHE_MARGIN_MS
        )
        return playable
    }

    // -------------------------------------------------------------- Búsqueda

    private suspend fun scoreCandidates(
        queries: List<String>,
        year: Int,
        wantSeries: Boolean
    ): List<Pair<XuperSearchItem, Int>> {
        val clean = queries.filter { it.isNotBlank() }.distinct().take(2)
        if (clean.isEmpty()) return emptyList()
        val primary = clean.first()
        val original = clean.getOrNull(1) ?: primary

        val scored = ArrayList<Pair<XuperSearchItem, Int>>()
        val seen = HashSet<String>()
        for (query in clean) {
            val items = try {
                search(query)
            } catch (e: Exception) {
                emptyList()
            }
            for (item in items) {
                if (!seen.add(item.id)) continue
                scored += item to XuperProtocol.matchScore(item, primary, original, year, wantSeries)
            }
        }
        return scored
    }

    private suspend fun findBest(
        queries: List<String>,
        year: Int,
        wantSeries: Boolean
    ): XuperSearchItem? {
        val scored = scoreCandidates(queries, year, wantSeries)
        val bestScore = scored.maxOfOrNull { it.second } ?: 0
        if (bestScore < XuperProtocol.MIN_MATCH_SCORE) return null
        val winners = scored.filter { it.second == bestScore }
        // Dos temporadas/películas distintas con la misma puntuación son
        // ambiguas: no se elige una al azar para la ficha.
        if (winners.size > 1 && winners.map { it.first.year }.distinct().size > 1) return null
        return winners.first().first
    }

    /**
     * Todas las temporadas que Xuper publica para una serie, con sus capítulos.
     *
     * Xuper crea una entrada por temporada (`… T1`, `… T5`). La búsqueda anterior
     * se quedaba solo con la del año de estreno, por lo que la ficha mostraba
     * únicamente la primera temporada. Aquí se conservan todas las que comparten
     * título y se numera cada una para ofrecer Xuper como servidor de cada
     * capítulo del backend.
     */
    suspend fun findSeriesSeasons(
        name: String,
        originalName: String,
        year: Int
    ): List<XuperSeries> {
        val scored = scoreCandidates(listOf(name, originalName), year, wantSeries = true)
        return XuperProtocol.chooseSeriesSeasons(scored).mapNotNull { (item, _) ->
            val chapters = try {
                chapters(item.ref)
            } catch (e: Exception) {
                emptyList()
            }
            if (chapters.isEmpty()) null else XuperSeries(
                ref = item.ref,
                title = item.title,
                chapters = chapters,
                season = XuperProtocol.seasonNumber(item.title)
            )
        }
    }

    private suspend fun search(query: String): List<XuperSearchItem> {
        val answer = call(
            "v3/searchByName",
            JsonObject().apply {
                addProperty("value", query)
                addProperty("type", "0")
                addProperty("columnId", "")
                addProperty("filter", "")
                addProperty("pageNum", 1)
                addProperty("pageSize", 20)
            }
        )
        val raw = mutableListOf<JsonObject>()
        for (group in answer.array("searchItemList")?.objects().orEmpty()) {
            raw.addAll(group.array("itemList")?.objects().orEmpty())
        }
        if (raw.isEmpty()) {
            val fallback = answer.array("assetList") ?: answer.array("list")
            raw.addAll(fallback?.objects().orEmpty())
        }
        return raw.mapNotNull { item ->
            val id = item.string("contentId").trim()
            if (id.isBlank()) return@mapNotNull null
            val title = listOf("name", "viewPoint", "alias")
                .map { item.string(it) }
                .firstOrNull { it.isNotBlank() } ?: id
            val programType = item.string("programType").ifBlank { "movie" }
            val kind = if (programType in XuperRef.SERIES_TYPES) "series" else "movie"
            val year = item.string("releaseTime").take(4)
                .takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
            val episodes = item.string("volumnCount").toIntOrNull()
                ?: item.string("updateCount").toIntOrNull() ?: 0
            XuperSearchItem(
                id = id,
                title = title,
                kind = kind,
                year = year,
                episodeCount = episodes,
                ref = XuperProtocol.encodeRef(id, programType)
            )
        }
    }

    // --------------------------------------------------------------- Sesión

    /**
     * El portal puede devolver portal200001 también en plena activación (cuando
     * la versión deja de estar en uso), antes de que exista un userId Token.
     * En ese caso no hay sesión que renovar: solo cabe repetir la activación
     * completa con otra identidad de dispositivo.
     */
    private suspend fun ensureSession(allowRenew: Boolean = true): Session {
        cachedSession?.let { return it }
        val saved = Session(
            prefs.getString(KEY_USER_ID, "").orEmpty(),
            prefs.getString(KEY_USER_TOKEN, "").orEmpty(),
            prefs.getString(KEY_SN, "").orEmpty()
        )
        if (saved.userId.isNotBlank() && saved.userToken.isNotBlank() && saved.sn.isNotBlank()) {
            cachedSession = saved
            return saved
        }
        val savedSn = saved.sn
        try {
            if (savedSn.isNotBlank()) {
                val answer = rawCall(
                    "v8/active",
                    XuperProtocol.activeBean(""),
                    Session("", "", savedSn),
                    authenticated = false
                )
                val userId = answer.string("userId")
                val userToken = answer.string("userToken")
                if (userId.isNotBlank() && userToken.isNotBlank()) {
                    val session = Session(userId, userToken, savedSn)
                    saveSession(session)
                    return session
                }
                clearCredentials()
            }

            val device = loadDevice() ?: XuperProtocol.buildFingerprint().also { saveDevice(it) }
            val tokenAnswer = rawCall(
                "v3/snToken",
                device,
                Session("", "", ""),
                authenticated = false
            )
            val snToken = tokenAnswer.string("snToken")
            if (snToken.isBlank()) throw XuperException("snToken_failed", "Xuper no devolvió identidad")
            val sn = (tokenAnswer.string("sn").takeIf { it.isNotBlank() }
                ?: XuperProtocol.md5(snToken + XuperProtocol.SNTOKEN_SALT)).lowercase()
            prefs.edit().putString(KEY_SN, sn).apply()

            val active = rawCall(
                "v8/active",
                XuperProtocol.activeBean(snToken),
                Session("", "", sn),
                authenticated = false
            )
            val userId = active.string("userId")
            val userToken = active.string("userToken")
            if (userId.isBlank() || userToken.isBlank()) {
                throw XuperException("active_failed", "Xuper no activó la sesión")
            }
            val session = Session(userId, userToken, sn)
            saveSession(session)
            return session
        } catch (e: XuperException) {
            if (e.code == XuperProtocol.PORTAL_VERSION_DISABLED && allowRenew) {
                Log.w("TvygXuper", "portal200001 en activación: regenerando identidad y reintentando")
                prefs.edit().remove(KEY_DEVICE).remove(KEY_SN).remove(KEY_USER_ID).remove(KEY_USER_TOKEN).apply()
                cachedSession = null
                return ensureSession(allowRenew = false)
            }
            throw e
        }
    }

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
            .putString(KEY_SN, session.sn)
            .apply()
        cachedSession = session
    }

    /** Mantiene el device fingerprint (identidad de instalación), pero fuerza una sesión nueva. */
    private fun clearCredentials() {
        prefs.edit()
            .remove(KEY_USER_ID)
            .remove(KEY_USER_TOKEN)
            .remove(KEY_SN)
            .apply()
        cachedSession = null
    }

    // --------------------------------------------------------------- Llamadas

    /** Reintenta una vez con sesión nueva si el portal dice que caducó. */
    private suspend fun call(path: String, bean: JsonObject, authenticated: Boolean = true): JsonObject {
        var last: XuperException? = null
        for (attempt in 0..1) {
            try {
                val session = ensureSession()
                return rawCall(path, bean, session, authenticated)
            } catch (e: XuperException) {
                last = e
                Log.w("TvygXuper", "llamada $path falló intento=$attempt autenticada=$authenticated code=${e.code} msg=${e.message}")
                if (e.code == XuperProtocol.PORTAL_VERSION_DISABLED) {
                    if (attempt == 1) throw e
                    prefs.edit().remove(KEY_DEVICE).remove(KEY_SN).remove(KEY_USER_ID).remove(KEY_USER_TOKEN).apply()
                    cachedSession = null
                    continue
                }
                if (e.code !in XuperProtocol.DEAD_SESSION_CODES || attempt == 1) throw e
                clearCredentials()
            }
        }
        throw last ?: XuperException("unknown", "Xuper no respondió")
    }

    private suspend fun rawCall(
        path: String,
        bean: JsonObject,
        session: Session,
        authenticated: Boolean
    ): JsonObject {
        val body = XuperProtocol.buildBody(
            bean,
            session.userId,
            session.userToken,
            session.sn,
            authenticated
        )
        val wire = XuperProtocol.encryptBody(body)
        val response = rateLock.withLock {
            val wait = XuperProtocol.MIN_CALL_SPACING_MS - (System.currentTimeMillis() - lastCallMs)
            if (wait > 0) delay(wait)
            lastCallMs = System.currentTimeMillis()
            post(path, wire)
        }
        return XuperProtocol.parseEnvelope(response, path)
    }

    /** Bloqueante: se llama desde `Dispatchers.IO` o desde `withContext(IO)`. */
    private fun post(path: String, wire: String): String {
        val requestHeaders = XuperProtocol.requestHeaders()
        val headers = Headers.Builder()
            .add("apk", XuperProtocol.APP_ID)
            .add("apkVer", XuperProtocol.APK_VER_HEADER)
            .add("spkgVer", XuperProtocol.SPKG_VER)
            .add("User-Agent", XuperProtocol.USER_AGENT)
            .add("Content-Type", "application/json;charset=utf-8")
            .add("X-Request-Trace", requestHeaders.getValue("X-Request-Trace"))
            .add("X-Client-Meta", requestHeaders.getValue("X-Client-Meta"))
            .build()
        val requestBody = RequestBody.create(MEDIA_TYPE, wire)
        var lastError: IOException? = null
        for (host in arrayOf(XuperProtocol.HOST_PRIMARY, XuperProtocol.HOST_FALLBACK)) {
            try {
                val request = Request.Builder()
                    .url("https://$host/api/portalCore/$path")
                    .headers(headers)
                    .post(requestBody)
                    .build()
                client.newCall(request).execute().use { response ->
                    val text = response.body()?.string().orEmpty()
                    if (!response.isSuccessful) throw IOException("Xuper HTTP ${response.code()}")
                    return text
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Xuper no respondió")
    }

    companion object {
        private const val PREFS_NAME = "xuper_plugin_v1"
        private const val KEY_DEVICE = "device"
        private const val KEY_SN = "sn"
        private const val KEY_USER_ID = "userId"
        private const val KEY_USER_TOKEN = "userToken"
        private const val KEY_LIVE_CATALOG = "live_catalog_v1"
        private const val LIVE_ALL_CHANNELS = "ChannelList"
        private const val LIVE_CATEGORY_PAGE_SIZE = 200
        private const val LIVE_PAGE_SIZE = 500
        private const val LIVE_MAX_PAGES = 10
        /** Cada cuántas columnas se avisa de avance a la pantalla. */
        private const val LIVE_PROGRESS_EVERY = 4
        /** Un catálogo completo se reutiliza 12 h; luego se refresca en segundo plano. */
        private val LIVE_CATALOG_TTL_MS = TimeUnit.HOURS.toMillis(12)
        private const val LIVE_CACHE_MAX_SECONDS = 300L
        private const val LIVE_CACHE_MARGIN_MS = 30_000L
        private val MEDIA_TYPE = MediaType.parse("application/json;charset=utf-8")
    }
}
