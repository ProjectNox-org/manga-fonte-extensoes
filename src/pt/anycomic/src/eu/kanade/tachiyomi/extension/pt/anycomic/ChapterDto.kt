package eu.kanade.tachiyomi.extension.pt.anycomic

import kotlinx.serialization.Serializable

// Lista embutida no HTML da página da obra: [{id, numero, nome, data, paginas, downloadable, url}, ...]
@Serializable
class ChapterDto(
    val numero: Int,
    val nome: String,
    val data: String,
    val url: String,
)
