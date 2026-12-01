package com.example.tvyg.parental

import android.content.Context
import com.example.tvyg.m3u.M3uChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Bloqueo de contenido para adultos mediante un PIN de 4 dígitos.
 *
 * El PIN no se guarda en claro: se deriva con PBKDF2 y una sal aleatoria. El
 * desbloqueo vive solo en memoria, así que cerrar la app vuelve a bloquear la
 * categoría +18 aunque el PIN se haya introducido antes.
 *
 * Sin PIN configurado se considera bloqueado: los canales para adultos no se
 * mezclan en «Todos», favoritos, recientes ni en el buscador hasta que alguien
 * configure el PIN y lo introduzca.
 */
class ParentalControl private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Desbloqueado en esta sesión (se pierde al morir el proceso). */
    @Volatile
    var isUnlocked: Boolean = false
        private set

    val hasPin: Boolean
        get() = !prefs.getString(KEY_PIN, null).isNullOrEmpty()

    /** Guarda un PIN nuevo. No desbloquea: quien lo crea desde ajustes sigue bloqueado. */
    fun setPin(pin: String) {
        require(isValidPin(pin)) { "El PIN debe tener 4 dígitos" }
        prefs.edit().putString(KEY_PIN, PinDigest.create(pin)).apply()
    }

    fun verify(pin: String): Boolean {
        if (!isValidPin(pin)) return false
        val stored = prefs.getString(KEY_PIN, null) ?: return false
        return PinDigest.verify(pin, stored)
    }

    /** @return true si el PIN era correcto; en ese caso queda desbloqueado. */
    fun unlock(pin: String): Boolean {
        val ok = verify(pin)
        if (ok) isUnlocked = true
        return ok
    }

    fun lock() {
        isUnlocked = false
    }

    fun clearPin() {
        prefs.edit().remove(KEY_PIN).apply()
        isUnlocked = false
    }

    companion object {
        private const val PREFS_NAME = "ParentalControl"
        private const val KEY_PIN = "pin"

        @Volatile
        private var instance: ParentalControl? = null

        fun get(context: Context): ParentalControl =
            instance ?: synchronized(this) {
                instance ?: ParentalControl(context).also { instance = it }
            }

        fun isValidPin(pin: String): Boolean = pin.length == 4 && pin.all(Char::isDigit)

        /**
         * Marcadores que identifican una categoría para adultos. Xuper la llama
         * «18+»; las listas IPTV usan «Adultos», «XXX», «Erótico»…
         */
        private val ADULT_MARKERS = listOf(
            "18+",
            "+18",
            "adult",
            "xxx",
            "porn",
            "erotic",
            "erótic",
            "erotik"
        )

        fun isAdultCategory(name: String): Boolean {
            val normalized = name.trim().lowercase(Locale.ROOT).replace(" ", "")
            if (normalized.isEmpty()) return false
            return ADULT_MARKERS.any(normalized::contains)
        }

        /** Un canal es adulto si pertenece a alguna categoría marcada como tal. */
        fun isAdultChannel(channel: M3uChannel): Boolean =
            channel.allGroups.any(::isAdultCategory)
    }
}

/**
 * Derivación y comprobación del PIN. Separado de [ParentalControl] para poder
 * probarlo sin Android.
 */
object PinDigest {

    private const val ITERATIONS = 60_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    private val algorithms = listOf("PBKDF2WithHmacSHA256", "PBKDF2WithHmacSHA1")

    fun create(pin: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val (algorithm, hash) = derive(pin, salt)
        return "$algorithm\$${salt.toHex()}\$${hash.toHex()}"
    }

    fun verify(pin: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 3) return false

        val salt = parts[1].fromHex() ?: return false
        val expected = parts[2].fromHex() ?: return false
        val actual = try {
            derive(pin, salt, parts[0]).second
        } catch (e: Exception) {
            return false
        }
        return MessageDigest.isEqual(expected, actual)
    }

    private fun derive(
        pin: String,
        salt: ByteArray,
        preferred: String? = null
    ): Pair<String, ByteArray> {
        val candidates = if (preferred != null) listOf(preferred) else algorithms
        var last: Exception? = null

        for (algorithm in candidates) {
            val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_BITS)
            try {
                val secret = SecretKeyFactory.getInstance(algorithm)
                    .generateSecret(spec)
                    .encoded
                return algorithm to secret
            } catch (e: Exception) {
                last = e
            } finally {
                spec.clearPassword()
            }
        }
        throw last ?: IllegalStateException("Sin algoritmo PBKDF2")
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray? {
        if (length % 2 != 0) return null
        return try {
            ByteArray(length / 2) { index ->
                substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        } catch (e: NumberFormatException) {
            null
        }
    }
}
