package com.example.tvyg.backend

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Backend de reproducción (sistema Bixplay, igual que la app de referencia).
 *
 * `single_details_new` devuelve, para una serie o película, los "servidores" de
 * reproducción: una lista de temporadas → episodios, y cada episodio (o cada
 * vídeo, si es película) trae su propia URL de embed/stream y las cabeceras HTTP
 * que exige (Referer/Origin/User-Agent…).
 *
 * La clave de API viaja en la cabecera `API-KEY`; el `id` es el ID de TMDB que
 * pide el usuario (el catálogo de Series se construye con TMDB).
 */
interface BixApiService {

    @GET("rest-api/v100/single_details_new")
    suspend fun singleDetails(
        @Header("API-KEY") apiKey: String,
        @Query("type") type: String,
        @Query("id") id: String
    ): Response<BixSeriesDetail>

    /**
     * Catálogo de series del backend, paginado (24 por página). Cada elemento
     * trae el `videos_id` que hay que usar después en `single_details_new`.
     */
    @GET("rest-api/v100/tvseries")
    suspend fun seriesCatalog(
        @Header("API-KEY") apiKey: String,
        @Query("page") page: Int
    ): List<BixSeriesListItem>

    /**
     * Catálogo de películas del backend, paginado (24 por página). Igual que el
     * de series: cada elemento trae su `videos_id` y su `title`.
     */
    @GET("rest-api/v100/movies")
    suspend fun moviesCatalog(
        @Header("API-KEY") apiKey: String,
        @Query("page") page: Int
    ): List<BixSeriesListItem>
}

/** Un elemento del catálogo de series del backend. */
data class BixSeriesListItem(
    @SerializedName("videos_id") val videosId: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("poster_url") val posterUrl: String = ""
)

/** Respuesta de `single_details_new` (equivale al `gh3` de la app de referencia). */
data class BixSeriesDetail(
    @SerializedName("imdb_id") val imdbId: String = "",
    @SerializedName("videos_id") val videosId: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("is_tvseries") val isTvSeries: String = "",
    /** Temporadas de una serie; cada una trae sus episodios con sus servidores. */
    @SerializedName("season") val seasons: List<BixSeason> = emptyList(),
    /** Servidores directos (suele venir con las películas). */
    @SerializedName("videos") val videos: List<BixServer> = emptyList()
)

/** Una temporada: `seasons_name` y su lista de episodios. */
data class BixSeason(
    @SerializedName("seasons_id") val seasonId: String = "",
    @SerializedName("seasons_name") val name: String = "",
    @SerializedName("episodes") val episodes: List<BixEpisode> = emptyList()
)

/** Un episodio de una serie con su propio servidor (URL + cabeceras). */
data class BixEpisode(
    @SerializedName("episodes_id") val episodeId: String = "",
    @SerializedName("episodes_name") val name: String = "",
    @SerializedName("episodes_number") val number: String = "",
    @SerializedName("file_type") val fileType: String = "",
    @SerializedName("file_url") val fileUrl: String = "",
    @SerializedName("image_url") val imageUrl: String = "",
    @SerializedName("header1") private val header1Name: String? = null,
    @SerializedName("header1Value") private val header1Value: String? = null,
    @SerializedName("header2") private val header2Name: String? = null,
    @SerializedName("header2Value") private val header2Value: String? = null,
    @SerializedName("header3") private val header3Name: String? = null,
    @SerializedName("header3Value") private val header3Value: String? = null,
    @SerializedName("header4") private val header4Name: String? = null,
    @SerializedName("header4Value") private val header4Value: String? = null,
    @SerializedName("header5") private val header5Name: String? = null,
    @SerializedName("header5Value") private val header5Value: String? = null,
    @SerializedName("header6") private val header6Name: String? = null,
    @SerializedName("header6Value") private val header6Value: String? = null,
    @SerializedName("header7") private val header7Name: String? = null,
    @SerializedName("header7Value") private val header7Value: String? = null,
    @SerializedName("header8") private val header8Name: String? = null,
    @SerializedName("header8Value") private val header8Value: String? = null
) {
    /** Cabeceras HTTP del servidor, con el nombre normalizado a `Referer`, `Origin`, `User-Agent`… */
    val headers: Map<String, String>
        get() = buildHeaders(
            header1Name, header1Value,
            header2Name, header2Value,
            header3Name, header3Value,
            header4Name, header4Value,
            header5Name, header5Value,
            header6Name, header6Value,
            header7Name, header7Value,
            header8Name, header8Value
        )
}

/** Un servidor de vídeo directo (para películas, `videos[]` = z44). */
data class BixServer(
    @SerializedName("label") val label: String = "",
    @SerializedName("file_type") val fileType: String = "",
    @SerializedName("file_url") val fileUrl: String = "",
    @SerializedName("stream_key") val streamKey: String = "",
    @SerializedName("header1") private val header1Name: String? = null,
    @SerializedName("header1Value") private val header1Value: String? = null,
    @SerializedName("header2") private val header2Name: String? = null,
    @SerializedName("header2Value") private val header2Value: String? = null,
    @SerializedName("header3") private val header3Name: String? = null,
    @SerializedName("header3Value") private val header3Value: String? = null,
    @SerializedName("header4") private val header4Name: String? = null,
    @SerializedName("header4Value") private val header4Value: String? = null,
    @SerializedName("header5") private val header5Name: String? = null,
    @SerializedName("header5Value") private val header5Value: String? = null,
    @SerializedName("header6") private val header6Name: String? = null,
    @SerializedName("header6Value") private val header6Value: String? = null,
    @SerializedName("header7") private val header7Name: String? = null,
    @SerializedName("header7Value") private val header7Value: String? = null,
    @SerializedName("header8") private val header8Name: String? = null,
    @SerializedName("header8Value") private val header8Value: String? = null
) {
    /** Cabeceras HTTP normalizadas de este servidor. */
    val headers: Map<String, String>
        get() = buildHeaders(
            header1Name, header1Value,
            header2Name, header2Value,
            header3Name, header3Value,
            header4Name, header4Value,
            header5Name, header5Value,
            header6Name, header6Value,
            header7Name, header7Value,
            header8Name, header8Value
        )
}

private fun buildHeaders(vararg pairs: String?): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (pair in pairs.asList().chunked(2)) {
        val name = pair.getOrNull(0)?.trim().orEmpty()
        val value = pair.getOrNull(1)?.trim().orEmpty()
        if (name.isNotBlank() && value.isNotBlank()) {
            result[normalizeHeader(name)] = value
        }
    }
    return result
}

/** Normaliza el nombre de cabecera a la forma canónica que usa media3/OkHttp. */
private fun normalizeHeader(name: String): String = when (name.lowercase()) {
    "user-agent", "user_agent", "useragent" -> "User-Agent"
    "referer", "referrer" -> "Referer"
    "origin" -> "Origin"
    "host" -> "Host"
    else -> name
}

/**
 * Cliente de bajo nivel del backend. La clave de API va en la cabecera
 * `API-KEY`, igual que en la app de referencia.
 */
class BixBackend(
    private val apiKey: String = BIX_API_KEY,
    private val context: Context? = null
) {

    private val gson = Gson()

    private val service: BixApiService by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        Retrofit.Builder()
            .baseUrl(BIX_BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BixApiService::class.java)
    }

    /**
     * Detalle de una serie (temporadas → episodios → servidores) a partir de su
     * `videos_id` en el backend. Lanza si la red falla; devuelve null si el
     * backend no la conoce.
     */
    suspend fun seriesDetailById(videosId: String): BixSeriesDetail? {
        val response = service.singleDetails(apiKey, "tvseries", videosId)
        if (!response.isSuccessful) return null
        return response.body()?.takeIf { it.isTvSeries == "1" }
    }

    /**
     * Detalle de una película (su lista de servidores en `videos[]`) a partir de
     * su `videos_id` en el backend. Lanza si la red falla; null si no la conoce.
     */
    suspend fun movieDetailById(videosId: String): BixSeriesDetail? {
        val response = service.singleDetails(apiKey, "movie", videosId)
        if (!response.isSuccessful) return null
        return response.body()?.takeIf { it.isTvSeries != "1" }
    }

    /**
     * Resuelve el `videos_id` del backend para una serie buscada por título.
     *
     * El backend NO indexa por id de TMDB: usa sus propios `videos_id`. Como el
     * catálogo de Series viene de TMDB, aquí se recorre el catálogo de series del
     * backend (páginas de 24) buscando la coincidencia por título. Devuelve null
     * si no existe en el backend.
     */
    /**
     * Resuelve el `videos_id` del backend para una serie. Prueba primero el
     * título localizado (p. ej. "Vengadores: Infinity War") y, si no existe en
     * el catálogo, el título original de TMDB ("Avengers: Infinity War"), que
     * es como suele listarla el servidor inglés/inglés.
     */
    suspend fun resolveVideosId(title: String, originalName: String = ""): String? {
        resolveVideosIdByTitle(title)?.let { return it }
        if (originalName.isNotBlank() && !originalName.equals(title, ignoreCase = true)) {
            resolveVideosIdByTitle(originalName)?.let { return it }
        }
        return null
    }

    private suspend fun resolveVideosIdByTitle(title: String): String? {
        // Coincidencia exacta (título normalizado) sobre el catálogo completo.
        val wanted = normalize(title)
        if (wanted.isBlank()) return null

        val catalog = ensureCatalog()
        val match = catalog.firstOrNull { normalize(it.title) == wanted }
        if (match != null) return match.videosId

        // Si no hay coincidencia exacta, se intenta una coincidencia parcial.
        val partial = catalog.firstOrNull { item ->
            partialMatch(normalize(item.title), wanted)
        }
        return partial?.videosId
    }

    /**
     * Catálogo de series del backend con caché en memoria + disco. Se recarga
     * completo una sola vez y se guarda en un archivo para no re-consultar las
     * ~200 páginas en cada arranque. Un catálogo vacío o truncado NUNCA se
     * persiste en disco, y solo se recuerda en memoria unos segundos: si el
     * backend cae durante el primer arranque, el siguiente lo vuelve a pedir.
     */
    private val seriesMemo = CatalogMemo()

    private suspend fun ensureCatalog(): List<BixSeriesListItem> =
        ensureCachedCatalog(CACHE_SERIES, seriesMemo) {
            service.seriesCatalog(apiKey, it)
        }

    /**
     * Resuelve el `videos_id` del backend para una película buscada por título.
     * Equivalente a [resolveVideosId] pero sobre el catálogo de películas, y con
     * el título original de TMDB como respaldo.
     */
    suspend fun resolveMovieVideosId(title: String, originalTitle: String = ""): String? {
        resolveMovieVideosIdByTitle(title)?.let { return it }
        if (originalTitle.isNotBlank() && !originalTitle.equals(title, ignoreCase = true)) {
            resolveMovieVideosIdByTitle(originalTitle)?.let { return it }
        }
        return null
    }

    private suspend fun resolveMovieVideosIdByTitle(title: String): String? {
        val wanted = normalize(title)
        if (wanted.isBlank()) return null

        val catalog = ensureMovieCatalog()
        val match = catalog.firstOrNull { normalize(it.title) == wanted }
        if (match != null) return match.videosId

        val partial = catalog.firstOrNull { item ->
            partialMatch(normalize(item.title), wanted)
        }
        return partial?.videosId
    }

    /**
     * Devuelve solo los títulos de [candidates] que existen en el catálogo de
     * películas del backend (los que tendrán servidores de reproducción). El
     * catálogo queda filtrado: "Bury the Devil" no aparece porque el servidor
     * no la tiene. [originalTitles] lleva el `original_title` de TMDB de cada
     * candidato (misma posición): si el título localizado no está en el backend
     * pero su original sí ("Vengadores: Infinity War" → "Avengers: Infinity
     * War"), la película se conserva. Si el backend no responde (catálogo
     * vacío) se devuelven todos los candidatos, para no vaciar la pantalla por
     * un fallo de red.
     */
    suspend fun availableMovieTitles(
        candidates: List<String>,
        originalTitles: List<String> = emptyList()
    ): List<String> =
        filterAvailable(candidates, originalTitles) { normalizedMovieTitles() }

    /** Igual que [availableMovieTitles] pero para el catálogo de series. */
    suspend fun availableSeriesTitles(
        candidates: List<String>,
        originalTitles: List<String> = emptyList()
    ): List<String> =
        filterAvailable(candidates, originalTitles) { normalizedSeriesTitles() }

    /**
     * Cruza los candidatos contra el índice normalizado del catálogo con el
     * mismo criterio que [resolveVideosId] (coincidencia exacta o parcial),
     * probando también el título original de TMDB de cada candidato.
     */
    private suspend fun filterAvailable(
        candidates: List<String>,
        originalTitles: List<String>,
        normalized: suspend () -> List<String>
    ): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val index = normalized()
        if (index.isEmpty()) return candidates
        return candidates.filterIndexed { i, title ->
            val wanted = normalize(title)
            if (wanted.isBlank() || matchesIndex(wanted, index)) return@filterIndexed true
            val original = originalTitles.getOrNull(i).orEmpty()
            original.isNotBlank() && !original.equals(title, ignoreCase = true) &&
                matchesIndex(normalize(original), index)
        }
    }

    /** Índice de títulos normalizados del catálogo de películas (memoria).
     *  Se construye una sola vez junto con el catálogo ya cacheado. */
    private var movieTitleIndex: List<String>? = null

    private suspend fun normalizedMovieTitles(): List<String> {
        movieTitleIndex?.let { return it }
        val list = ensureMovieCatalog().map { normalize(it.title) }.filter { it.isNotBlank() }
        movieTitleIndex = list
        return list
    }

    /** Índice de títulos normalizados del catálogo de series (memoria). */
    private var seriesTitleIndex: List<String>? = null

    private suspend fun normalizedSeriesTitles(): List<String> {
        seriesTitleIndex?.let { return it }
        val list = ensureCatalog().map { normalize(it.title) }.filter { it.isNotBlank() }
        seriesTitleIndex = list
        return list
    }

    /** Catálogo de películas del backend con caché en memoria + disco. */
    private val movieMemo = CatalogMemo()

    private suspend fun ensureMovieCatalog(): List<BixSeriesListItem> =
        ensureCachedCatalog(CACHE_MOVIES, movieMemo) {
            service.moviesCatalog(apiKey, it)
        }

    /**
     * Recorre las páginas del catálogo en paralelo (bloques de [CATALOG_CONCURRENCY])
     * para no hacer las ~600 peticiones una a una. El catálogo es monótono: se
     * considera terminado tras encontrar DOS páginas cortas seguidas, para que
     * un fallo transitorio (página vacía tras agotar reintentos) no corte el
     * catálogo a la mitad y lo congele así en el caché.
     */
    private suspend fun scanCatalog(
        fetch: suspend (Int) -> List<BixSeriesListItem>
    ): List<BixSeriesListItem> = coroutineScope {
        val items = mutableListOf<BixSeriesListItem>()
        var nextPage = 1
        var shortStreak = 0
        while (nextPage <= MAX_CATALOG_PAGES) {
            val end = minOf(nextPage + CATALOG_CONCURRENCY - 1, MAX_CATALOG_PAGES)
            val batches = (nextPage..end).map { page ->
                async(Dispatchers.IO) { fetchWithRetries(fetch, page) }
            }.awaitAll()

            for (batch in batches) {
                items += batch
                shortStreak = if (batch.size < PAGE_SIZE) shortStreak + 1 else 0
                if (shortStreak >= 2) break
            }
            if (shortStreak >= 2) break
            nextPage += CATALOG_CONCURRENCY
        }
        items
    }

    /** Recupera una página del catálogo reintentando fallos transitorios. */
    private suspend fun fetchWithRetries(
        fetch: suspend (Int) -> List<BixSeriesListItem>,
        page: Int
    ): List<BixSeriesListItem> {
        var attempts = 0
        while (true) {
            try {
                return fetch(page)
            } catch (e: Exception) {
                attempts++
                if (attempts >= CATALOG_RETRIES) return emptyList()
                delay(200L * attempts)
            }
        }
    }

    /**
     * Memoria de un catálogo: el resultado de la última consulta y cuándo se
     * guardó. Incluye una caché NEGATIVA: si el catálogo salió vacío (backend
     * caído) se recuerda solo [NEGATIVE_CATALOG_TTL_MS] y luego se vuelve a
     * consultar, sin esperar a que reinicie la app.
     */
    private class CatalogMemo {
        var items: List<BixSeriesListItem>? = null
        var stampedAt: Long = 0L
    }

    /**
     * Catálogo con caché en memoria + disco y protección contra cachés basura.
     *
     * - Un catálogo vacío no se persiste en disco ni se recuerda más de
     *   [NEGATIVE_CATALOG_TTL_MS]: si la primera consulta cayó con el backend
     *   caído, no debe quedar "congelado" como válido en el arranque siguiente.
     * - Un caché de disco con menos de [MIN_CATALOG_SIZE] títulos (truncado o
     *   resultado de un escaneo interrumpido) se ignora y se vuelve a escanear.
     */
    private suspend fun ensureCachedCatalog(
        name: String,
        memo: CatalogMemo,
        fetch: suspend (Int) -> List<BixSeriesListItem>
    ): List<BixSeriesListItem> {
        memo.items?.let { stored ->
            if (stored.isNotEmpty() ||
                System.currentTimeMillis() - memo.stampedAt < NEGATIVE_CATALOG_TTL_MS) {
                return stored
            }
            memo.items = null
        }

        loadFromDisk(name)?.takeIf { it.size >= MIN_CATALOG_SIZE }?.let { cached ->
            memo.items = cached
            memo.stampedAt = System.currentTimeMillis()
            return cached
        }

        val items = scanCatalog(fetch)
        memo.items = items
        memo.stampedAt = System.currentTimeMillis()
        // Solo se escribe en disco un catálogo completo; el vacío (backend caído
        // de primeras) no debe congelarse como si fuera real.
        if (items.size >= MIN_CATALOG_SIZE) saveToDisk(name, items)
        return items
    }

    private fun loadFromDisk(name: String): List<BixSeriesListItem>? {
        val file = cacheFile(name) ?: return null
        if (!file.exists()) return null
        return try {
            val type = object : TypeToken<List<BixSeriesListItem>>() {}.type
            gson.fromJson<List<BixSeriesListItem>>(file.readText(), type) ?: emptyList()
        } catch (e: Exception) {
            null
        }
    }

    private fun saveToDisk(name: String, items: List<BixSeriesListItem>) {
        val file = cacheFile(name) ?: return
        try {
            file.parentFile?.mkdirs()
            file.writeText(gson.toJson(items))
        } catch (e: Exception) {
            // El fallo de caché no debe romper la resolución.
        }
    }

    private fun cacheFile(name: String): File? =
        context?.let { File(it.filesDir, name) }

    companion object {
        const val BIX_BASE_URL = "https://appnew2.bixplay.online/"
        const val BIX_API_KEY = "1997c52cf132adc5ab840337fde468b8"

        private const val PAGE_SIZE = 24
        // Tope de seguridad, no un corte real: el catálogo de películas del
        // backend tiene ~600 páginas (~14.400 títulos) y el escaneo termina
        // solo cuando encuentra el fin del catálogo (páginas cortas).
        private const val MAX_CATALOG_PAGES = 1200
        private const val CATALOG_CONCURRENCY = 16
        private const val CATALOG_RETRIES = 3
        /** Menos títulos que esto en disco = catálogo truncado o basura: se ignora. */
        private const val MIN_CATALOG_SIZE = 50
        /** Cuánto se recuerda en memoria un catálogo vacío antes de volver a pedirlo. */
        private const val NEGATIVE_CATALOG_TTL_MS = 60_000L
        private const val CACHE_SERIES = "bix_series_catalog.json"
        // v2: el caché anterior solo tenía las primeras 200 páginas (4.800
        // películas). Sin este versionado, el catálogo truncado seguiría
        // usándose y "Madagascar" (páginas 201+) nunca aparecería.
        private const val CACHE_MOVIES = "bix_movies_catalog_v2.json"

        /** Normaliza un título para comparar: minúsculas, sin acentos ni símbolos. */
        internal fun normalize(raw: String): String =
            java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}"), "")
                .lowercase()
                .replace(Regex("[^a-z0-9 ]"), "")
                .trim()
                .replace(Regex("\\s+"), " ")

        /**
         * Coincidencia parcial razonable entre dos títulos ya normalizados:
         * se compara por PALABRAS, no por substring.
         *
         * El substring es el origen de los fallos: entradas del catálogo
         * etiquetadas "M", "¡Piratas!", "Venganza"... están contenidas en casi
         * cualquier título y hacen que distintas películas resuelvan al mismo
         * `videos_id` y reproduzcan la misma cinta. Con palabras, "Piratas del
         * Caribe: En mareas misteriosas" y "Piratas del Caribe: En el fin del
         * mundo" solo comparten el prefijo y ya no se confunden.
         *
         * Regla: el título más corto debe tener al menos 3 palabras y todas
         * ellas deben aparecer en el otro título. Así "Spider-Man: Un nuevo
         * día" sí empareja con "Spider-Man: Un nuevo día (Mala calidad)". El
         * umbral de 3 palabras evita que frases cortas y comunes del catálogo
         * ("El final", "En llamas") caigan dentro de varios títulos distintos.
         */
        internal fun partialMatch(norm: String, wanted: String): Boolean {
            val normWords = norm.split(' ').filter { it.isNotBlank() }.distinct()
            val wantedWords = wanted.split(' ').filter { it.isNotBlank() }.distinct()
            val shorter = if (normWords.size <= wantedWords.size) normWords else wantedWords
            if (shorter.size < 3) return false
            val longer = if (normWords.size <= wantedWords.size) wantedWords else normWords
            return shorter.all { it in longer }
        }

        /** ¿Un título ya normalizado existe en el índice (exacto o parcial)? */
        internal fun matchesIndex(wanted: String, index: List<String>): Boolean =
            wanted in index || index.any { partialMatch(it, wanted) }
    }
}
