package com.example.tvyg.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.example.tvyg.m3u.DrmSupport
import com.example.tvyg.m3u.HttpConfig
import com.example.tvyg.m3u.M3uChannel

/**
 * El montaje que necesita un canal de una lista IPTV para reproducirse: la
 * fuente de datos con el User-Agent y las cabeceras que exige el servidor, el
 * DRM que declara la lista y unos buffers acordes al tipo de contenido.
 *
 * Vive aparte de las pantallas porque el mismo montaje lo necesitan el
 * reproductor a pantalla completa y el mini reproductor de la pantalla de TV en
 * vivo. Lo que NO entra aquí es la política de errores ni nada de interfaz: si
 * un directo se cae, cada pantalla decide si reintenta, cuántas veces y qué
 * avisa; a pantalla completa merece la pena insistir, en un mini reproductor no.
 */
@OptIn(UnstableApi::class)
class ChannelPlayer(
    context: Context,
    /** Una película se beneficia de buffers largos; un directo, de arrancar rápido. */
    private val isVod: Boolean
) {

    private val appContext = context.applicationContext

    /** El reproductor vivo, o null antes de [create] y después de [release]. */
    var exo: ExoPlayer? = null
        private set

    /**
     * Canal en curso. De él salen las cabeceras HTTP y la configuración de DRM,
     * así que hay que asignarlo antes de llamar a [play].
     */
    var channel: M3uChannel? = null

    private var httpFactory: DefaultHttpDataSource.Factory? = null

    /** Alto del vídeo que se está decodificando, o 0 si todavía no se sabe. */
    val videoHeight: Int
        get() = exo?.videoFormat?.height ?: 0

    /**
     * Crea el reproductor. Es idempotente: si ya hay uno, devuelve ese mismo.
     *
     * Los incrementos de salto solo tienen sentido bajo demanda; a 0 se dejan
     * los valores por defecto de media3.
     */
    fun create(seekBackMs: Long = 0L, seekForwardMs: Long = 0L): ExoPlayer {
        exo?.let { return it }

        // Mismo User-Agent que se usa para descargar la lista: muchos portales
        // filtran por él y devolverían 403 en cada canal. Los redirects entre
        // http y https son habituales y hay que permitirlos explícitamente.
        val factory = DefaultHttpDataSource.Factory()
            .setUserAgent(HttpConfig.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(HttpConfig.CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(HttpConfig.READ_TIMEOUT_MS)
        httpFactory = factory

        val player = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(
                buildMediaSourceFactory(DefaultDataSource.Factory(appContext, factory))
            )
            .setLoadControl(buildLoadControl())
            .apply {
                if (seekBackMs > 0L) setSeekBackIncrementMs(seekBackMs)
                if (seekForwardMs > 0L) setSeekForwardIncrementMs(seekForwardMs)
            }
            .build()

        exo = player
        return player
    }

    /**
     * Prepara y arranca [url] con las cabeceras y el DRM de [channel].
     *
     * @param station nombre de la lista; el sistema lo muestra bajo el título en
     *   los controles de la notificación.
     */
    fun play(
        url: String,
        title: String,
        station: String? = null,
        resumeFrom: Long = 0L,
        autoPlay: Boolean = true,
        /** Cabeceras de una emisión resuelta al vuelo (Xuper), sin cambiar [channel]. */
        headersOverride: Map<String, String>? = null
    ) {
        val player = exo ?: return

        applyChannelHeaders(headersOverride)
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(buildMediaItem(url, title, station))
        player.prepare()
        if (resumeFrom > 0L) player.seekTo(resumeFrom)
        player.playWhenReady = autoPlay
    }

    fun release() {
        exo?.release()
        exo = null
        httpFactory = null
    }

    /** Los metadatos son los que ve el sistema a través de la MediaSession. */
    private fun buildMediaItem(url: String, title: String, station: String?): MediaItem =
        MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setStation(station?.takeIf { it.isNotBlank() })
                    .build()
            )
            .apply { drmConfiguration()?.let { setDrmConfiguration(it) } }
            .build()

    /**
     * Las listas cifradas declaran su DRM en `#KODIPROP`. Cuando la clave viene
     * en la propia lista (ClearKey) no hay servidor al que pedir la licencia, así
     * que se responde localmente; para todo lo demás vale el proveedor estándar,
     * que usa la URL de licencia del propio MediaItem.
     */
    private fun buildMediaSourceFactory(dataSourceFactory: DataSource.Factory) =
        DefaultMediaSourceFactory(dataSourceFactory).setDrmSessionManagerProvider { mediaItem ->
            val clearKey = embeddedClearKey()
            if (clearKey == null) {
                DefaultDrmSessionManagerProvider().get(mediaItem)
            } else {
                DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(LocalMediaDrmCallback(clearKey))
            }
        }

    /** Claves ClearKey escritas en la lista, ya en el formato que espera media3. */
    private fun embeddedClearKey(): ByteArray? {
        val channel = channel ?: return null
        if (DrmSupport.uuidFor(channel.licenseType) != C.CLEARKEY_UUID) return null
        if (DrmSupport.isLicenseServer(channel.licenseKey)) return null
        return DrmSupport.clearKeyResponse(channel.licenseKey)
    }

    /** Configuración de DRM contra un servidor de licencias (Widevine, PlayReady). */
    private fun drmConfiguration(): MediaItem.DrmConfiguration? {
        val channel = channel ?: return null
        val uuid = DrmSupport.uuidFor(channel.licenseType) ?: return null
        if (!DrmSupport.isLicenseServer(channel.licenseKey)) return null

        return MediaItem.DrmConfiguration.Builder(uuid)
            .setLicenseUri(channel.licenseKey)
            .build()
    }

    /**
     * Cabeceras que exige el canal actual (`#EXTVLCOPT`, parámetros tras la barra
     * vertical de la URL). Se aplican a la factoría antes de cada `prepare`,
     * porque cambian de un canal a otro.
     */
    private fun applyChannelHeaders(override: Map<String, String>? = null) {
        val factory = httpFactory ?: return
        val headers = override ?: channel?.headers.orEmpty()

        val userAgent = headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        factory.setUserAgent(userAgent ?: HttpConfig.USER_AGENT)
        factory.setDefaultRequestProperties(
            headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        )
    }

    /**
     * Buffers cortos en directo: acortan el arranque y las reconexiones, que es
     * lo que se nota al cambiar de canal. Una película sí se beneficia de
     * acumular vídeo por delante.
     */
    private fun buildLoadControl() = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            if (isVod) 15_000 else 5_000,
            if (isVod) 50_000 else 20_000,
            if (isVod) 2_500 else 1_500,
            if (isVod) 5_000 else 3_000
        )
        .build()
}
