package com.example.tvyg

import android.content.Context
import org.json.JSONObject

/**
 * Estado del reproductor que sobrevive entre sesiones: la posición de cada
 * película ("continuar viendo") y el modo de aspecto elegido.
 *
 * Las posiciones se guardan como un JSON `url -> {pos, updated}` en lugar de una
 * clave por película, para poder podar las más antiguas y que las preferencias
 * no crezcan sin límite.
 */
class PlayerPreferences private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ------------------------------------------------------- Aspecto

    var resizeMode: Int
        get() = prefs.getInt(KEY_RESIZE_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_RESIZE_MODE, value).apply()

    // ---------------------------------------------- Continuar viendo

    /** Posición guardada de una película, o 0 si no hay nada que reanudar. */
    fun resumePosition(url: String): Long =
        positions().optJSONObject(url)?.optLong(FIELD_POSITION) ?: 0L

    /**
     * Guarda dónde se dejó una película. Se descarta lo que apenas ha empezado
     * (no merece un aviso de "reanudando") y lo que ya está terminando, para que
     * la próxima vez arranque desde el principio.
     */
    fun saveResumePosition(url: String, position: Long, duration: Long) {
        val positions = positions()
        val nearTheEnd = duration > 0 && position > duration - END_THRESHOLD_MS

        if (position < MIN_RESUME_MS || nearTheEnd) {
            positions.remove(url)
        } else {
            positions.put(
                url,
                JSONObject().apply {
                    put(FIELD_POSITION, position)
                    put(FIELD_UPDATED, System.currentTimeMillis())
                }
            )
        }

        prefs.edit().putString(KEY_POSITIONS, prune(positions).toString()).apply()
    }

    private fun positions(): JSONObject {
        val raw = prefs.getString(KEY_POSITIONS, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    /** Deja solo las [MAX_ENTRIES] películas vistas más recientemente. */
    private fun prune(positions: JSONObject): JSONObject {
        if (positions.length() <= MAX_ENTRIES) return positions

        val newest = positions.keys().asSequence()
            .sortedByDescending { positions.optJSONObject(it)?.optLong(FIELD_UPDATED) ?: 0L }
            .take(MAX_ENTRIES)

        return JSONObject().apply {
            newest.forEach { key -> put(key, positions.get(key)) }
        }
    }

    companion object {
        private const val PREFS_NAME = "PlayerPreferences"
        private const val KEY_RESIZE_MODE = "resize_mode"
        private const val KEY_POSITIONS = "resume_positions"
        private const val FIELD_POSITION = "pos"
        private const val FIELD_UPDATED = "updated"

        /** Por debajo de esto la película acaba de empezar. */
        private const val MIN_RESUME_MS = 60_000L

        /** Tan cerca del final que conviene volver a empezar. */
        private const val END_THRESHOLD_MS = 120_000L

        private const val MAX_ENTRIES = 200

        @Volatile
        private var instance: PlayerPreferences? = null

        fun get(context: Context): PlayerPreferences =
            instance ?: synchronized(this) {
                instance ?: PlayerPreferences(context).also { instance = it }
            }
    }
}
