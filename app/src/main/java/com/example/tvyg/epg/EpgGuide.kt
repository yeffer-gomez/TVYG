package com.example.tvyg.epg

/**
 * Guía ya cargada: programas por identificador de canal, ordenados por hora.
 */
class EpgGuide(private val byChannel: Map<String, List<EpgProgramme>>) {

    val isEmpty: Boolean get() = byChannel.isEmpty()

    val channelCount: Int get() = byChannel.size

    /**
     * Qué se emite ahora en [channelId] y qué viene después. Si la guía no
     * cubre este momento, [NowAndNext.now] es null y [NowAndNext.next] apunta al
     * primer programa futuro.
     */
    fun nowAndNext(channelId: String, now: Long = System.currentTimeMillis()): NowAndNext {
        if (channelId.isEmpty()) return EMPTY_SLOT

        val programmes = byChannel[channelId] ?: return EMPTY_SLOT
        val index = programmes.indexOfFirst { it.endMillis > now }
        if (index < 0) return EMPTY_SLOT

        val candidate = programmes[index]
        return if (candidate.isOnAir(now)) {
            NowAndNext(candidate, programmes.getOrNull(index + 1))
        } else {
            NowAndNext(null, candidate)
        }
    }

    companion object {
        val EMPTY = EpgGuide(emptyMap())
        private val EMPTY_SLOT = NowAndNext(null, null)
    }
}

/**
 * Guía en memoria compartida entre la rejilla y el reproductor, por el mismo
 * motivo que [com.example.tvyg.m3u.ChannelStore]: no cabe en un Intent.
 */
object EpgStore {

    @Volatile
    var guide: EpgGuide = EpgGuide.EMPTY
        private set

    /** Lista a la que pertenece la guía cargada, para no mezclar secciones. */
    @Volatile
    private var loadedFor: String = ""

    fun set(guide: EpgGuide, playlistId: String) {
        this.guide = guide
        this.loadedFor = playlistId
    }

    fun isLoadedFor(playlistId: String): Boolean =
        loadedFor == playlistId && !guide.isEmpty

    fun clear() {
        guide = EpgGuide.EMPTY
        loadedFor = ""
    }
}
