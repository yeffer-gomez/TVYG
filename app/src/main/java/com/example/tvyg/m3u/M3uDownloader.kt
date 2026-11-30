package com.example.tvyg.m3u

import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Descarga el contenido de texto de una lista M3U.
 */
object M3uDownloader {

    /** @throws Exception si la descarga falla. */
    fun download(url: String): String {
        return HttpConfig.fetch(url).use { stream ->
            BufferedReader(InputStreamReader(stream)).use { it.readText() }
        }
    }
}
