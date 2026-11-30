package com.example.tvyg

import android.content.Context
import com.example.tvyg.m3u.Section
import org.json.JSONArray

/**
 * Categorías ocultas y fijadas, por sección y lista.
 *
 * El orden se resuelve fijando categorías al principio en vez de con
 * arrastrar-y-soltar: con un mando a distancia no hay gesto de arrastre, y una
 * lista con flechas obliga a decenas de pulsaciones para subir una categoría que
 * esté al final.
 */
class CategoryPreferences(context: Context, section: Section, playlistId: String) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val keyHidden = "hidden_${section.key}_$playlistId"
    private val keyPinned = "pinned_${section.key}_$playlistId"

    fun hidden(): Set<String> = read(keyHidden).toSet()

    /** En el orden en que se fijaron: la primera fijada va primero. */
    fun pinned(): List<String> = read(keyPinned)

    fun setHidden(categories: Set<String>) {
        write(keyHidden, categories.toList())
        // Una categoría oculta no debe seguir ocupando sitio entre las fijadas.
        val stillPinned = pinned().filterNot { it in categories }
        write(keyPinned, stillPinned)
    }

    fun isPinned(category: String): Boolean = category in pinned()

    /** @return true si queda fijada. */
    fun togglePinned(category: String): Boolean {
        val current = pinned()
        val nowPinned = category !in current

        write(keyPinned, if (nowPinned) current + category else current - category)
        return nowPinned
    }

    /**
     * Aplica ocultas y fijadas: primero las fijadas en su orden, después el resto
     * tal y como venían (ya ordenadas alfabéticamente por quien llama).
     */
    fun arrange(categories: List<String>): List<String> {
        val hidden = hidden()
        val visible = categories.filterNot { it in hidden }
        if (visible.isEmpty()) return visible

        val pinned = pinned()
        if (pinned.isEmpty()) return visible

        val first = pinned.filter { it in visible }
        return first + visible.filterNot { it in first }
    }

    private fun read(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun write(key: String, values: List<String>) {
        prefs.edit().putString(key, JSONArray(values).toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "IptvCategories"
    }
}
