package com.example.tvyg

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.TrackSelectionDialogBuilder
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.tvyg.databinding.ActivityLiveTvBinding
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.Section
import com.example.tvyg.parental.ParentalControl
import com.example.tvyg.parental.ParentalPinDialog
import com.example.tvyg.player.ChannelPlayer
import com.example.tvyg.xuper.XuperPlugin
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuperpro.XuperProPlugin
import com.example.tvyg.xuperpro.XuperProProtocol
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TV en vivo: un mini reproductor arriba y la lista de canales debajo, para
 * poder zapear sin salir de la pantalla.
 *
 * Comparte con la rejilla de películas y series toda la tubería de contenido
 * ([ChannelCatalog]) y la gestión de listas ([PlaylistManagerDelegate]); lo
 * propio de aquí es el reproductor incrustado y la lista en filas.
 */
@OptIn(UnstableApi::class)
class LiveTvActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLiveTvBinding
    private lateinit var catalog: ChannelCatalog
    private lateinit var playlistManager: PlaylistManagerDelegate
    private lateinit var channelAdapter: ChannelRowAdapter
    private lateinit var categoryAdapter: LiveTvCategoryAdapter
    private lateinit var skeletonAdapter: SkeletonAdapter

    private val player by lazy { ChannelPlayer(this, isVod = false) }
    private val xuper by lazy { XuperPlugin(this) }
    private val xuperPro by lazy { XuperProPlugin(this) }
    private val parental by lazy { ParentalControl.get(this) }

    private var selectedCategory = CHIP_ALL
    /** Nombre de la categoría elegida; el orden cambia al llegar más columnas de Xuper. */
    private var selectedCategoryName: String? = null
    private var showingRecents = false

    /** Canal en el mini reproductor. Sobrevive a onStop para reengancharlo. */
    private var playingChannel: M3uChannel? = null
    private var muted = false
    private var streamInfoVisible = false

    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var epgJob: Job? = null
    private var xuperEnrichJob: Job? = null
    private var xuperResolveJob: Job? = null

    /** URLs ya intentadas para el canal actual, para no repetirlas al buscar alternativas. */
    private val triedUrls = mutableSetOf<String>()
    private var altRetryCount = 0

    private val handler = Handler(Looper.getMainLooper())
    private val autoHideControls = Runnable { setControlsVisible(false) }
    private val streamInfoUpdater = object : Runnable {
        override fun run() {
            updateStreamInfo()
            handler.postDelayed(this, STREAM_INFO_REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityLiveTvBinding.inflate(layoutInflater)
        setContentView(binding.root)

        catalog = ChannelCatalog(this, Section.LIVE)
        playlistManager = PlaylistManagerDelegate(
            activity = this,
            catalog = catalog,
            host = ManagerHost(),
            // Aquí las pestañas ocupan el sitio del chip de recientes.
            supportsRecents = true
        )

        muted = savedInstanceState?.getBoolean(STATE_MUTED) ?: false
        pendingChannelUrl = savedInstanceState?.getString(STATE_CHANNEL_URL)

        applyWindowInsets()
        setupTabs()
        setupLists()
        setupTopBar()
        setupPlayerControls()
        adaptToTelevision()

        loadPlaylists()
    }

    /** URL que había sonando antes de que el sistema recreara la pantalla. */
    private var pendingChannelUrl: String? = null

    override fun onStart() {
        super.onStart()
        attachPlayer()
    }

    /**
     * Favoritos y recientes se comparten con el reproductor a pantalla completa:
     * al volver de él hay que repintar y, si allí se cambió de canal, seguirlo.
     */
    override fun onResume() {
        super.onResume()
        if (catalog.allChannels.isEmpty()) return

        val visible = catalog.visibleChannels(parental.isUnlocked)
        val lastSeen = catalog.recents.filter(visible).firstOrNull()
        if (lastSeen != null && lastSeen.url != playingChannel?.url) {
            selectChannel(lastSeen, record = false)
        } else {
            scheduleFilter(delayMs = 0, focusFirstItem = false)
        }
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_MUTED, muted)
        playingChannel?.url?.let { outState.putString(STATE_CHANNEL_URL, it) }
    }

    override fun onBackPressed() {
        // La lupa se cierra antes de salir de la pantalla.
        if (binding.searchField.isVisible) {
            collapseSearch()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ------------------------------------------------------------ Montaje

    /**
     * El contenido empieza justo bajo el inset del sistema: la barra superior
     * recibe el de arriba y la lista el de la barra de navegación.
     *
     * El inset se SUMA al margen que trae el layout en vez de sustituirlo. En un
     * televisor los insets son 0 y, si se sustituyese, la barra acabaría pegada
     * al borde de la pantalla, dentro de la zona que se come el overscan.
     */
    private fun applyWindowInsets() {
        val topBarPaddingTop = binding.topBar.paddingTop

        ViewCompat.setOnApplyWindowInsetsListener(binding.topBar) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                topBarPaddingTop + systemBars.top,
                view.paddingRight,
                view.paddingBottom
            )
            insets
        }
        val listPaddingBottom = binding.channelRecyclerView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.channelRecyclerView) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                view.paddingTop,
                view.paddingRight,
                listPaddingBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupTabs() {
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.tab_category))
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.tab_favorites))

        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                // Los chips solo tienen sentido dentro de "Categoría".
                binding.categoryRecyclerView.isVisible = tab.position == TAB_CATEGORY
                scheduleFilter(delayMs = 0, focusFirstItem = true)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun setupLists() {
        channelAdapter = ChannelRowAdapter(
            onPlay = { channel -> selectChannel(channel) },
            onOpenFullscreen = { channel -> openFullscreen(channel) },
            onToggleFavorite = { channel -> toggleFavorite(channel) }
        )
        binding.channelRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.channelRecyclerView.adapter = channelAdapter

        skeletonAdapter = SkeletonAdapter(itemLayout = R.layout.item_live_channel_row_skeleton)
        binding.skeletonRecyclerView?.layoutManager = LinearLayoutManager(this)
        binding.skeletonRecyclerView?.adapter = skeletonAdapter

        categoryAdapter = LiveTvCategoryAdapter(
            onSelected = { position -> selectCategoryWithPin(position) },
            onLongPress = { position -> togglePinnedCategory(position) }
        )
        binding.categoryRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.categoryRecyclerView.adapter = categoryAdapter
    }

    private fun setupTopBar() {
        binding.menuButton.setOnClickListener { playlistManager.showMenu(it) }
        binding.searchButton.setOnClickListener { expandSearch() }
        binding.clearSearchButton.setOnClickListener {
            if (binding.searchEditText.text.isNullOrEmpty()) {
                collapseSearch()
            } else {
                binding.searchEditText.text = null
            }
        }
        binding.retryButton.setOnClickListener { loadSelected(forceDownload = true) }

        binding.searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                scheduleFilter(delayMs = SEARCH_DEBOUNCE_MS, focusFirstItem = false)
            }
        })
    }

    /**
     * En TV manda el mando: no hay forma de "tocar el vídeo" para sacar los
     * controles, así que se quedan siempre a la vista y el foco entra en la lista
     * en lugar de en el buscador, que abriría el teclado en pantalla.
     */
    private fun adaptToTelevision() {
        if (!isTelevision()) {
            // Se muestran al entrar y se retiran solos: si arrancaran ocultos,
            // nada indicaría que el vídeo responde al toque.
            setControlsVisible(true)
            return
        }

        binding.playerTouchInterceptor.visibility = View.GONE
        setControlsVisible(true)
        focusFirstItemOnTelevision(hasItems = true)
    }

    // ---------------------------------------------------- Mini reproductor

    private fun setupPlayerControls() {
        binding.playerTouchInterceptor.setOnClickListener {
            setControlsVisible(!binding.playerTopOverlay.isVisible)
        }

        binding.shareButton.setOnClickListener { shareCurrentChannel() }
        binding.infoButton.setOnClickListener { toggleStreamInfo() }
        binding.qualityBadge.setOnClickListener { showVideoQualityDialog() }
        binding.favoriteButton.setOnClickListener {
            playingChannel?.let { toggleFavorite(it) }
        }
        binding.muteButton.setOnClickListener { toggleMute() }
        binding.fullscreenButton.setOnClickListener {
            playingChannel?.let { openFullscreen(it) }
        }
    }

    private fun attachPlayer() {
        val exo = player.create()
        binding.video.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                binding.playerProgress.isVisible = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    binding.playerPlaceholder.visibility = View.GONE
                    // Fade in suave cuando el stream nuevo está listo.
                    binding.video.animate().alpha(1f).setDuration(FADE_IN_MS).start()
                }
                // Un directo que "termina" es un directo que se ha caído.
                if (state == Player.STATE_ENDED) restartPlayback()
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                updateQualityBadge()
            }

            override fun onPlayerError(error: PlaybackException) {
                val channel = playingChannel ?: return@onPlayerError
                triedUrls.add(channel.url)

                if (altRetryCount < MAX_ALT_RETRIES) {
                    val next = ChannelAlternatives.nextAlternative(channel, catalog.allChannels, triedUrls)
                    if (next != null) {
                        altRetryCount++
                        Toast.makeText(
                            this@LiveTvActivity,
                            getString(R.string.trying_alternative, next.name),
                            Toast.LENGTH_SHORT
                        ).show()
                        playingChannel = next
                        startPlayback(next)
                        return@onPlayerError
                    }
                }
                showPlaybackError()
            }
        })

        exo.volume = if (muted) 0f else 1f
        binding.muteButton.setImageResource(
            if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
        )
        playingChannel?.let { startPlayback(it) }
    }

    private fun releasePlayer() {
        xuperResolveJob?.cancel()
        handler.removeCallbacks(streamInfoUpdater)
        handler.removeCallbacks(autoHideControls)
        player.release()
        binding.video.player = null
    }

    /** Pone un canal en el mini reproductor y marca su fila. */
    private fun selectChannel(channel: M3uChannel, record: Boolean = true) {
        if (record) catalog.recents.record(channel)

        playingChannel = channel
        triedUrls.clear()
        altRetryCount = 0
        updateFavoriteButton(channel)
        startPlayback(channel)

        // Repinta la fila azul; DiffUtil solo toca las dos que cambian de color.
        scheduleFilter(delayMs = 0, focusFirstItem = false)
        setControlsVisible(true)
    }

    private fun startPlayback(channel: M3uChannel) {
        if (player.exo == null) return

        xuperResolveJob?.cancel()
        binding.playerPlaceholder.visibility = View.GONE
        binding.playerPlaceholderText.setText(R.string.player_idle)
        binding.qualityBadge.visibility = View.GONE

        // Fade out antes de cambiar de canal para suavizar la transición.
        binding.video.animate().alpha(0f).setDuration(FADE_OUT_MS).start()

        player.channel = channel
        val liveCode = XuperProtocol.liveCode(channel.url)
        val proLiveCode = XuperProProtocol.liveCode(channel.url)
        if (liveCode == null && proLiveCode == null) {
            player.play(
                url = channel.url,
                title = channel.name.ifBlank { getString(R.string.now_playing_fallback) },
                station = catalog.playlistTitle()
            )
            return
        }

        // El CDN exige una firma nueva por emisión. Se resuelve fuera del hilo
        // principal y se pasan sus cabeceras sin cambiar la URL estable del canal.
        binding.playerPlaceholder.visibility = View.VISIBLE
        binding.playerPlaceholderText.text = getString(
            R.string.status_loading,
            getString(
                if (proLiveCode != null) R.string.xuper_pro_source_label
                else R.string.xuper_source_label
            )
        )
        xuperResolveJob = lifecycleScope.launch {
            val playable = try {
                withContext(Dispatchers.IO) {
                    if (proLiveCode != null) xuperPro.resolveLive(proLiveCode)
                    else xuper.resolveLive(liveCode!!)
                }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                Log.w("TvygXuper", "No se pudo abrir el directo ${proLiveCode ?: liveCode}", e)
                null
            }
            if (isFinishing || isDestroyed || playingChannel?.url != channel.url) return@launch
            if (playable == null) {
                showPlaybackError()
                return@launch
            }
            player.play(
                url = playable.url,
                title = channel.name.ifBlank { getString(R.string.now_playing_fallback) },
                station = catalog.playlistTitle(),
                headersOverride = playable.headers
            )
        }
    }

    /**
     * Un directo caído se reengancha una vez. Aquí no se insiste como en pantalla
     * completa: el usuario está viendo la lista y puede cambiar de canal.
     */
    private fun restartPlayback() {
        // Volver a resolver también refresca la firma si el token ha caducado.
        playingChannel?.let { startPlayback(it) }
    }

    private fun showPlaybackError() {
        binding.playerProgress.visibility = View.GONE
        binding.playerPlaceholder.visibility = View.VISIBLE
        binding.playerPlaceholderText.setText(R.string.playback_error)
    }

    private fun openFullscreen(channel: M3uChannel) {
        // Se suelta el reproductor ANTES de arrancar el otro: si no, durante la
        // transición habría dos decodificando el mismo stream y peleándose por
        // el foco de audio.
        releasePlayer()
        playingChannel = channel
        catalog.recents.record(channel)

        val intent = Intent(this, ActivityMediaPlayer::class.java)
        intent.putExtra(ActivityMediaPlayer.EXTRA_URL, channel.url)
        intent.putExtra(ActivityMediaPlayer.EXTRA_NAME, channel.name)
        intent.putExtra(ActivityMediaPlayer.EXTRA_SECTION, Section.LIVE.key)
        startActivity(intent)
    }

    // ----------------------------------------------- Controles del overlay

    private fun setControlsVisible(visible: Boolean) {
        binding.playerTopOverlay.isVisible = visible
        binding.playerBottomOverlay.isVisible = visible

        handler.removeCallbacks(autoHideControls)
        if (visible && !isTelevision()) {
            handler.postDelayed(autoHideControls, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun shareCurrentChannel() {
        val channel = playingChannel ?: return

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "${channel.name}\n${channel.url}")
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share_channel)))
    }

    private fun toggleMute() {
        muted = !muted
        player.exo?.volume = if (muted) 0f else 1f

        binding.muteButton.setImageResource(
            if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
        )
        binding.muteButton.contentDescription =
            getString(if (muted) R.string.unmute else R.string.mute)
    }

    /** La etiqueta lleva la altura real del vídeo: "480P", "1080P"… */
    private fun updateQualityBadge() {
        val height = player.videoHeight
        binding.qualityBadge.isVisible = height > 0
        if (height > 0) {
            binding.qualityBadge.text = getString(R.string.quality_badge, height)
        }
    }

    private fun showVideoQualityDialog() {
        val exo = player.exo ?: return

        val hasAlternatives = exo.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO }
            .sumOf { it.length } > 1
        if (!hasAlternatives) {
            Toast.makeText(this, R.string.no_video_qualities, Toast.LENGTH_SHORT).show()
            return
        }

        TrackSelectionDialogBuilder(
            this,
            getString(R.string.video_quality),
            exo,
            C.TRACK_TYPE_VIDEO
        ).build().show()
    }

    /** Resolución, bitrate y códec del stream, refrescados cada segundo. */
    private fun toggleStreamInfo() {
        streamInfoVisible = !streamInfoVisible
        binding.streamInfoText.isVisible = streamInfoVisible

        handler.removeCallbacks(streamInfoUpdater)
        if (streamInfoVisible) handler.post(streamInfoUpdater)
    }

    private fun updateStreamInfo() {
        val exo = player.exo
        if (exo == null) {
            binding.streamInfoText.setText(R.string.stream_info_unavailable)
            return
        }

        val lines = listOfNotNull(
            exo.videoFormat?.let { getString(R.string.stream_info_video, describe(it)) },
            exo.audioFormat?.let { getString(R.string.stream_info_audio, describe(it)) }
        )
        binding.streamInfoText.text = lines.joinToString("\n")
            .ifEmpty { getString(R.string.stream_info_unavailable) }
    }

    private fun describe(format: Format): String = listOfNotNull(
        format.sampleMimeType,
        if (format.width > 0 && format.height > 0) {
            getString(R.string.stream_info_resolution, format.width, format.height)
        } else {
            null
        },
        format.bitrate.takeIf { it > 0 }
            ?.let { getString(R.string.stream_info_bitrate, it / 1000) }
    ).joinToString(" · ")

    // ---------------------------------------------------------- Búsqueda

    /**
     * Al buscar, el campo se queda con la barra entera: el título, la lupa y el
     * menú se apartan. Compartir el sitio con ellos dejaba un hueco donde no
     * cabía ni el nombre de un canal.
     */
    private fun expandSearch() {
        binding.screenTitle.visibility = View.GONE
        binding.searchButton.visibility = View.GONE
        binding.menuButton.visibility = View.GONE
        binding.searchField.visibility = View.VISIBLE
        binding.searchEditText.requestFocus()

        // Con mando, el teclado en pantalla ya sale al enfocar el campo; forzarlo
        // en TV lo abriría dos veces.
        if (!isTelevision()) {
            WindowInsetsControllerCompat(window, binding.searchEditText)
                .show(WindowInsetsCompat.Type.ime())
        }
    }

    private fun collapseSearch() {
        binding.searchEditText.text = null
        binding.searchField.visibility = View.GONE
        binding.screenTitle.visibility = View.VISIBLE
        binding.searchButton.visibility = View.VISIBLE
        binding.menuButton.visibility = View.VISIBLE
        binding.searchButton.requestFocus()

        WindowInsetsControllerCompat(window, binding.searchEditText)
            .hide(WindowInsetsCompat.Type.ime())
    }

    // ------------------------------------------------------------ Listas

    /** Lo que el gestor de listas necesita avisar cuando algo cambia. */
    private inner class ManagerHost : PlaylistManagerDelegate.Host {
        override fun onPlaylistsChanged() = loadPlaylists()

        override fun onPlaylistSelected(index: Int) {
            catalog.selectedIndex = index
            catalog.repository.setSelectedPlaylistId(catalog.selectedPlaylist()?.id)
            loadSelected(forceDownload = false)
        }

        override fun onRefreshRequested() = loadSelected(forceDownload = true)

        override fun onCategoryOrderChanged() = reapplyCategoryOrder()

        override fun onRecentsRequested(): Boolean {
            showingRecents = true
            binding.tabs.getTabAt(TAB_CATEGORY)?.select()
            scheduleFilter(delayMs = 0, focusFirstItem = true)
            return true
        }
    }

    private fun loadPlaylists() {
        catalog.refreshPlaylists()
        loadSelected(forceDownload = false)
    }

    private fun loadSelected(forceDownload: Boolean) {
        loadJob?.cancel()
        filterJob?.cancel()
        // Una guía a medio cargar es de la lista anterior y ya no sirve.
        epgJob?.cancel()
        // Las categorías de Xuper se completan en segundo plano: si el usuario
        // cambia de lista, el barrido pendiente ya no pinta nada.
        xuperEnrichJob?.cancel()

        val playlist = catalog.selectedPlaylist()
        if (playlist == null) {
            setLoading(false)
            hideStatus()
            clearChannels()
            showEmptyState(
                getString(R.string.no_playlists),
                getString(R.string.no_playlists_hint),
                showRetry = false
            )
            return
        }

        catalog.bindPreferences(playlist)

        loadJob = lifecycleScope.launch {
            setLoading(true)
            showStatus(getString(R.string.status_loading, playlist.name))
            try {
                // Sin red y sin caché no tiene sentido esperar los 20 s del timeout.
                // Xuper no usa la caché de listas IPTV: se deja intentar por si su
                // catálogo ya está en memoria.
                if (!playlist.isXuperFamily && !hasNetwork() && !playlist.isLocalFile &&
                    catalog.readCache(playlist) == null
                ) {
                    clearChannels()
                    showEmptyState(
                        getString(R.string.no_connection),
                        getString(R.string.no_connection_hint),
                        showRetry = true,
                        illustration = R.drawable.ic_empty_no_connection
                    )
                    showStatus(getString(R.string.no_connection))
                    return@launch
                }

                val loaded = when {
                    playlist.isXuper -> catalog.loadXuperLive(forceDownload)
                    playlist.isXuperPro -> catalog.loadXuperProLive(forceDownload)
                    else -> catalog.load(playlist, forceDownload)
                }
                showChannels()
                loadGuide(playlist.id, loaded.epgUrl)

                if (catalog.allChannels.isEmpty()) {
                    showEmptyState(
                        getString(R.string.status_empty),
                        getString(R.string.empty_check_url),
                        showRetry = true
                    )
                } else {
                    startInitialChannel()
                    // Las categorías de Xuper llegan después; la lista ya es usable.
                    if (playlist.isXuperFamily) enrichXuperCategories()
                }
            } catch (e: Exception) {
                clearChannels()
                val detail = when (e) {
                    is com.example.tvyg.xuper.XuperException -> {
                        if (e.code == "portal200001") {
                            "${getString(R.string.error_title)}\nXuper: versión del cliente rechazada por el servidor (${e.code})."
                        } else {
                            e.message ?: getString(R.string.error_unknown)
                        }
                    }
                    is com.example.tvyg.xuperpro.XuperProException -> {
                        if (e.code == "portal200001") {
                            "${getString(R.string.error_title)}\nXuper Pro: versión del cliente rechazada por el servidor (${e.code})."
                        } else {
                            e.message
                        }
                    }
                    else -> e.message ?: getString(R.string.error_unknown)
                }
                showEmptyState(
                    getString(R.string.error_title),
                    detail,
                    showRetry = true,
                    illustration = R.drawable.ic_empty_error
                )
                showStatus(getString(R.string.status_error_short))
            } finally {
                setLoading(false)
            }
        }
    }

    /**
     * Las categorías de Xuper exigen recorrer las 37 columnas del portal
     * (~30 s), así que se rellenan en segundo plano y el menú lateral crece
     * conforme llegan. La primera apertura es rápida; las siguientes leen el
     * catálogo guardado y aparecen ya completas.
     */
    private fun enrichXuperCategories() {
        xuperEnrichJob?.cancel()
        val isPro = catalog.selectedPlaylist()?.isXuperPro == true
        xuperEnrichJob = lifecycleScope.launch {
            var lastRefresh = 0L
            try {
                val onProgress: (List<M3uChannel>) -> Unit = {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastRefresh >= XUPER_CHIPS_REFRESH_MS) {
                        lastRefresh = now
                        refreshXuperCategories()
                    }
                }
                if (isPro) catalog.enrichXuperProLive(onProgress)
                else catalog.enrichXuperLive(onProgress)
                refreshXuperCategories()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("TvygXuper", "No se pudieron cargar las categorías de Xuper", e)
            }
        }
    }

    /** Repinta el menú lateral sin cambiar de lista ni interrumpir el canal actual. */
    private fun refreshXuperCategories() {
        if (catalog.selectedPlaylist()?.isXuperFamily != true) return
        if (catalog.categories.isEmpty()) return

        val sidebar = binding.categoryRecyclerView
        // El orden cambia por popularidad, así que tras el repintado se devuelve
        // el foco al mismo chip (por nombre) para no romper la navegación D-pad.
        val hadFocus = sidebar.hasFocus()
        val focusedPosition = sidebar.focusedChild
            ?.let { sidebar.getChildAdapterPosition(it) }
            ?: RecyclerView.NO_POSITION
        val focusedName = catalog.categories.getOrNull(focusedPosition - FIXED_CHIPS)

        // Si la categoría elegida sigue existiendo se conserva; si desapareció,
        // se vuelve a «Todo» en lugar de enseñar una lista vacía.
        val position = selectedCategoryName
            ?.let { name -> catalog.categories.indexOf(name) }
            ?.takeIf { it >= 0 }
            ?.plus(FIXED_CHIPS)
        selectedCategory = position ?: CHIP_ALL
        if (position == null) selectedCategoryName = null

        val chips = listOf(
            getString(R.string.all_categories_count, catalog.visibleChannelCount(parental.isUnlocked))
        )
        categoryAdapter.submit(chips + catalog.categories, selectedCategory)
        scheduleFilter(delayMs = 0, focusFirstItem = false)

        if (hadFocus) {
            val target = if (focusedName != null) {
                catalog.categories.indexOf(focusedName)
                    .takeIf { it >= 0 }?.plus(FIXED_CHIPS)
                    ?: CHIP_ALL
            } else {
                focusedPosition.coerceIn(CHIP_ALL, chips.lastIndex)
            }
            sidebar.post {
                val holder = sidebar.findViewHolderForAdapterPosition(target)
                if (holder != null) {
                    holder.itemView.requestFocus()
                } else {
                    // El chip quedó fuera de pantalla tras el reordenado.
                    sidebar.scrollToPosition(target)
                    sidebar.post {
                        sidebar.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                    }
                }
            }
        }
    }

    private suspend fun showChannels() {
        selectedCategory = CHIP_ALL
        selectedCategoryName = null
        showingRecents = false
        submitChips()

        binding.searchEditText.hint = getString(R.string.search_in, catalog.playlistTitle())
        hideStatus()

        applyFilters(focusFirstItem = true)
    }

    /**
     * Con qué canal arranca la pantalla: el último visto, para retomar donde se
     * dejó, y el primero de la lista la primera vez.
     */
    private fun startInitialChannel() {
        if (playingChannel != null) return

        val channels = catalog.visibleChannels(parental.isUnlocked)
        val restored = pendingChannelUrl?.let { url -> channels.firstOrNull { it.url == url } }
        pendingChannelUrl = null

        val initial = restored
            ?: catalog.recents.filter(channels).firstOrNull()
            ?: channels.firstOrNull()
            ?: return

        // No cuenta como "visto": el usuario no lo ha elegido.
        selectChannel(initial, record = false)
    }

    /** Deja la pantalla vacía sin pasar por el filtrado, para los estados de error. */
    private fun clearChannels() {
        catalog.clear()
        categoryAdapter.submit(emptyList(), 0)
        channelAdapter.submitList(emptyList())
    }

    /** El primer chip lleva el total visible, así el contador no gasta una fila propia. */
    private fun submitChips() {
        val chips = listOf(
            getString(R.string.all_categories_count, catalog.visibleChannelCount(parental.isUnlocked))
        )
        categoryAdapter.submit(chips + catalog.categories, CHIP_ALL)
        binding.categoryRecyclerView.scrollToPosition(0)
    }

    /**
     * Va por libre: descargar y parsear un XMLTV lleva su tiempo y los canales ya
     * se están viendo. Cuando termina se repinta la lista y DiffUtil solo toca
     * las filas que ganan línea de programa.
     */
    private fun loadGuide(playlistId: String, epgUrl: String?) {
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            if (catalog.loadGuide(playlistId, epgUrl)) {
                scheduleFilter(delayMs = 0, focusFirstItem = false)
            }
        }
    }

    // --------------------------------------------------------- Filtrado

    /**
     * Filtrado con retardo: el buscador dispara en cada tecla y una lista IPTV
     * puede tener miles de canales, así que se espera a que el usuario pare de
     * escribir y el trabajo se hace fuera del hilo principal.
     */
    private fun scheduleFilter(delayMs: Long, focusFirstItem: Boolean) {
        filterJob?.cancel()
        filterJob = lifecycleScope.launch {
            if (delayMs > 0) delay(delayMs)
            applyFilters(focusFirstItem)
        }
    }

    private suspend fun applyFilters(focusFirstItem: Boolean) {
        val query = binding.searchEditText.text.toString().trim()
        val filter = currentFilter()
        val result = catalog.filter(query, filter, playingChannel?.url, parental.isUnlocked)

        channelAdapter.submitList(result.items) {
            if (focusFirstItem) focusFirstItemOnTelevision(result.items.isNotEmpty())
        }

        // El panel del reproductor recibe el subconjunto entero: allí se busca aparte.
        catalog.publishToPlayer(result.inFilter)

        when {
            result.items.isEmpty() && filter == ChannelFilter.Favorites && query.isEmpty() ->
                showEmptyState(
                    getString(R.string.no_favorites),
                    getString(R.string.no_favorites_hint),
                    showRetry = false,
                    illustration = R.drawable.ic_empty_favorites
                )

            result.items.isEmpty() && filter == ChannelFilter.Recents && query.isEmpty() ->
                showEmptyState(
                    getString(R.string.no_recents),
                    getString(R.string.no_recents_hint),
                    showRetry = false,
                    illustration = R.drawable.ic_empty_recents
                )

            result.items.isEmpty() && catalog.allChannels.isNotEmpty() ->
                showEmptyState(
                    getString(R.string.no_results),
                    getString(R.string.no_results_hint),
                    showRetry = false,
                    illustration = R.drawable.ic_empty_search
                )

            result.items.isNotEmpty() -> hideEmptyState()
        }
    }

    /** Traduce la pestaña y el chip elegidos al filtro que entiende el catálogo. */
    private fun currentFilter(): ChannelFilter = when {
        binding.tabs.selectedTabPosition == TAB_FAVORITES -> ChannelFilter.Favorites
        showingRecents -> ChannelFilter.Recents
        selectedCategory == CHIP_ALL -> ChannelFilter.All
        else -> catalog.categories.getOrNull(selectedCategory - FIXED_CHIPS)
            ?.let { ChannelFilter.Category(it) }
            ?: ChannelFilter.All
    }

    /**
     * Cambia de categoría. La «18+» pide PIN si no se ha desbloqueado ya en esta
     * sesión: el adaptador mantiene la selección anterior mientras se resuelve
     * el diálogo (devolvemos false) para no mostrar una lista protegida.
     */
    private fun selectCategoryWithPin(position: Int): Boolean {
        val name = catalog.categories.getOrNull(position - FIXED_CHIPS)
        if (name == null || !ParentalControl.isAdultCategory(name) || parental.isUnlocked) {
            applyCategory(position)
            return true
        }

        val enter = {
            applyCategory(position)
            refreshChipsAfterParentalChange()
        }
        if (parental.hasPin) {
            ParentalPinDialog.verify(this, parental, enter)
        } else {
            ParentalPinDialog.create(
                context = this,
                title = getString(R.string.parental_create_title),
                message = getString(R.string.parental_create_message)
            ) { pin ->
                parental.setPin(pin)
                parental.unlock(pin)
                enter()
            }
        }
        return false
    }

    private fun applyCategory(position: Int) {
        selectedCategory = position
        selectedCategoryName = catalog.categories.getOrNull(position - FIXED_CHIPS)
        showingRecents = false
        categoryAdapter.select(position)
        // El foco se queda en la categoría elegida: con el mando se quiere
        // seguir bajando/subiendo por el menú lateral.
        scheduleFilter(delayMs = 0, focusFirstItem = false)
    }

    /** Cambia el total de «Todos» y vuelve a pintar al desbloquear o bloquear. */
    private fun refreshChipsAfterParentalChange() {
        val chips = listOf(
            getString(R.string.all_categories_count, catalog.visibleChannelCount(parental.isUnlocked))
        ) + catalog.categories
        categoryAdapter.submit(chips, selectedCategory)
        scheduleFilter(delayMs = 0, focusFirstItem = false)
        binding.categoryRecyclerView.post {
            binding.categoryRecyclerView.findViewHolderForAdapterPosition(selectedCategory)
                ?.itemView?.requestFocus()
        }
    }

    /** Pulsación larga sobre un chip: lo fija al principio o lo suelta. */
    private fun togglePinnedCategory(position: Int) {
        val category = catalog.categories.getOrNull(position - FIXED_CHIPS) ?: return
        playlistManager.togglePinnedCategory(category)
    }

    private fun reapplyCategoryOrder() {
        catalog.rebuildCategories()

        selectedCategory = CHIP_ALL
        selectedCategoryName = null
        showingRecents = false
        submitChips()

        scheduleFilter(delayMs = 0, focusFirstItem = false)
    }

    private fun toggleFavorite(channel: M3uChannel) {
        val nowFavorite = catalog.favorites.toggle(channel)
        Toast.makeText(
            this,
            if (nowFavorite) R.string.favorite_added else R.string.favorite_removed,
            Toast.LENGTH_SHORT
        ).show()

        if (channel.url == playingChannel?.url) updateFavoriteButton(channel)
        scheduleFilter(delayMs = 0, focusFirstItem = false)
    }

    private fun updateFavoriteButton(channel: M3uChannel) {
        val favorite = catalog.favorites.isFavorite(channel)
        binding.favoriteButton.setImageResource(
            if (favorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border
        )
        // El color lo resuelve el selector del layout según favorito y foco.
        binding.favoriteButton.isActivated = favorite
    }

    // ----------------------------------------------------------- Estado

    /**
     * Al cargar una lista en TV el foco pasa al menú lateral (o a la primera
     * fila cuando el menú está oculto): si se queda arriba no hay forma cómoda
     * de recorrer categorías y canales con el mando.
     */
    private fun focusFirstItemOnTelevision(hasItems: Boolean) {
        if (!hasItems || !isTelevision()) return
        if (binding.searchEditText.hasFocus()) return

        binding.channelRecyclerView.post {
            // En la pestaña de Categorías el foco entra por el menú lateral;
            // desde ahí, abajo/arriba recorren categorías y derecha va a canales.
            val sidebar = binding.categoryRecyclerView
            if (binding.tabs.selectedTabPosition == TAB_CATEGORY && sidebar.isVisible) {
                sidebar.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            } else {
                binding.channelRecyclerView.findViewHolderForAdapterPosition(0)
                    ?.itemView?.requestFocus()
            }
        }
    }

    /** La línea de estado solo aparece mientras carga o si algo falla. */
    private fun showStatus(text: String) {
        binding.statusTextView.text = text
        binding.statusTextView.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        binding.statusTextView.visibility = View.GONE
    }

    /** [showRetry] solo en fallos que se pueden reintentar, no en "sin resultados". */
    private fun showEmptyState(
        title: String,
        subtitle: String,
        showRetry: Boolean,
        illustration: Int = R.drawable.ic_empty_no_signal
    ) {
        binding.emptyState.visibility = View.VISIBLE
        binding.emptyTitle.text = title
        binding.emptySubtitle.text = subtitle
        binding.emptyIllustration?.setImageResource(illustration)
        binding.retryButton.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun hideEmptyState() {
        binding.emptyState.visibility = View.GONE
    }

    private fun setLoading(loading: Boolean) {
        val skeleton = binding.skeletonRecyclerView ?: return
        if (loading) {
            skeleton.visibility = View.VISIBLE
            skeleton.scrollToPosition(0)
            skeletonAdapter.startPulse(skeleton)
            hideEmptyState()
        } else {
            skeletonAdapter.stopPulse()
            skeleton.visibility = View.GONE
        }
    }

    /** CH+ y CH- del mando zapean por la lista que se está viendo. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val offset = when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> 1
            KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
            else -> return super.onKeyDown(keyCode, event)
        }

        playRelative(offset)
        return true
    }

    /** Salta [offset] canales dando la vuelta al llegar al final. */
    private fun playRelative(offset: Int) {
        val items = channelAdapter.currentList
        if (items.isEmpty()) return

        val current = channelAdapter.playingPosition()
        val next = if (current < 0) 0 else (current + offset).mod(items.size)

        selectChannel(items[next].channel)
        binding.channelRecyclerView.smoothScrollToPosition(next)
    }

    companion object {
        /** Único chip fijo: el total. Favoritos y recientes viven fuera de la fila. */
        private const val CHIP_ALL = 0
        private const val FIXED_CHIPS = 1

        private const val TAB_CATEGORY = 0
        private const val TAB_FAVORITES = 1

        /** Espera tras la última tecla antes de filtrar. */
        private const val SEARCH_DEBOUNCE_MS = 250L

        private const val CONTROLS_TIMEOUT_MS = 3_000L
        private const val STREAM_INFO_REFRESH_MS = 1_000L
        /** No repintar el menú de Xuper en cada columna: cada pocos segundos basta. */
        private const val XUPER_CHIPS_REFRESH_MS = 3_000L
        private const val MAX_ALT_RETRIES = 3
        private const val FADE_OUT_MS = 120L
        private const val FADE_IN_MS = 200L

        private const val STATE_MUTED = "muted"
        private const val STATE_CHANNEL_URL = "channel_url"
    }
}
