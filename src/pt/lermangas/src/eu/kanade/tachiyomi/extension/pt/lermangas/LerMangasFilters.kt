package eu.kanade.tachiyomi.extension.pt.lermangas

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList

internal class OrderFilter :
    Filter.Select<String>(
        "Ordenar por",
        ORDER_OPTIONS.map { it.first }.toTypedArray(),
        0,
    ) {
    val selectedValue: String
        get() = ORDER_OPTIONS.getOrElse(state) { ORDER_OPTIONS.first() }.second
}

internal class TypeFilter :
    Filter.Select<String>(
        "Tipo",
        TYPE_OPTIONS.map { it.first }.toTypedArray(),
        0,
    ) {
    val selectedValue: String
        get() = TYPE_OPTIONS.getOrElse(state) { TYPE_OPTIONS.first() }.second
}

internal class IncludeGenreFilter :
    Filter.Select<String>(
        "Incluir gênero",
        INCLUDE_GENRE_OPTIONS.map { it.first }.toTypedArray(),
        0,
    ) {
    val selectedValue: String
        get() = INCLUDE_GENRE_OPTIONS.getOrElse(state) { INCLUDE_GENRE_OPTIONS.first() }.second
}

internal class ExcludeGenreFilter :
    Filter.Select<String>(
        "Excluir gênero",
        EXCLUDE_GENRE_OPTIONS.map { it.first }.toTypedArray(),
        0,
    ) {
    val selectedValue: String
        get() = EXCLUDE_GENRE_OPTIONS.getOrElse(state) { EXCLUDE_GENRE_OPTIONS.first() }.second
}

internal fun buildLerMangasFilterList(): FilterList = FilterList(
    OrderFilter(),
    TypeFilter(),
    IncludeGenreFilter(),
    ExcludeGenreFilter(),
)

internal val ORDER_OPTIONS = listOf(
    "Mais lidos da semana" to "popular",
    "Atualizados recentemente" to "recentes",
    "Melhor avaliação" to "nota",
    "Ordem alfabética (A-Z)" to "az",
)

internal val TYPE_OPTIONS = listOf(
    "Todos os tipos" to "",
    "Manhwa (Coreano)" to "MANHWA",
    "Mangá (Japonês)" to "MANGA",
    "Manhua (Chinês)" to "MANHUA",
)

internal val INCLUDE_GENRE_OPTIONS = listOf(
    "Todos os gêneros" to "",
    "Artes Marciais" to "artes-marciais",
    "Ação" to "acao",
    "Comédia" to "comedia",
    "Fantasia" to "fantasia",
    "Isekai" to "isekai",
    "Romance" to "romance",
    "Sistema & Dungeon" to "sistema",
    "Suspense & Terror" to "terror",
)

internal val EXCLUDE_GENRE_OPTIONS = listOf(
    "Nenhum" to "",
    "Sem Artes Marciais" to "artes-marciais",
    "Sem Ação" to "acao",
    "Sem Comédia" to "comedia",
    "Sem Fantasia" to "fantasia",
    "Sem Isekai" to "isekai",
    "Sem Romance" to "romance",
    "Sem Sistema & Dungeon" to "sistema",
    "Sem Suspense & Terror" to "terror",
)
