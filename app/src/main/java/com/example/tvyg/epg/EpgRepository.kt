package com.example.tvyg.epg

import android.content.Context
import com.example.tvyg.m3u.HttpConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Descarga y parsea la guía XMLTV de una lista, con caché en disco.
 *
 * El fichero se guarda tal cual llega (muchos servidores entregan .xml.gz) y se
 * vuelve a parsear en cada arranque en frío: guardar el resultado ya procesado
 * costaría más código del que ahorra, porque la ventana temporal que interesa
 * cambia cada vez.
 */
class EpgRepository(context: Context) {

    private val cacheDir = File(context.applicationContext.cacheDir, "epg").apply { mkdirs() }

    /**
     * @param wantedChannelIds los tvg-id de la lista, para descartar de golpe los
     *        miles de canales de la guía que no se van a mostrar.
     * @return la guía, o [EpgGuide.EMPTY] si no se pudo obtener.
     */
    fun load(epgUrl: String, wantedChannelIds: Set<String>): EpgGuide {
        val cacheFile = cacheFile(epgUrl)
        val fresh = cacheFile.exists() &&
                System.currentTimeMillis() - cacheFile.lastModified() < CACHE_TTL_MS

        if (!fresh) {
            runCatching { download(epgUrl, cacheFile) }
        }
        if (!cacheFile.exists() || cacheFile.length() == 0L) return EpgGuide.EMPTY

        val now = System.currentTimeMillis()
        return runCatching {
            openMaybeGzipped(cacheFile).use { input ->
                EpgGuide(
                    XmltvParser.parse(
                        input = input,
                        wantedChannelIds = wantedChannelIds,
                        fromMillis = now - WINDOW_BEFORE_MS,
                        toMillis = now + WINDOW_AFTER_MS
                    )
                )
            }
        }.getOrDefault(EpgGuide.EMPTY)
    }

    private fun download(epgUrl: String, target: File) {
        // Se escribe a un temporal para no dejar una guía a medias si se corta.
        val temp = File(target.parentFile, "${target.name}.tmp")
        HttpConfig.fetch(epgUrl).use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        if (target.exists()) target.delete()
        temp.renameTo(target)
    }

    /**
     * Muchas guías se sirven comprimidas con la extensión disimulada, así que en
     * lugar de mirar la URL se comprueban los dos bytes mágicos de gzip.
     */
    private fun openMaybeGzipped(file: File): InputStream {
        val input = PushbackInputStream(BufferedInputStream(file.inputStream()), 2)
        val signature = ByteArray(2)
        val read = input.read(signature)
        if (read > 0) input.unread(signature, 0, read)

        val isGzip = read == 2 &&
                signature[0] == GZIP_MAGIC_FIRST &&
                signature[1] == GZIP_MAGIC_SECOND

        return if (isGzip) GZIPInputStream(input) else input
    }

    private fun cacheFile(epgUrl: String) =
        File(cacheDir, "${epgUrl.hashCode().toUInt()}.xmltv")

    companion object {
        private val CACHE_TTL_MS = TimeUnit.HOURS.toMillis(6)

        /** Se conserva algo de pasado para el programa que ya había empezado. */
        private val WINDOW_BEFORE_MS = TimeUnit.HOURS.toMillis(4)
        private val WINDOW_AFTER_MS = TimeUnit.HOURS.toMillis(24)

        private const val GZIP_MAGIC_FIRST = 0x1f.toByte()
        private const val GZIP_MAGIC_SECOND = 0x8b.toByte()
    }
}
