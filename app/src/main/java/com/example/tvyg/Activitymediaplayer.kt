package com.example.tvyg

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.tvyg.databinding.ActivityActivitymediaplayerBinding
import com.example.tvyg.epg.EpgStore
import com.example.tvyg.extract.ProviderHeaders
import com.example.tvyg.extract.StreamClassifier
import com.example.tvyg.extract.StreamResolver
import com.example.tvyg.extract.StreamType
import com.example.tvyg.extract.WebViewExtractor
import com.example.tvyg.player.ChannelPlayer
import com.example.tvyg.m3u.ChannelStore
import com.example.tvyg.m3u.FavoritesRepository
import com.example.tvyg.m3u.M3uChannel
import com.example.tvyg.m3u.M3uParser
import com.example.tvyg.m3u.PlaylistRepository
import com.example.tvyg.m3u.Section
import com.example.tvyg.parental.ParentalControl
import com.example.tvyg.xuper.XuperPlugin
import com.example.tvyg.xuper.XuperProtocol
import com.example.tvyg.xuperpro.XuperProPlugin
import com.example.tvyg.xuperpro.XuperProProtocol
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Reproductor a pantalla completa con un panel lateral derecho que muestra
 * la lista de canales y permite buscarlos con la lupa.
 */
class ActivityMediaPlayer : AppCompatActivity() {

    private lateinit var binding: ActivityActivitymediaplayerBinding
    private lateinit var panelAdapter: PlayerChannelAdapter
    private lateinit var favorites: FavoritesRepository
    private lateinit var recents: RecentsRepository
    private lateinit var section: Section
    private lateinit var preferences: PlayerPreferences

    /**
     * El montaje de media3 (fuente de datos, cabeceras, DRM y buffers), que se
     * comparte con el mini reproductor de la pantalla de TV en vivo.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private val channelPlayer by lazy { ChannelPlayer(this, isVod) }

    /** Solo se crea si se abre un canal de Xuper; comparte la sesión con la app. */
    private val xuper by lazy { XuperPlugin(this) }
    /** Cliente de la fuente adicional Xuper Pro, con sesión propia. */
    private val xuperPro by lazy { XuperProPlugin(this) }
    private var xuperPlayJob: Job? = null

    /** null mientras la actividad está parada: el vídeo no debe seguir descargando. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private val player: ExoPlayer?
        get() = channelPlayer.exo

    /** Expone la reproducción al sistema: mandos Bluetooth, auriculares, coche. */
    private var mediaSession: MediaSession? = null

    private var url: String = ""
    private var channelName: String = ""

    /** El canal completo, del que salen las cabeceras HTTP y el DRM. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private var currentChannel: M3uChannel?
        get() = channelPlayer.channel
        set(value) { channelPlayer.channel = value }

    /** true para películas: barra de progreso, pausa y avance. */
    private var isVod = false

    /** Estado con el que se vuelve a montar el reproductor tras onStop. */
    private var playbackPosition = 0L
    private var playWhenReady = true

    private val handler = Handler(Looper.getMainLooper())
    private val autoHideControls = Runnable { hideControls() }
    private val retryRunnable = Runnable { restartPlayback() }
    private val sleepRunnable = Runnable { onSleepTimerExpired() }
    private val streamInfoUpdater = object : Runnable {
        override fun run() {
            updateStreamInfo()
            handler.postDelayed(this, STREAM_INFO_REFRESH_MS)
        }
    }
    private var retryCount = 0
    private val maxRetries = 5
    /** URLs ya intentadas para el canal actual, para no repetirlas al buscar alternativas. */
    private val triedUrls = mutableSetOf<String>()
    private var altRetryCount = 0
    /** Películas: re-resoluciones del embed (token fresco) sobre el servidor actual. */
    private var reResolveCount = 0
    /** Películas: cuántas re-resoluciones se intentan antes de cambiar de servidor. */
    private val maxReResolves = 2
    private var panelVisible = true
    private var controlsVisible = false
    private var streamInfoVisible = false

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityActivitymediaplayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enterFullscreen()

        url = intent.getStringExtra(EXTRA_URL) ?: run {
            showMessage(getString(R.string.url_missing))
            return
        }
        channelName = intent.getStringExtra(EXTRA_NAME).orEmpty()

        // La sección va antes que el canal: el montaje de media3 se construye la
        // primera vez que se toca y necesita saber ya si esto es vídeo bajo
        // demanda, porque de ahí salen sus buffers.
        section = Section.fromKey(intent.getStringExtra(EXTRA_SECTION))
        isVod = section.isVod
        currentChannel = ChannelStore.find(url)

        favorites = FavoritesRepository.get(this, section)
        recents = RecentsRepository.get(this, section)
        preferences = PlayerPreferences.get(this)

        setupPanel()
        setupControlButtons()
        updateNowPlaying()
        // El panel se queda abierto hasta que se cierre con la X.
        showPanel(focusList = false)

        // Si el proceso murió y el sistema restauró esta pantalla, la lista en
        // memoria se perdió: se recupera de la caché en disco.
        if (ChannelStore.channels.isEmpty()) restoreChannelsFromCache()
    }

    /**
     * El reproductor vive entre onStart y onStop: fuera de ahí seguiría
     * descargando el stream en segundo plano, gastando datos y batería.
     */
    override fun onStart() {
        super.onStart()
        initializePlayer()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    // ---------------------------------------------------------------- Panel

    private fun setupPanel() {
        panelAdapter = PlayerChannelAdapter(
            isFavorite = { channel -> favorites.isFavorite(channel) },
            nowPlaying = { channel -> EpgStore.guide.nowAndNext(channel.tvgId).now?.title },
            onToggleFavorite = { channel ->
                favorites.toggle(channel)
                panelAdapter.refreshFavorites()
            },
            onClick = { channel -> playChannel(channel) }
        )
        binding.panelRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.panelRecyclerView.adapter = panelAdapter

        binding.panelTitle.text = ChannelStore.playlistName.ifBlank { getString(R.string.channels) }
        panelAdapter.submit(ChannelStore.channels)
        panelAdapter.setPlayingUrl(url)
        updatePanelSubtitle(ChannelStore.channels.size)

        binding.panelSearchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                filterChannels(s?.toString().orEmpty())
            }
        })

        binding.closePanelButton.setOnClickListener { hidePanel() }
        binding.openPanelButton.setOnClickListener { showPanel(focusList = true) }
        binding.touchInterceptor.setOnClickListener { toggleControls() }
    }

    /**
     * Repuebla el panel leyendo la caché de la lista activa de la sección. La
     * reproducción no espera a esto: el canal llega por el Intent.
     */
    private fun restoreChannelsFromCache() {
        lifecycleScope.launch {
            val repository = PlaylistRepository(this@ActivityMediaPlayer, section)
            val playlist = repository.selectedPlaylist() ?: run {
                binding.channelPanel.post { if (panelVisible) hidePanel() }
                return@launch
            }

            val channels = when {
                playlist.isXuper -> {
                    // Xuper no cachea una M3U: se recompone su catálogo (o se lee el
                    // guardado) para que el panel siga teniendo canales.
                    ChannelCatalog(this@ActivityMediaPlayer, section)
                        .loadXuperLive(force = false)
                        .channels
                }
                playlist.isXuperPro -> {
                    ChannelCatalog(this@ActivityMediaPlayer, section)
                        .loadXuperProLive(force = false)
                        .channels
                }
                else -> {
                    val content = withContext(Dispatchers.IO) { repository.readCache(playlist) }
                    if (content == null) {
                        emptyList()
                    } else {
                        withContext(Dispatchers.Default) { M3uParser.parse(content) }
                    }
                }
            }

            // Si el proceso murió, el PIN vuelve a estar bloqueado: reconstruir
            // el panel con la caché completa filtraría el +18 por la búsquedita.
            val visible = if (section == Section.LIVE && !ParentalControl.get(
                    this@ActivityMediaPlayer
                ).isUnlocked
            ) {
                channels.filterNot(ParentalControl::isAdultChannel)
            } else {
                channels
            }

            if (visible.isEmpty()) {
                // Sin lista que mostrar, el panel solo estorba sobre el vídeo.
                binding.channelPanel.post { if (panelVisible) hidePanel() }
                return@launch
            }

            ChannelStore.set(visible, playlist.name)
            currentChannel = ChannelStore.find(url)
            binding.panelTitle.text = playlist.name
            panelAdapter.submit(visible)
            panelAdapter.setPlayingUrl(url)
            updatePanelSubtitle(visible.size)
        }
    }

    // ------------------------------------------------------------- Controles

    private fun setupControlButtons() {
        binding.tracksButton.setOnClickListener { showTracksDialog() }
        binding.aspectButton.setOnClickListener { cycleAspectRatio() }
        binding.infoButton.setOnClickListener { toggleStreamInfo() }
        binding.sleepButton.setOnClickListener { showSleepTimerDialog() }

        // Con mando, recorrer cinco botones lleva más de los 3 s del auto-ocultado:
        // mientras uno tenga el foco, se reinicia la cuenta atrás.
        for (index in 0 until binding.controlsOverlay.childCount) {
            binding.controlsOverlay.getChildAt(index).setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) showControls()
            }
        }
    }

    /** Overlay de controles: aparece al tocar y se va solo a los 3 segundos. */
    private fun showControls() {
        handler.removeCallbacks(autoHideControls)
        if (!controlsVisible) {
            controlsVisible = true
            binding.controlsOverlay.visibility = View.VISIBLE
            binding.controlsOverlay.animate().alpha(1f).setDuration(FADE_MS).start()
        }
        // En TV el mando tarda en recorrer los botones: los controles se quedan
        // a la vista mientras no se abra el panel.
        if (!isVod && !isTelevision()) {
            handler.postDelayed(autoHideControls, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun hideControls() {
        handler.removeCallbacks(autoHideControls)
        if (!controlsVisible) return
        controlsVisible = false
        binding.controlsOverlay.animate()
            .alpha(0f)
            .setDuration(FADE_MS)
            .withEndAction { binding.controlsOverlay.visibility = View.GONE }
            .start()
    }

    private fun toggleControls() {
        if (controlsVisible) hideControls() else showControls()
    }

    private fun filterChannels(query: String) {
        val filtered = if (query.isBlank()) {
            ChannelStore.channels
        } else {
            ChannelStore.channels.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.allGroups.any { group -> group.contains(query, ignoreCase = true) }
            }
        }
        panelAdapter.submit(filtered)
        updatePanelSubtitle(filtered.size)
        binding.panelEmptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updatePanelSubtitle(count: Int) {
        val plural = if (isVod) R.plurals.movie_count else R.plurals.channel_count
        binding.panelSubtitle.text = resources.getQuantityString(plural, count, count)
    }

    @OptIn(UnstableApi::class)
    private fun showPanel(focusList: Boolean) {
        panelVisible = true
        if (isVod) binding.video.hideController()
        hideControls()
        binding.channelPanel.visibility = View.VISIBLE
        binding.channelPanel.animate().translationX(0f).alpha(1f).setDuration(200).start()

        if (focusList) {
            binding.panelRecyclerView.post {
                val position = panelAdapter.playingPosition().takeIf { it >= 0 } ?: 0
                (binding.panelRecyclerView.layoutManager as? LinearLayoutManager)
                    ?.scrollToPositionWithOffset(position, 0)
                binding.panelRecyclerView.postDelayed({
                    binding.panelRecyclerView.findViewHolderForAdapterPosition(position)
                        ?.itemView?.requestFocus()
                }, 120)
            }
        }
    }

    /** Solo se llama desde la X o desde el botón "atrás". */
    @OptIn(UnstableApi::class)
    private fun hidePanel() {
        panelVisible = false
        binding.channelPanel.animate()
            .translationX(binding.channelPanel.width.toFloat())
            .alpha(0f)
            .setDuration(200)
            .withEndAction { binding.channelPanel.visibility = View.GONE }
            .start()
        // En películas manda el controlador de media3: si lo mostramos, nuestro
        // botón aparece con él y ambos se ocultan a la vez.
        if (isVod) binding.video.showController() else showControls()
    }

    @OptIn(UnstableApi::class)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (handleMediaKey(keyCode)) return true

        if (!panelVisible) {
            // Con el controlador de una película visible, las flechas son suyas
            // (recorren la barra de progreso), así que no abrimos el panel.
            val controllerHasKeys = isVod && binding.video.isControllerFullyVisible
            // Si el foco está en los botones de arriba, la derecha tiene que
            // moverse entre ellos y no abrir el panel: si no, "Aspecto" y
            // "Pistas" quedan inalcanzables con el mando.
            val controlsFocused = controlsHaveFocus()
            val opensPanel = keyCode == KeyEvent.KEYCODE_MENU ||
                    (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !controllerHasKeys && !controlsFocused) ||
                    (!isVod && !controlsFocused && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                            keyCode == KeyEvent.KEYCODE_ENTER))
            if (opensPanel) {
                showPanel(focusList = true)
                return true
            }
        }

        if (!panelVisible && keyCode != KeyEvent.KEYCODE_BACK) {
            if (isVod) binding.video.showController() else showControls()
        }
        return super.onKeyDown(keyCode, event)
    }

    /** true si el foco está dentro del overlay de controles del reproductor. */
    private fun controlsHaveFocus(): Boolean {
        var view: View? = currentFocus ?: return false
        while (view != null) {
            if (view === binding.controlsOverlay) return true
            view = view.parent as? View
        }
        return false
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // El primer "atrás" cierra el panel; el segundo sale del reproductor.
        if (panelVisible) {
            hidePanel()
        } else if (isTelevision() && !isVod && controlsVisible) {
            // En TV los controles no se ocultan solos: "atrás" los quita de la
            // pantalla antes de salir del reproductor.
            hideControls()
        } else {
            super.onBackPressed()
        }
    }

    // -------------------------------------------------- Pistas y aspecto

    /** Selector de pista de audio o de subtítulos, según lo que ofrezca el stream. */
    @OptIn(UnstableApi::class)
    private fun showTracksDialog() {
        val player = this.player ?: return

        val options = buildList {
            if (hasTracks(C.TRACK_TYPE_AUDIO)) {
                add(C.TRACK_TYPE_AUDIO to getString(R.string.audio_track))
            }
            if (hasTracks(C.TRACK_TYPE_TEXT)) {
                add(C.TRACK_TYPE_TEXT to getString(R.string.subtitles))
            }
        }

        when (options.size) {
            0 -> showMessage(getString(R.string.no_tracks_available))
            1 -> openTrackSelection(player, options[0].first, options[0].second)
            else -> MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tracks)
                .setItems(options.map { it.second }.toTypedArray()) { _, index ->
                    openTrackSelection(player, options[index].first, options[index].second)
                }
                .show()
        }
    }

    private fun hasTracks(trackType: Int): Boolean {
        val groups = player?.currentTracks?.groups ?: return false
        val trackCount = groups.filter { it.type == trackType }.sumOf { it.length }

        // En subtítulos basta con que haya uno, porque el selector sirve para
        // activarlo o quitarlo; en audio solo tiene sentido si hay dónde elegir.
        return if (trackType == C.TRACK_TYPE_TEXT) trackCount > 0 else trackCount > 1
    }

    @OptIn(UnstableApi::class)
    private fun openTrackSelection(player: Player, trackType: Int, title: String) {
        TrackSelectionDialogBuilder(this, title, player, trackType)
            .build()
            .show()
    }

    /**
     * Ajustar → Recortar → Estirar. Muchos canales SD llegan con bandas negras
     * incrustadas y "Recortar" es la única forma de llenar la pantalla.
     */
    @OptIn(UnstableApi::class)
    private fun cycleAspectRatio() {
        val next = (preferences.resizeMode + 1) % RESIZE_MODES.size
        preferences.resizeMode = next
        binding.video.resizeMode = RESIZE_MODES[next]
        showMessage(getString(RESIZE_LABELS[next]))
        showControls()
    }

    // ------------------------------------------------ Info del stream

    private fun toggleStreamInfo() {
        streamInfoVisible = !streamInfoVisible
        if (streamInfoVisible) {
            binding.streamInfoText.visibility = View.VISIBLE
            handler.post(streamInfoUpdater)
        } else {
            binding.streamInfoText.visibility = View.GONE
            handler.removeCallbacks(streamInfoUpdater)
        }
        showControls()
    }

    private fun updateStreamInfo() {
        val player = this.player
        if (player == null) {
            binding.streamInfoText.text = getString(R.string.stream_info_unavailable)
            return
        }

        val lines = listOfNotNull(
            player.videoFormat?.let { getString(R.string.stream_info_video, describe(it)) },
            player.audioFormat?.let { getString(R.string.stream_info_audio, describe(it)) }
        )
        binding.streamInfoText.text = lines.joinToString("\n")
            .ifBlank { getString(R.string.stream_info_unavailable) }
    }

    /** Resolución, tasa de bits y códec en una línea. */
    private fun describe(format: Format): String = listOfNotNull(
        if (format.width > 0 && format.height > 0) {
            getString(R.string.stream_info_resolution, format.width, format.height)
        } else {
            null
        },
        format.bitrate.takeIf { it > 0 }
            ?.let { getString(R.string.stream_info_bitrate, it / 1000) },
        format.codecs ?: format.sampleMimeType
    ).joinToString("  ·  ")

    // ------------------------------------------------ Temporizador

    private fun showSleepTimerDialog() {
        val labels = SLEEP_OPTIONS_MINUTES.map { getString(R.string.sleep_timer_minutes, it) }
        val items = (labels + getString(R.string.sleep_timer_off)).toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer_title)
            .setItems(items) { _, index ->
                handler.removeCallbacks(sleepRunnable)
                if (index in SLEEP_OPTIONS_MINUTES.indices) {
                    val minutes = SLEEP_OPTIONS_MINUTES[index]
                    handler.postDelayed(sleepRunnable, TimeUnit.MINUTES.toMillis(minutes.toLong()))
                    showMessage(getString(R.string.sleep_timer_set, minutes))
                } else {
                    showMessage(getString(R.string.sleep_timer_cancelled))
                }
            }
            .show()
    }

    private fun onSleepTimerExpired() {
        player?.pause()
        finish()
    }

    // ------------------------------------------------ Picture-in-Picture

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfPossible()
    }

    /**
     * En móvil, salir de la app con el vídeo en marcha lo deja en una ventana
     * flotante. En TV no aplica: el mando no tiene ese gesto.
     */
    private fun enterPipIfPossible() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (isTelevision()) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return

        val player = this.player ?: return
        if (!player.isPlaying) return

        val builder = PictureInPictureParams.Builder()
        val size = player.videoSize
        if (size.width > 0 && size.height > 0) {
            builder.setAspectRatio(Rational(size.width, size.height))
        }
        // El sistema rechaza la petición en algunos estados (multiventana, ajustes
        // del usuario); si no se puede, la app simplemente pasa a segundo plano.
        runCatching { enterPictureInPictureMode(builder.build()) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    @OptIn(UnstableApi::class)
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)

        if (isInPictureInPictureMode) {
            // En una ventana de 2 cm no cabe nada más que el vídeo.
            if (panelVisible) hidePanel()
            hideControls()
            binding.video.useController = false
            binding.nowPlayingText.visibility = View.GONE
            binding.streamInfoText.visibility = View.GONE
        } else {
            if (isVod) binding.video.useController = true
            if (streamInfoVisible) binding.streamInfoText.visibility = View.VISIBLE
        }
    }

    // ------------------------------------------------------------ Playback

    @OptIn(UnstableApi::class)
    private fun initializePlayer() {
        if (player != null || url.isEmpty()) return

        val newPlayer = channelPlayer.create(
            seekBackMs = SEEK_BACK_MS,
            seekForwardMs = SEEK_FORWARD_MS
        )
        binding.video.player = newPlayer
        binding.video.resizeMode = RESIZE_MODES[preferences.resizeMode.coerceIn(RESIZE_MODES.indices)]

        mediaSession = MediaSession.Builder(this, newPlayer).build()

        if (isVod) setupVodControls()

        newPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }

            override fun onPlaybackStateChanged(state: Int) {
                binding.playerProgress.visibility =
                    if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE

                when (state) {
                    Player.STATE_READY -> {
                        retryCount = 0
                        reResolveCount = 0
                    }
                    // Un directo caído se reengancha; una película terminada, no.
                    Player.STATE_ENDED -> if (!isVod) restartPlayback()
                }
            }
        })

        startPlayback(resumeFrom = resumePositionFor(url), autoPlay = playWhenReady)

        // El overlay de información se quedaría congelado tras volver de segundo
        // plano: su refresco se cancela al soltar el reproductor.
        if (streamInfoVisible) handler.post(streamInfoUpdater)
    }

    /**
     * Dónde arrancar: la posición de esta misma sesión (volver de segundo plano)
     * o, en una película que ya se vio a medias, la guardada en disco. Un directo
     * siempre arranca en vivo.
     */
    private fun resumePositionFor(url: String): Long {
        if (!isVod) return 0L
        if (playbackPosition > 0L) return playbackPosition

        val saved = preferences.resumePosition(url)
        if (saved > 0L) {
            showMessage(getString(R.string.resumed_from, formatTime(saved)))
        }
        return saved
    }

    @OptIn(UnstableApi::class)
    private fun releasePlayer() {
        xuperPlayJob?.cancel()
        handler.removeCallbacks(retryRunnable)
        handler.removeCallbacks(streamInfoUpdater)

        mediaSession?.release()
        mediaSession = null

        player?.let {
            playbackPosition = it.currentPosition
            playWhenReady = it.playWhenReady
            saveResumePosition(it)
        }
        channelPlayer.release()
        binding.video.player = null
    }

    /** Solo tiene sentido en películas: un directo no se "continúa". */
    private fun saveResumePosition(player: ExoPlayer) {
        if (!isVod) return
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        preferences.saveResumePosition(url, player.currentPosition, duration)
    }

    /**
     * Teclas del mando de TV: play/pausa, avance y retroceso, y CH+/CH- para
     * saltar de canal (o de película) sin abrir el panel.
     */
    private fun handleMediaKey(keyCode: Int): Boolean {
        val player = this.player ?: return false

        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (player.isPlaying) player.pause() else player.play()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                player.play()
                true
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                player.pause()
                true
            }

            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (isVod) {
                player.seekForward()
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_MEDIA_REWIND -> if (isVod) {
                player.seekBack()
                true
            } else {
                false
            }

            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                playRelative(1)
                true
            }

            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                playRelative(-1)
                true
            }

            else -> false
        }
    }

    /** Salta al canal anterior o siguiente de la lista, dando la vuelta al llegar al final. */
    private fun playRelative(offset: Int) {
        val channels = ChannelStore.channels
        if (channels.isEmpty()) return

        val current = ChannelStore.indexOfUrl(url)
        val next = if (current < 0) 0 else (current + offset + channels.size) % channels.size
        playChannel(channels[next])
    }

    /**
     * En películas mandan los controles de media3 (play/pausa, barra de progreso,
     * -10s / +30s). Nuestro botón "Canales" se sincroniza con ellos.
     */
    @OptIn(UnstableApi::class)
    private fun setupVodControls() {
        binding.video.useController = true
        binding.video.controllerShowTimeoutMs = VOD_CONTROLS_TIMEOUT_MS
        binding.video.controllerHideOnTouch = true
        // El interceptor taparía los toques que necesita el controlador
        binding.touchInterceptor.visibility = View.GONE
        binding.video.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (visibility == View.VISIBLE) showControls() else hideControls()
            }
        )
    }

    private fun playChannel(channel: M3uChannel) {
        if (channel.url == url) {
            // Volver a elegir lo que ya suena solo cierra el panel
            if (panelVisible) hidePanel()
            return
        }
        // Un reintento pendiente del canal anterior provocaría un arranque doble.
        handler.removeCallbacks(retryRunnable)
        // La película que se abandona conserva su punto de continuación.
        player?.let { saveResumePosition(it) }

        url = channel.url
        channelName = channel.name
        currentChannel = channel
        // En Series lo reciente es la serie, que se apunta en su detalle; aquí
        // solo pasan episodios sueltos y ensuciarían la lista.
        if (section != Section.SERIES) recents.record(channel)
        retryCount = 0
        reResolveCount = 0
        triedUrls.clear()
        altRetryCount = 0
        playbackPosition = 0L
        playWhenReady = true

        panelAdapter.setPlayingUrl(url)
        updateNowPlaying()
        startPlayback(resumeFrom = resumePositionFor(url))
    }

    /**
     * Arranca la reproducción del canal actual. Si su URL no es un stream
     * directo (p. ej. es la página de un embed de filemoon/streamwish/vidhide),
     * se pasa antes por el motor de extracción para obtener el `.m3u8`/`.mp4`
     * real y las cabeceras que exige el proveedor.
     */
    @OptIn(UnstableApi::class)
    private fun startPlayback(
        resumeFrom: Long = 0L,
        autoPlay: Boolean = true,
        forceXuper: Boolean = false
    ) {
        val resume = resumeFrom
        val autoplay = autoPlay
        val originalUrl = url

        // Los directos de Xuper llegan como `xuperlive:<código>` y los de Xuper
        // Pro como `xupro_live:<código>`: la firma del CDN se genera aquí, al
        // abrirlos, y nunca se guarda en favoritos ni en la lista del panel.
        // `currentChannel` sigue siendo el canal lógico.
        val liveCode = if (!isVod) XuperProtocol.liveCode(originalUrl) else null
        val proLiveCode = if (!isVod) XuperProProtocol.liveCode(originalUrl) else null
        if (liveCode != null || proLiveCode != null) {
            xuperPlayJob?.cancel()
            binding.playerProgress.visibility = View.VISIBLE
            channelPlayer.exo?.stop()
            channelPlayer.exo?.clearMediaItems()
            xuperPlayJob = lifecycleScope.launch {
                val playable = try {
                    withContext(Dispatchers.IO) {
                        if (proLiveCode != null) xuperPro.resolveLive(proLiveCode, forceXuper)
                        else xuper.resolveLive(liveCode!!, forceXuper)
                    }
                } catch (e: CancellationException) {
                    return@launch
                } catch (e: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        showMessage(
                            getString(
                                if (proLiveCode != null) R.string.xuper_pro_failed
                                else R.string.xuper_failed
                            )
                        )
                    }
                    return@launch
                }
                if (isFinishing || isDestroyed || originalUrl != url) return@launch
                binding.playerProgress.visibility = View.GONE
                channelPlayer.play(
                    url = playable.url,
                    title = channelName.ifBlank { getString(R.string.now_playing_fallback) },
                    station = ChannelStore.playlistName,
                    resumeFrom = resume,
                    autoPlay = autoplay,
                    headersOverride = playable.headers
                )
            }
            return
        }

        // VOD refs: xuper:... / xupro:...
        val xuperVodRef = if (isVod) XuperProtocol.unwrap(originalUrl) else null
        val xuperProVodRef = if (isVod) XuperProProtocol.unwrapVod(originalUrl) else null
        if (xuperVodRef != null || xuperProVodRef != null) {
            xuperPlayJob?.cancel()
            binding.playerProgress.visibility = View.VISIBLE
            channelPlayer.exo?.stop()
            channelPlayer.exo?.clearMediaItems()
            xuperPlayJob = lifecycleScope.launch {
                val playable = try {
                    withContext(Dispatchers.IO) {
                        if (xuperProVodRef != null) xuperPro.resolve(xuperProVodRef)
                        else xuper.resolve(xuperVodRef!!)
                    }
                } catch (e: CancellationException) {
                    return@launch
                } catch (e: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        showMessage(
                            getString(
                                if (xuperProVodRef != null) R.string.xuper_pro_failed
                                else R.string.xuper_failed
                            )
                        )
                    }
                    return@launch
                }
                if (isFinishing || isDestroyed || originalUrl != url) return@launch
                binding.playerProgress.visibility = View.GONE
                channelPlayer.play(
                    url = playable.url,
                    title = channelName.ifBlank { getString(R.string.now_playing_fallback) },
                    station = ChannelStore.playlistName,
                    resumeFrom = resume,
                    autoPlay = autoplay,
                    headersOverride = playable.headers
                )
            }
            return
        }

        // La resolución de un embed puede requerir red (GET a la página del
        // alojador); se hace fuera del hilo principal y se vuelca al player.
        // Solo aplica a películas/series: un directo en vivo se reproduce tal
        // cual, sin pasar por el motor de extracción.
        if (isVod && currentChannel != null && needsResolution(url)) {
            binding.playerProgress.visibility = View.VISIBLE
            lifecycleScope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    StreamResolver.resolve(originalUrl, currentChannel?.headers.orEmpty())
                }
                if (isFinishing || isDestroyed) return@launch

                if (resolved != null) {
                    currentChannel = currentChannel?.copy(headers = resolved.headers)
                    channelPlayer.play(
                        url = resolved.url,
                        title = channelName.ifBlank {
                            getString(R.string.now_playing_fallback)
                        },
                        station = ChannelStore.playlistName,
                        resumeFrom = resume,
                        autoPlay = autoplay
                    )
                } else {
                    // El extractor HTTP no encontró un `.m3u8` en el HTML: son
                    // embeds protegidos con JavaScript (Streamwish/Vidhide) que
                    // descifran el stream en tiempo de ejecución. Se carga la
                    // página en un WebView off-screen para que ejecute su JS y
                    // capturar la URL real.
                    val webUrl = WebViewExtractor.m3u8(
                        this@ActivityMediaPlayer,
                        originalUrl,
                        WEBVIEW_EXTRACTOR_TIMEOUT_MS
                    )
                    if (webUrl != null && !isFinishing && !isDestroyed) {
                        val webHeaders = ProviderHeaders.forUrl(
                            webUrl,
                            currentChannel?.headers.orEmpty()
                        )
                        currentChannel = currentChannel?.copy(headers = webHeaders)
                        channelPlayer.play(
                            url = webUrl,
                            title = channelName.ifBlank {
                                getString(R.string.now_playing_fallback)
                            },
                            station = ChannelStore.playlistName,
                            resumeFrom = resume,
                            autoPlay = autoplay
                        )
                    } else {
                        channelPlayer.play(
                            url = originalUrl,
                            title = channelName.ifBlank {
                                getString(R.string.now_playing_fallback)
                            },
                            station = ChannelStore.playlistName,
                            resumeFrom = resume,
                            autoPlay = autoplay
                        )
                    }
                }
            }
            return
        }

        channelPlayer.play(
            url = originalUrl,
            title = channelName.ifBlank { getString(R.string.now_playing_fallback) },
            station = ChannelStore.playlistName,
            resumeFrom = resume,
            autoPlay = autoplay
        )
    }

    /**
     * true si [candidate] es un proveedor conocido (filemoon, streamwish,
     * vidhide, voe, dood…) cuya página hay que pasar por el extractor para dar
     * con el stream real. Los directos `.m3u8`/`.mp4` se reproducen tal cual.
     */
    private fun needsResolution(candidate: String): Boolean =
        StreamClassifier.classify(candidate) == StreamType.CUSTOM

    private fun updateNowPlaying() {
        val name = channelName.ifBlank { getString(R.string.now_playing_fallback) }
        val programme = currentChannel?.tvgId
            ?.let { EpgStore.guide.nowAndNext(it).now?.title }
            ?.takeIf { it.isNotBlank() }

        val title = if (programme == null) {
            name
        } else {
            getString(R.string.now_playing_with_programme, name, programme)
        }
        binding.nowPlayingText.text = title
        binding.nowPlayingText.visibility = View.VISIBLE
        binding.nowPlayingText.alpha = 1f
        binding.nowPlayingText.animate()
            .alpha(0f)
            .setStartDelay(4000)
            .setDuration(400)
            .withEndAction { binding.nowPlayingText.visibility = View.GONE }
            .start()
    }

    @OptIn(UnstableApi::class)
    private fun handlePlaybackError(error: PlaybackException) {
        val httpCode = (error.cause as? InvalidResponseCodeException)?.responseCode

        // En una película, un 401/403 sobre el `.m3u8` suele ser el token firmado
        // del CDN ya caducado (estos enlaces expiran a las pocas horas): se
        // vuelve a resolver el embed, que genera un token nuevo, antes de
        // rendirse o cambiar de servidor.
        val xuperLive = !isVod &&
                (XuperProtocol.liveCode(url) != null || XuperProProtocol.liveCode(url) != null)
        val tokenExpired = (isVod || xuperLive) &&
                httpCode != null && (httpCode == 401 || httpCode == 403)
        if (tokenExpired && reResolveCount < maxReResolves) {
            reResolveCount++
            showMessage(getString(R.string.player_refreshing_stream))
            handler.removeCallbacks(retryRunnable)
            restartPlayback()
            return
        }

        // Un 404 o un 403 no se arreglan esperando: reintentarlos cinco veces
        // son veinticinco segundos de "Reconectando…" para acabar en el mismo
        // sitio. Se dice de una vez qué ha respondido el servidor.
        if (httpCode != null && httpCode in PERMANENT_HTTP_CODES) {
            handler.removeCallbacks(retryRunnable)
            triedUrls.add(url)
            if (tryNextAlternative()) return
            val message = when (httpCode) {
                401, 403 -> R.string.channel_forbidden
                else -> R.string.channel_no_source
            }
            showMessage(getString(message, httpCode))
            return
        }

        if (retryCount < maxRetries) {
            retryCount++
            showMessage(getString(R.string.reconnecting, retryCount, maxRetries))
            handler.removeCallbacks(retryRunnable)
            handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
        } else {
            triedUrls.add(url)
            if (tryNextAlternative()) return
            if (httpCode != null) {
                showMessage(getString(R.string.channel_http_error, httpCode))
            } else {
                showMessage(getString(R.string.channel_unavailable, error.message ?: ""))
            }
        }
    }

    /**
     * Intenta la siguiente URL alternativa para el canal actual. En un directo
     * busca canales con el mismo nombre y otro enlace; en una película recorre
     * los servidores de la película (los labels del backend no coinciden entre
     * sí, así que el criterio por nombre nunca daría con ellos). Devuelve true
     * si encontró y arrancó una alternativa.
     */
    private fun tryNextAlternative(): Boolean {
        val channel = currentChannel ?: return false

        if (isVod) {
            val servers = ChannelStore.channels.filter { it.url.isNotBlank() }
            val currentIndex = servers.indexOfFirst { it.url == channel.url }
            if (currentIndex < 0) return false
            val next = servers
                .drop(currentIndex + 1)
                .firstOrNull { it.url !in triedUrls }
                ?: return false
            showMessage(getString(R.string.trying_alternative, next.name))
            handler.removeCallbacks(retryRunnable)
            startFromAlternative(next)
            return true
        }

        if (altRetryCount >= MAX_ALT_RETRIES) return false

        val next = ChannelAlternatives.nextAlternative(channel, ChannelStore.channels, triedUrls)
            ?: return false

        altRetryCount++
        showMessage(getString(R.string.trying_alternative, next.name))
        handler.removeCallbacks(retryRunnable)
        playChannel(next)
        return true
    }

    /**
     * Arranca otro servidor de la misma película SIN reiniciar el estado de
     * "URLs ya probadas": a diferencia de [playChannel] (elección del usuario),
     * aquí no se borran las URLs fallidas, para no volver a un servidor que ya
     * falló en esta misma sesión de fallos.
     */
    private fun startFromAlternative(channel: M3uChannel) {
        handler.removeCallbacks(retryRunnable)
        val resume = player?.currentPosition ?: 0L

        url = channel.url
        channelName = channel.name
        currentChannel = channel
        retryCount = 0
        reResolveCount = 0
        playbackPosition = 0L
        playWhenReady = true

        panelAdapter.setPlayingUrl(url)
        updateNowPlaying()
        startPlayback(resumeFrom = resume)
    }

    private fun restartPlayback() {
        // En una película se retoma donde iba; un directo siempre arranca en vivo.
        // Forzar la resolución evita reutilizar una firma de Xuper caducada.
        startPlayback(
            resumeFrom = if (isVod) player?.currentPosition ?: 0L else 0L,
            forceXuper = true
        )
    }

    /** Avisos breves sobre el vídeo: errores, aspecto elegido, temporizador… */
    private fun showMessage(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    /** h:mm:ss cuando pasa de la hora, mm:ss en caso contrario. */
    private fun formatTime(millis: Long): String {
        val totalSeconds = millis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%d:%02d", minutes, seconds)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        const val EXTRA_SECTION = "section"
        private const val CONTROLS_TIMEOUT_MS = 3000L
        private const val FADE_MS = 200L
        private const val VOD_CONTROLS_TIMEOUT_MS = 4000
        private const val SEEK_BACK_MS = 10_000L
        private const val SEEK_FORWARD_MS = 30_000L
        private const val RETRY_DELAY_MS = 5000L
        private const val STREAM_INFO_REFRESH_MS = 1000L
        private const val MAX_ALT_RETRIES = 3
        private const val WEBVIEW_EXTRACTOR_TIMEOUT_MS = 15000L

        private val SLEEP_OPTIONS_MINUTES = listOf(15, 30, 60, 120)

        /** Respuestas HTTP que no cambian por reintentar: se avisa y se para. */
        private val PERMANENT_HTTP_CODES = setOf(401, 403, 404, 410)

        /** El orden define el ciclo del botón de aspecto. */
        @OptIn(UnstableApi::class)
        private val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL
        )
        private val RESIZE_LABELS = intArrayOf(
            R.string.aspect_fit,
            R.string.aspect_zoom,
            R.string.aspect_fill
        )
    }
}
