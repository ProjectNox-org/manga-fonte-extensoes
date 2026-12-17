package eu.kanade.tachiyomi.extension.pt.ascenderscan

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

internal fun getFilters() = FilterList(
    SortFilter(),
    GenreFilter(),
)

internal class SortFilter : Filter.Select<String>("Ordenar por", SORT_LABELS) {
    val sortKey: String
        get() = SORT_KEYS.getOrElse(state) { "recent" }
}

internal class GenreFilter : Filter.Select<String>("Gênero", GENRE_OPTIONS) {
    val genreValue: String
        get() = GENRES.getOrNull(state - 1).orEmpty()
}

private val SORT_LABELS = arrayOf("Mais Recentes", "Mais Populares", "Mais Lidos")
private val SORT_KEYS = listOf("recent", "hot", "most")

private val GENRES = listOf(
    "Ação",
    "Aventura",
    "Comédia",
    "Drama",
    "Fantasia",
    "Horror",
    "Mistério",
    "Romance",
    "Sci-Fi",
    "Slice of Life",
    "Culinária",
    "Supernatural",
    "Esportes",
    "Histórico",
    "Psicológico",
    "Ecchi",
    "Isekai",
    "Shounen",
    "Shoujo",
    "Seinen",
    "Josei",
    "Yaoi",
    "Yuri",
    "Mahou Shoujo",
    "Mecha",
    "Policial",
    "Artes Marciais",
    "Reencarnação",
    "Sistema",
    "Harem",
    "Vilã",
    "Dungeons",
)

private val GENRE_OPTIONS = arrayOf("Todos os gêneros") + GENRES.toTypedArray()
