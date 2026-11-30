package com.example.tvyg.epg

/**
 * Un programa de la guía, ya resuelto a milisegundos de época.
 */
data class EpgProgramme(
    val channelId: String,
    val title: String,
    val startMillis: Long,
    val endMillis: Long
) {
    fun isOnAir(now: Long): Boolean = now in startMillis until endMillis

    /** Porcentaje emitido, para pintar una barra de progreso. */
    fun progress(now: Long): Int {
        val duration = endMillis - startMillis
        if (duration <= 0L) return 0
        return (((now - startMillis) * 100) / duration).toInt().coerceIn(0, 100)
    }
}

/** Lo que se está emitiendo y lo que viene después en un canal. */
data class NowAndNext(
    val now: EpgProgramme?,
    val next: EpgProgramme?
)
