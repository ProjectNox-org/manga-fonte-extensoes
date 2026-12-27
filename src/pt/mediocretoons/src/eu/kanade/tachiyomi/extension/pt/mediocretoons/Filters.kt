package eu.kanade.tachiyomi.extension.pt.mediocretoons

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.utils.firstInstanceOrNull
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal const val API_URL = "https://api.laranjatoons.com"
internal const val LIMIT = 24
internal const val FORMATS = "1,4,5,8,9,13"
private const val POPULAR = "populares"

private val readingStatuses = listOf("Interessado", "Lendo", "Lido", "Dropado", "Planejo Ler")

internal class LibraryFilter :
    UriPartFilter(
        "Minha conta no site",
        arrayOf(
            "Catálogo" to "",
            "Favoritos" to "favorites",
            "Continuar lendo" to "readings/continue/all",
            *readingStatuses.mapIndexed { index, name -> name to "readings/by-status/${index + 1}" }.toTypedArray(),
        ),
    )

internal class FormatFilter :
    UriPartFilter(
        "Formato",
        arrayOf(
            "Todos" to FORMATS,
            "Shoujo" to "4",
            "Comic" to "5",
            "Yaoi" to "8",
            "Yuri" to "9",
            "Hentai" to "10",
            "Mangá" to "13",
            "Inglês" to "1",
            "Comic 2 (IA)" to "50005",
            "Shoujo 2 (IA)" to "50004",
        ),
    )

internal class SortFilter :
    UriPartFilter(
        "Ordenar por",
        arrayOf(
            "Mais populares" to POPULAR,
            "Mais recentes" to "criada_em_desc",
            "A-Z" to "nome_asc",
            "Z-A" to "nome_desc",
            "Melhor avaliados" to "rating_desc",
            "Mais capítulos" to "capitulos_desc",
        ),
    )

internal open class UriPartFilter(
    displayName: String,
    private val options: Array<Pair<String, String>>,
) : Filter.Select<String>(displayName, options.map { it.first }.toTypedArray()) {
    val selected get() = options[state].second
}

@Serializable
internal class OptionDto(val id: Int, val nome: String)

internal class Choice(name: String, val id: Int) : Filter.CheckBox(name)

internal class StatusFilter :
    Filter.Group<Choice>(
        "Status",
        listOf(Choice("Em lançamento", 1), Choice("Finalizado", 2), Choice("Hiato", 3), Choice("Cancelado", 4)),
    )

internal class TagFilter(tags: List<OptionDto>) : Filter.Group<Choice>("Tags", tags.map { Choice(it.nome, it.id) })
internal class HideAdult : Filter.CheckBox("Ocultar conteúdo adulto")

private fun Filter.Group<Choice>.selectedIds() = state.filter { it.state }.joinToString(",") { it.id.toString() }.ifEmpty { null }

internal fun FilterList.searchUrl(page: Int, query: String): HttpUrl {
    val path = firstInstanceOrNull<LibraryFilter>()?.selected.orEmpty()
    val url = "$API_URL/${path.ifEmpty { "obras/buscar" }}".toHttpUrl().newBuilder()

    url.addQueryParameter("limite", LIMIT.toString())
    url.addQueryParameter("pagina", page.toString())
    if (path.isNotEmpty()) {
        if (query.isNotBlank()) {
            when (path) {
                "favorites" -> url.addQueryParameter("busca", query.trim())
                "readings/continue/all" -> url.addQueryParameter("q", query.trim().take(80))
            }
        }
        return url.build()
    }
    url.addQueryParameter("temCapitulo", "true")
    url.addQueryParameter("formato", firstInstanceOrNull<FormatFilter>()?.selected ?: FORMATS)
    url.addQueryParameter("ordenarPor", firstInstanceOrNull<SortFilter>()?.selected ?: POPULAR)
    if (query.isNotBlank()) url.addQueryParameter("string", query.trim())
    firstInstanceOrNull<StatusFilter>()?.selectedIds()?.let { url.addQueryParameter("status", it) }
    firstInstanceOrNull<TagFilter>()?.selectedIds()?.let { url.addQueryParameter("tags", it) }
    if (firstInstanceOrNull<HideAdult>()?.state == true) url.addQueryParameter("ocultar_adulto", "1")
    return url.build()
}
