package com.example.tvyg.tmdb

import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Enriquece las películas de la sección con información de TMDB.
 *
 * Estrategia:
 *  - Primero mira la caché local ([MovieMetadataStore]); si ya está READY o
 *    NOT_FOUND, no vuelve a llamar a la API.
 *  - Limpia el título (ver [MovieTitleCleaner]) y lo busca en TMDB acotando por
 *    año cuando se puede.
 *  - Guarda el resultado (README o NOT_FOUND) para no repetir la consulta.
 *  - Concurrencia limitada con un semáforo: no se avalancha la API ni la red.
 *
 * [onItemComplete] se invoca desde [callbackDispatcher] (por defecto el hilo
 * principal) para que la pantalla pueda repintar el progreso sin tocar la red.
 */
class MetadataEnricher(
    private val client: TmdbClient = TmdbClient(),
    private val store: MovieMetadataStore,
    private val maxConcurrency: Int = 4,
    /** Sección que se enriquece: las series se buscan en TMDB como TV, no como película. */
    private val section: Section = Section.MOVIES
) {

    /**
     * Enriquece [channels] y devuelve un mapa url -> metadata para que quien llama
     * repinte. No devuelve nada para las que ya estaban en caché o fallaron.
     */
    suspend fun enrich(
        channels: List<M3uChannel>,
        onItemComplete: (done: Int, total: Int) -> Unit = { _, _ -> },
        callbackDispatcher: CoroutineDispatcher = Dispatchers.Main
    ): Map<String, TmdbMetadata> {
        if (channels.isEmpty()) return emptyMap()

        val total = channels.size
        val pending = channels.filter { store.shouldRecheck(it.url) }
        val enriched = mutableMapOf<String, TmdbMetadata>()

        // Las ya cacheadas (READY o NOT_FOUND reciente) se cuentan como resueltas.
        val cachedCount = total - pending.size
        val done = AtomicInteger(cachedCount)

        if (cachedCount > 0) {
            withContext(callbackDispatcher) { onItemComplete(done.get(), total) }
        }

        val semaphore = Semaphore(maxConcurrency)

        coroutineScope {
            val jobs = pending.map { channel ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val result = resolve(channel)
                        when (result) {
                            is ResolveResult.Found -> {
                                store.put(result.metadata)
                                enriched[channel.url] = result.metadata
                            }
                            ResolveResult.NotFound -> {
                                // TMDB respondió pero no hay coincidencia: se guarda
                                // NOT_FOUND para no reconsultar enseguida.
                                store.put(
                                    TmdbMetadata(
                                        videoUrl = channel.url,
                                        title = channel.name,
                                        metadataStatus = MetadataStatus.NOT_FOUND,
                                        lastUpdated = System.currentTimeMillis()
                                    )
                                )
                            }
                            ResolveResult.Failed -> {
                                // Fallo de red/API: no se guarda nada, se reintentará.
                            }
                        }
                        done.incrementAndGet()
                        withContext(callbackDispatcher) { onItemComplete(done.get(), total) }
                    }
                }
            }
            jobs.forEach { it.await() }
        }

        return enriched
    }

    private sealed interface ResolveResult {
        data class Found(val metadata: TmdbMetadata) : ResolveResult
        data object NotFound : ResolveResult
        data object Failed : ResolveResult
    }

    private suspend fun resolve(channel: M3uChannel): ResolveResult {
        val cleaned = MovieTitleCleaner.clean(channel.name)
        if (cleaned.title.isBlank()) return ResolveResult.NotFound

        val year = MovieTitleCleaner.plausibleYear(cleaned.year)

        return try {
            // Primero con año (mejor precisión); si no acierta, reintenta sin año.
            var meta = find(cleaned.title, year)
            if (meta == null && year != null) {
                meta = find(cleaned.title, null)
            }
            if (meta != null) {
                ResolveResult.Found(meta.copy(videoUrl = channel.url))
            } else {
                ResolveResult.NotFound
            }
        } catch (_: Exception) {
            ResolveResult.Failed
        }
    }

    private suspend fun find(title: String, year: Int?): TmdbMetadata? =
        if (section == Section.SERIES) client.findTv(title, year)
        else client.findMovie(title, year)
}
