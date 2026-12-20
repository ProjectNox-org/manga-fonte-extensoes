package eu.kanade.tachiyomi.extension.pt.montetai

import eu.kanade.tachiyomi.source.model.Filter

open class SelectFilter(name: String, private val options: List<Pair<String, String>>) : Filter.Select<String>(name, options.map { it.first }.toTypedArray()) {
    val value get() = options[state].second
}

class MonteTaiSortFilter :
    SelectFilter(
        "Ordenar por",
        listOf(
            "Últimas atualizações" to "latest",
            "Adicionadas recentemente" to "new-manga",
            "Nome: A–Z" to "alphabet",
            "Mais vistas" to "views",
            "Em alta na semana" to "trending",
            "Melhor avaliadas" to "rating",
        ),
    )

class MonteTaiStatusFilter :
    SelectFilter(
        "Status",
        listOf(
            "Todos os status" to "",
            "Em andamento" to "on-going",
            "Concluída" to "end",
            "Cancelada" to "canceled",
            "Em pausa" to "on-hold",
            "Hiato" to "hiatus",
        ),
    )

class MonteTaiTypeFilter :
    SelectFilter(
        "Formato",
        listOf(
            "Todos os formatos" to "",
            "Mangá" to "manga",
            "Manhwa" to "manhwa",
            "Manhua" to "manhua",
            "Webtoon" to "webtoon",
        ),
    )

class MonteTaiGenreFilter(genres: List<Genre>) : SelectFilter("Gênero", listOf("Todos os gêneros" to "") + genres.map { it.name to it.slug })
