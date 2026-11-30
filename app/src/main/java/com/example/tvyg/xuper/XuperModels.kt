package com.example.tvyg.xuper

/** Resultado de `v3/searchByName` ya normalizado para la ficha. */
data class XuperSearchItem(
    val id: String,
    val title: String,
    val kind: String,
    val year: String = "",
    val episodeCount: Int = 0,
    /** Referencia estable que el reproductor sabe resolver. */
    val ref: String
)

/** Un capítulo devuelto por `v4/getItemData`. */
data class XuperChapter(
    val number: Int,
    val contentId: String,
    val name: String = "",
    val duration: String = ""
)

/** Serie de Xuper con sus capítulos, ya lista para pintar como temporada. */
data class XuperSeries(
    val ref: String,
    val title: String,
    val chapters: List<XuperChapter>,
    /** Número de temporada leído del título (`Breaking Bad T5` → 5). */
    val season: Int? = null
)

/** Canal en vivo devuelto por `v6/getLiveData`. */
data class XuperLiveChannel(
    val code: String,
    val title: String,
    val number: Int = 0,
    val logo: String = "",
    /** Categorías del portal en las que aparece el canal (Deportes, México…). */
    val groups: List<String> = emptyList()
)

/** CDN de directo seleccionado: servidor sin esquema y query de autorización. */
data class XuperLiveCdn(
    val host: String,
    val auth: String
)

/** Señal de directo devuelta por `v4/startPlayLive`. */
data class XuperLiveSignal(
    val playCode: String,
    val license: String
)

/** Fuente reproducible: URL directa del CDN y cabeceras que exige. */
data class XuperPlayable(
    val url: String,
    val headers: Map<String, String>,
    val expiresInSeconds: Int? = null
)

/** Referencia interna `magis1:<tipo>:<capítulo>:<contentId>`. */
data class XuperRef(
    val contentId: String,
    val programType: String,
    val episode: Int = 0
) {
    val isSeries: Boolean
        get() = programType in SERIES_TYPES

    companion object {
        val SERIES_TYPES = setOf("teleplay", "series", "variety")
    }
}

/** CDN libre devuelto por `v15/getSlbInfo`. */
data class XuperCdn(
    val base: String,
    val auth: String
)

/** Error del portal con el `returnCode` original, útil para distinguir sesión caducada. */
class XuperException(
    val code: String,
    message: String
) : Exception(message)
