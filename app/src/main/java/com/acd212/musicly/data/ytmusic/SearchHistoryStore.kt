package com.acd212.musicly.data.ytmusic

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException

/**
 * Búsquedas de texto recientes del buscador de YouTube Music, en un
 * SharedPreferences propio (mismo patrón que `CloudSettings`): array JSON de
 * textos, las más recientes primero y sin duplicados (sin distinguir
 * mayúsculas). Máximo [MAX_ENTRIES]; al superarlo se descartan las más viejas.
 *
 * El almacén no decide qué es una búsqueda válida: admite textos ya recortados
 * y no vacíos tal cual se los pasa [add]. Que no se guarden enlaces pegados ni
 * consultas vacías lo decide el llamador (el ViewModel), que solo añade
 * consultas de texto enviadas.
 */
class SearchHistoryStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Búsquedas recientes, de la más reciente a la más antigua. */
    @Synchronized
    fun recent(): List<String> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val entries = mutableListOf<String>()
            for (index in 0 until array.length()) {
                val value = array.optString(index).trim()
                if (value.isNotEmpty() && entries.none { it.equals(value, ignoreCase = true) }) {
                    entries += value
                }
            }
            entries.take(MAX_ENTRIES)
        } catch (e: JSONException) {
            emptyList()
        }
    }

    /** Añade [query] al principio; si ya existía, se mueve ahí con el texto nuevo. */
    @Synchronized
    fun add(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val updated = listOf(clean) +
            recent().filterNot { it.equals(clean, ignoreCase = true) }
        save(updated.take(MAX_ENTRIES))
    }

    /** Elimina [query] del historial, sin distinguir mayúsculas. */
    @Synchronized
    fun remove(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        save(recent().filterNot { it.equals(clean, ignoreCase = true) })
    }

    /** Borra todas las búsquedas recientes. */
    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    /**
     * Sugerencias para el texto que se está escribiendo: primero las que
     * empiezan por [input] y después las que lo contienen, conservando en ambos
     * grupos el orden de antigüedad. Con el campo vacío devuelve todo el historial.
     */
    @Synchronized
    fun suggestionsFor(input: String): List<String> {
        val all = recent()
        val query = input.trim()
        if (query.isEmpty()) return all
        val lowered = query.lowercase()
        val prefixed = all.filter { it.lowercase().startsWith(lowered) }
        val contained = all.filter {
            val candidate = it.lowercase()
            !candidate.startsWith(lowered) && candidate.contains(lowered)
        }
        return prefixed + contained
    }

    private fun save(entries: List<String>) {
        prefs.edit().putString(KEY_HISTORY, JSONArray(entries).toString()).apply()
    }

    companion object {
        const val MAX_ENTRIES = 15
        private const val PREFS_NAME = "musicly_search_history"
        private const val KEY_HISTORY = "search_history"
    }
}
