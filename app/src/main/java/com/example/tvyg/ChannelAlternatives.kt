package com.example.tvyg

import com.example.tvyg.m3u.M3uChannel

/**
 * Busca alternativas para un canal caído: muchos canales IPTV aparecen varias
 * veces con el mismo nombre pero enlaces distintos; si uno falla, se puede
 * intentar el siguiente automáticamente.
 */
object ChannelAlternatives {

    /**
     * Devuelve todos los canales con el mismo nombre que [channel] y URL distinta,
     * en el orden en que aparecen en la lista.
     */
    fun findAlternatives(
        channel: M3uChannel,
        allChannels: List<M3uChannel>
    ): List<M3uChannel> = allChannels.filter {
        it.name.equals(channel.name, ignoreCase = true) && it.url != channel.url
    }

    /**
     * Siguiente alternativa no intentada. Devuelve null si ya se probaron todas
     * o si no hay ninguna alternativa.
     */
    fun nextAlternative(
        channel: M3uChannel,
        allChannels: List<M3uChannel>,
        triedUrls: Set<String>
    ): M3uChannel? = findAlternatives(channel, allChannels)
        .firstOrNull { it.url !in triedUrls }
}
