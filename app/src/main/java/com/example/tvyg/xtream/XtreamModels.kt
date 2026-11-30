package com.example.tvyg.xtream

/** Una serie del catálogo de un portal Xtream. */
data class XtreamSeries(
    val id: String,
    val name: String,
    val cover: String = "",
    val category: String = ""
)

/** Un episodio, con la URL de reproducción ya construida. */
data class XtreamEpisode(
    val id: String,
    val title: String,
    val season: Int,
    val number: Int,
    val url: String
)
