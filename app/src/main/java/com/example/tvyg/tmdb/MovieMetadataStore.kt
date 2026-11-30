package com.example.tvyg.tmdb

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistencia local (SharedPreferences + JSON) de la metadata de las películas,
 * identificada por la URL del vídeo.
 *
 * Guardar el estado NOT_FOUND evita volver a preguntar a TMDB por títulos que no
 * existen en cada recarga, y READY evita re-consultar lo que ya se resolvió.
 *
 * Se aguanta en memoria un [ConcurrentHashMap] para leer rápido desde el hilo de
 * enriquecimiento; los "apply()" de SharedPreferences son asíncronos y baratos.
 */
class MovieMetadataStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val type = object : TypeToken<TmdbMetadata>() {}.type

    private val cache = ConcurrentHashMap<String, TmdbMetadata>()

    init {
        // Se cargan de un solo string JSON para evitar cientos de claves sueltas.
        val json = prefs.getString(PREFS_JSON, null)
        if (json != null) {
            try {
                val list: List<TmdbMetadata> =
                    gson.fromJson(json, object : TypeToken<List<TmdbMetadata>>() {}.type)
                list.forEach { cache[it.videoUrl] = it }
            } catch (_: Exception) {
                // JSON corrupto: se ignora y se vuelve a poblar desde cero.
            }
        }
    }

    fun get(videoUrl: String): TmdbMetadata? = cache[videoUrl]

    /**
     * true si conviene volver a preguntar a TMDB: o no hay nada guardado, o el
     * último intento fue NOT_FOUND hace más de [RETRY_AFTER_MS].
     */
    fun shouldRecheck(videoUrl: String): Boolean {
        val cached = cache[videoUrl] ?: return true
        if (cached.metadataStatus == MetadataStatus.READY) return false
        return (System.currentTimeMillis() - cached.lastUpdated) > RETRY_AFTER_MS
    }

    fun readOnly(): List<TmdbMetadata> = cache.values.toList()

    @Synchronized
    fun put(metadata: TmdbMetadata) {
        cache[metadata.videoUrl] = metadata
        persist()
    }

    @Synchronized
    private fun persist() {
        try {
            val json = gson.toJson(cache.values.toList())
            prefs.edit().putString(PREFS_JSON, json).apply()
        } catch (_: Exception) {
            // No debe tumbar el enriquecimiento por un fallo de persistencia.
        }
    }

    companion object {
        private const val PREFS_NAME = "TmdbMetadata"
        private const val PREFS_JSON = "entries_json"

        /** Se vuelven a intentar los NOT_FOUND después de esta pausa. */
        private const val RETRY_AFTER_MS = 7L * 24 * 60 * 60 * 1000 // 7 días
    }
}
