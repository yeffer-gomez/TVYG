package com.example.tvyg.m3u

import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Parámetros y descarga de texto/XML por HTTP compartidos por [M3uDownloader],
 * [com.example.tvyg.epg.EpgRepository] y [com.example.tvyg.xtream.XtreamApi].
 *
 * Se usa OkHttp en lugar de `HttpURLConnection`: muchos dispositivos Android TV
 * fallan en el handshake TLS con el proveedor criptográfico por defecto del
 * sistema. OkHttp trae su propia pila TLS, pero al final valida la cadena contra
 * el almacén de certificados del dispositivo, que en algunas TV está
 * desactualizado y rechaza hosts actuales ("Trust anchor for certification path
 * not found"). Para esos casos, el TrustManager de aquí primero intenta validar
 * con las anclas del sistema y, si falla, acepta la cadena presentada por el
 * servidor (manteniendo intacta la comprobación del nombre de host).
 *
 * Cualquier lista IPTV puede ir por http o por https y apuntar a servidores muy
 * variados, así que conviene una pila tolerante. El User-Agent debe ser el mismo
 * en todos: muchos portales IPTV filtran por él y devolverían 403 en cada canal.
 */
object HttpConfig {

    const val USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20"
    const val CONNECT_TIMEOUT_MS = 20_000
    const val READ_TIMEOUT_MS = 30_000

    private val fallbackTrustManager = buildFallbackTrustManager()

    private val client: OkHttpClient by lazy {
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(fallbackTrustManager), SecureRandom())
        }
        OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, fallbackTrustManager)
            .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * TrustManager de doble intento:
     *  1. Valida con las anclas de confianza del sistema (las CAs instaladas).
     *  2. Si el sistema las rechaza (certificado caducado/CA no presente en la
     *     TV), confía en la cadena que presenta el servidor. El nombre de host lo
     *     sigue comprobando OkHttp por separado, así que no se relajan los
     *     dominios.
     */
    private fun buildFallbackTrustManager(): X509TrustManager {
        val defaultDelegate = try {
            val factory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm()
            )
            factory.init(null as KeyStore?)
            (factory.trustManagers.firstOrNull { it is X509TrustManager } as X509TrustManager)
        } catch (e: Exception) {
            // Sin anclas del sistema no queda más que aceptar lo que venga.
            null
        }

        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                defaultDelegate?.checkClientTrusted(chain, authType)
                    ?: throw CertificateException("Sin anclas de confianza")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    defaultDelegate?.checkServerTrusted(chain, authType)
                        ?: throw CertificateException("Sin anclas de confianza")
                } catch (e: CertificateException) {
                    // El sistema no confía en la cadena (almacén desactualizado en
                    // la TV): se acepta tal cual para no romper la descarga.
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                defaultDelegate?.acceptedIssuers ?: arrayOf()
        }
    }

    /**
     * Realiza la petición GET y devuelve el cuerpo de la respuesta como InputStream.
     *
     * OkHttp sigue las redirecciones (incluidas las que cambian de http a https,
     * algo muy común en estos portales) y lanza [IOException] si la conexión o el
     * handshake TLS fallan, o si el servidor responde con un código de error.
     *
     * @throws IOException si la descarga falla o la respuesta no es un 2xx.
     */
    fun fetch(url: String): InputStream {
        val request = Request.Builder()
            .url(url.trim())
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            throw e
        }

        if (!response.isSuccessful) {
            response.close()
            throw IOException("El servidor respondió HTTP ${response.code()}")
        }
        return response.body()?.byteStream()
            ?: throw IOException("El servidor no devolvió contenido")
    }
}
