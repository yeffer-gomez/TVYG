package com.example.tvyg

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.tvyg.m3u.Playlist
import com.example.tvyg.m3u.Section
import com.example.tvyg.parental.ParentalControl
import com.example.tvyg.parental.ParentalPinDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Gestión de las listas de una sección: elegir, añadir (M3U por enlace, cuenta
 * Xtream o fichero del dispositivo), refrescar, ocultar categorías y borrar.
 *
 * Está fuera de las actividades porque no depende del layout de ninguna: solo
 * del catálogo y de un ancla donde colgar el menú. Así la rejilla de películas y
 * la pantalla de TV en vivo ofrecen exactamente las mismas opciones sin tener el
 * código escrito dos veces.
 *
 * Debe construirse en `onCreate` o como campo: `registerForActivityResult` exige
 * registrarse antes de que el ciclo de vida llegue a STARTED.
 */
class PlaylistManagerDelegate(
    private val activity: AppCompatActivity,
    private val catalog: ChannelCatalog,
    private val host: Host,
    /** Si la pantalla no tiene chip de recientes, el menú se lo ofrece. */
    private val supportsRecents: Boolean = false
) {

    /** Lo que la pantalla tiene que hacer cuando algo cambia. */
    interface Host {
        /** Se añadió o se borró una lista: hay que releerlas y recargar. */
        fun onPlaylistsChanged()

        /** El usuario eligió otra lista de las guardadas. */
        fun onPlaylistSelected(index: Int)

        fun onRefreshRequested()

        /** Cambió el conjunto de ocultas o fijadas: recalcular chips sin descargar. */
        fun onCategoryOrderChanged()

        /**
         * Mostrar los canales vistos recientemente. La rejilla los tiene en un
         * chip propio, así que no lo implementa y la entrada del menú se oculta;
         * TV en vivo, cuyas pestañas no dejan sitio para ese chip, sí.
         */
        fun onRecentsRequested(): Boolean = false
    }

    /** Selector del sistema para añadir una lista guardada en el dispositivo. */
    private val pickPlaylistFile = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { addPlaylistFromFile(it) } }

    /** Menú del icono de la barra: acciones de listas sin ocupar sitio arriba. */
    fun showMenu(anchor: View) {
        PopupMenu(activity, anchor).apply {
            menuInflater.inflate(R.menu.main_actions, menu)
            val playlist = catalog.selectedPlaylist()
            menu.findItem(R.id.action_delete).isEnabled =
                playlist != null && !playlist.isXuperFamily && !catalog.repository.isDefault(playlist)
            menu.findItem(R.id.action_categories).isEnabled = catalog.categories.isNotEmpty()
            // La rejilla ya ofrece "Recientes" como chip: allí sobra en el menú.
            menu.findItem(R.id.action_recents).isVisible = supportsRecents
            menu.findItem(R.id.action_recents).isEnabled = !catalog.recents.isEmpty()
            // El +18 protegido existe en la lista de Xuper (TV en vivo).
            menu.findItem(R.id.action_parental).isVisible = catalog.section == Section.LIVE

            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_playlists -> showPlaylistPicker()
                    R.id.action_add_playlist -> showAddPlaylistChooser()
                    R.id.action_refresh -> host.onRefreshRequested()
                    R.id.action_recents -> host.onRecentsRequested()
                    R.id.action_categories -> showCategoriesDialog()
                    R.id.action_parental -> showParentalControl()
                    R.id.action_delete -> confirmDeleteSelected()
                }
                true
            }
        }.show()
    }

    fun showPlaylistPicker() {
        val playlists = catalog.playlists
        if (playlists.isEmpty()) {
            showAddPlaylistChooser()
            return
        }
        val names = playlists.map { it.name }.toTypedArray()

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.playlists)
            .setSingleChoiceItems(names, catalog.selectedIndex) { dialog, which ->
                dialog.dismiss()
                if (which != catalog.selectedIndex) host.onPlaylistSelected(which)
            }
            .setPositiveButton(R.string.add_playlist_title) { _, _ -> showAddPlaylistChooser() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Tres formas de añadir contenido: URL, cuenta Xtream o fichero del dispositivo. */
    fun showAddPlaylistChooser() {
        val options = arrayOf(
            activity.getString(R.string.add_source_url),
            activity.getString(R.string.add_source_xtream),
            activity.getString(R.string.add_source_file)
        )

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.add_playlist_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showAddUrlDialog()
                    1 -> showAddXtreamDialog()
                    else -> pickPlaylistFile.launch(MIME_TYPES)
                }
            }
            .show()
    }

    fun showCategoriesDialog() {
        val preferences = catalog.categoryPreferences ?: return
        val available = catalog.availableCategories()
        if (available.isEmpty()) return

        val hidden = preferences.hidden()
        val checked = available.map { it !in hidden }.toBooleanArray()

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.categories_title)
            .setMultiChoiceItems(available.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                preferences.setHidden(
                    available.filterIndexed { index, _ -> !checked[index] }.toSet()
                )
                host.onCategoryOrderChanged()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Ajustes del PIN parental. Sin PIN configurado se crea; con PIN hay que
     * introducirlo antes de poder cambiarlo, quitarlo o volver a bloquear.
     */
    private fun showParentalControl() {
        val parental = ParentalControl.get(activity)

        if (!parental.hasPin) {
            ParentalPinDialog.create(
                context = activity,
                title = activity.getString(R.string.parental_create_title),
                message = activity.getString(R.string.parental_create_message)
            ) { pin ->
                parental.setPin(pin)
                Toast.makeText(activity, R.string.parental_pin_saved, Toast.LENGTH_SHORT).show()
                host.onCategoryOrderChanged()
            }
            return
        }

        ParentalPinDialog.verify(
            context = activity,
            parental = parental,
            onVerified = { showParentalOptions(parental) },
            unlockOnSuccess = false
        )
    }

    private fun showParentalOptions(parental: ParentalControl) {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (parental.isUnlocked) {
            labels += activity.getString(R.string.parental_lock_now)
            actions += {
                parental.lock()
                Toast.makeText(activity, R.string.parental_locked, Toast.LENGTH_SHORT).show()
                host.onCategoryOrderChanged()
            }
        }

        labels += activity.getString(R.string.parental_change_pin)
        actions += {
            ParentalPinDialog.create(
                context = activity,
                title = activity.getString(R.string.parental_new_pin_title),
                message = activity.getString(R.string.parental_new_pin_message)
            ) { pin ->
                parental.setPin(pin)
                Toast.makeText(activity, R.string.parental_pin_saved, Toast.LENGTH_SHORT).show()
            }
        }

        labels += activity.getString(R.string.parental_remove_pin)
        actions += {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.parental_remove_pin)
                .setMessage(R.string.parental_remove_confirm)
                .setPositiveButton(R.string.parental_remove) { _, _ ->
                    parental.clearPin()
                    Toast.makeText(activity, R.string.parental_pin_removed, Toast.LENGTH_SHORT).show()
                    host.onCategoryOrderChanged()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.parental_title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun confirmDeleteSelected() {
        val playlist = catalog.selectedPlaylist() ?: return
        if (playlist.isXuperFamily) return
        if (catalog.repository.isDefault(playlist)) {
            Toast.makeText(activity, R.string.cannot_delete_default, Toast.LENGTH_SHORT).show()
            return
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.delete_playlist)
            .setMessage(activity.getString(R.string.delete_playlist_confirm, playlist.name))
            .setPositiveButton(R.string.delete_playlist) { _, _ ->
                catalog.repository.removePlaylist(playlist)
                catalog.selectedIndex = 0
                host.onPlaylistsChanged()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Pulsación larga sobre un chip de categoría: lo fija al principio o lo suelta. */
    fun togglePinnedCategory(category: String) {
        val preferences = catalog.categoryPreferences ?: return

        val pinned = preferences.togglePinned(category)
        Toast.makeText(
            activity,
            activity.getString(
                if (pinned) R.string.category_pinned else R.string.category_unpinned,
                category
            ),
            Toast.LENGTH_SHORT
        ).show()

        host.onCategoryOrderChanged()
    }

    // ------------------------------------------------------------- Diálogos

    private fun showAddUrlDialog() {
        val view = activity.layoutInflater.inflate(R.layout.dialog_add_playlist, null)
        val nameEditText = view.findViewById<EditText>(R.id.playlistNameEditText)
        val urlEditText = view.findViewById<EditText>(R.id.playlistUrlEditText)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.add_playlist_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val url = urlEditText.text.toString().trim()
                val name = nameEditText.text.toString().trim().ifEmpty { defaultNameFor(url) }

                if (!isValidUrl(url)) {
                    Toast.makeText(activity, R.string.invalid_url, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                usePlaylist(catalog.repository.newM3uPlaylist(name, url))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAddXtreamDialog() {
        val view = activity.layoutInflater.inflate(R.layout.dialog_add_xtream, null)
        val nameEditText = view.findViewById<EditText>(R.id.xtreamNameEditText)
        val hostEditText = view.findViewById<EditText>(R.id.xtreamHostEditText)
        val userEditText = view.findViewById<EditText>(R.id.xtreamUserEditText)
        val passwordEditText = view.findViewById<EditText>(R.id.xtreamPasswordEditText)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.add_source_xtream)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val host = hostEditText.text.toString().trim()
                val user = userEditText.text.toString().trim()
                val password = passwordEditText.text.toString().trim()

                if (host.isEmpty() || user.isEmpty() || password.isEmpty()) {
                    Toast.makeText(activity, R.string.xtream_incomplete, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }

                val name = nameEditText.text.toString().trim().ifEmpty { defaultNameFor(host) }
                usePlaylist(catalog.repository.newXtreamPlaylist(name, host, user, password))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * El permiso se toma como persistente para poder releer el fichero en los
     * refrescos posteriores, no solo en el momento de elegirlo.
     */
    private fun addPlaylistFromFile(uri: Uri) {
        val persisted = runCatching {
            activity.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }.isSuccess
        if (!persisted) {
            Toast.makeText(activity, R.string.file_permission_failed, Toast.LENGTH_LONG).show()
        }

        val name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            .ifEmpty { activity.getString(R.string.local_playlist) }
        usePlaylist(catalog.repository.newM3uPlaylist(name, uri.toString()))
    }

    /** Guarda la lista, la deja seleccionada y avisa para que se cargue. */
    private fun usePlaylist(playlist: Playlist) {
        val saved = catalog.repository.addPlaylist(playlist)
        catalog.repository.clearCache(saved)
        catalog.repository.setSelectedPlaylistId(saved.id)

        host.onPlaylistsChanged()
    }

    private fun defaultNameFor(url: String): String =
        runCatching { java.net.URL(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url

    private fun isValidUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private companion object {
        val MIME_TYPES = arrayOf("audio/x-mpegurl", "application/x-mpegurl", "*/*")
    }
}
