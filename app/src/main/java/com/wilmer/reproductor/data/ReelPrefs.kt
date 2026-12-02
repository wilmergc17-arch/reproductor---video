package com.wilmer.reproductor.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lo que el usuario cambió a mano en Reels: videos agregados o quitados (por encima de la
 * regla de duración) y favoritos. Se guarda por dirección del video.
 */
data class ReelMarks(
    val added: Set<String> = emptySet(),
    val removed: Set<String> = emptySet(),
    val favorites: Set<String> = emptySet(),
    /**
     * Carpetas conectadas a Reels (por ejemplo la del atajo R Download): todo video dentro de
     * ellas o de sus subcarpetas entra a Reels sin importar su duración.
     */
    val folders: Set<String> = emptySet(),
) {
    /** autoReel: si el clasificador ya lo considera reel (menos de 10 minutos). */
    fun inReels(uri: String, autoReel: Boolean, folderPath: String = ""): Boolean =
        uri in added || ((autoReel || inReelFolder(folderPath)) && uri !in removed)

    /** Si la carpeta (o una carpeta que la contiene) está conectada a Reels. */
    fun inReelFolder(folderPath: String): Boolean =
        folderPath.isNotEmpty() && folders.any { folderPath.startsWith(it, ignoreCase = true) }

    /** Si esta carpeta exacta está conectada a Reels. */
    fun isReelFolder(folderPath: String): Boolean = folderPath in folders

    fun isFavorite(uri: String): Boolean = uri in favorites
}

class ReelPrefs private constructor(context: Context) {

    private val prefs = context.getSharedPreferences("reels", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<ReelMarks> = _state.asStateFlow()

    fun addToReels(uris: Collection<String>) = change { it.copy(added = it.added + uris, removed = it.removed - uris.toSet()) }

    fun removeFromReels(uris: Collection<String>) =
        change { it.copy(added = it.added - uris.toSet(), removed = it.removed + uris) }

    /** Devuelve true si quedó como favorito. */
    fun toggleFavorite(uri: String): Boolean {
        val now = uri !in _state.value.favorites
        change { it.copy(favorites = if (now) it.favorites + uri else it.favorites - uri) }
        return now
    }

    fun setFavorite(uris: Collection<String>, favorite: Boolean) =
        change { it.copy(favorites = if (favorite) it.favorites + uris else it.favorites - uris.toSet()) }

    fun setReelFolder(folderPath: String, connected: Boolean) =
        change { it.copy(folders = if (connected) it.folders + folderPath else it.folders - folderPath) }

    private fun change(f: (ReelMarks) -> ReelMarks) {
        val next = f(_state.value)
        _state.value = next
        prefs.edit()
            .putStringSet("agregados", next.added)
            .putStringSet("quitados", next.removed)
            .putStringSet("favoritos", next.favorites)
            .putStringSet("carpetas", next.folders)
            .apply()
    }

    private fun read() = ReelMarks(
        added = prefs.getStringSet("agregados", null)?.toSet().orEmpty(),
        removed = prefs.getStringSet("quitados", null)?.toSet().orEmpty(),
        favorites = prefs.getStringSet("favoritos", null)?.toSet().orEmpty(),
        folders = prefs.getStringSet("carpetas", null)?.toSet().orEmpty(),
    )

    companion object {
        @Volatile private var instance: ReelPrefs? = null

        fun get(context: Context): ReelPrefs =
            instance ?: synchronized(this) {
                instance ?: ReelPrefs(context.applicationContext).also { instance = it }
            }
    }
}
