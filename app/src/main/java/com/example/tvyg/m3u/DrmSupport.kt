package com.example.tvyg.m3u

import android.util.Base64
import androidx.media3.common.C
import java.util.UUID

/**
 * Traduce las directivas `#KODIPROP` de DRM al formato que entiende media3.
 *
 * Las listas IPTV usan dos variantes de `license_key`:
 *  - una URL de servidor de licencias (lo habitual en Widevine y PlayReady)
 *  - la clave en el propio valor, como `kid:key` en hexadecimal o como un JSON
 *    de claves ya formado (lo habitual en ClearKey)
 */
object DrmSupport {

    /** UUID del sistema DRM declarado, o null si no se reconoce. */
    fun uuidFor(licenseType: String): UUID? = when {
        licenseType.contains("widevine", ignoreCase = true) -> C.WIDEVINE_UUID
        licenseType.contains("playready", ignoreCase = true) -> C.PLAYREADY_UUID
        licenseType.contains("clearkey", ignoreCase = true) -> C.CLEARKEY_UUID
        else -> null
    }

    /** true si la licencia se pide a un servidor en lugar de venir en la lista. */
    fun isLicenseServer(licenseKey: String): Boolean =
        licenseKey.startsWith("http://", ignoreCase = true) ||
                licenseKey.startsWith("https://", ignoreCase = true)

    /**
     * Respuesta de licencia ClearKey lista para media3, o null si el valor no es
     * una clave embebida.
     *
     * Acepta el JSON de claves tal cual y el par `kid:key` en hexadecimal, que
     * hay que convertir al formato JSON Web Key (base64url sin relleno).
     */
    fun clearKeyResponse(licenseKey: String): ByteArray? {
        val value = licenseKey.trim()

        if (value.startsWith("{")) return value.toByteArray()

        val parts = value.split(':')
        if (parts.size != 2) return null

        val kid = hexToBase64Url(parts[0].trim()) ?: return null
        val key = hexToBase64Url(parts[1].trim()) ?: return null

        val json = """{"keys":[{"kty":"oct","kid":"$kid","k":"$key"}],"type":"temporary"}"""
        return json.toByteArray()
    }

    private fun hexToBase64Url(hex: String): String? {
        if (hex.length % 2 != 0 || hex.isEmpty()) return null

        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            val byte = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
            bytes[i] = byte.toByte()
        }
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
    }
}
