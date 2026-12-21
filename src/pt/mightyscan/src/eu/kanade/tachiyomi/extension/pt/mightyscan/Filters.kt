package eu.kanade.tachiyomi.extension.pt.mightyscan

import eu.kanade.tachiyomi.source.model.Filter

open class SelectFilter(
    name: String,
    private val options: List<Pair<String, String?>>,
) : Filter.Select<String>(name, options.map { it.first }.toTypedArray()) {
    val value: String? get() = options.getOrNull(state)?.second
}

class SortFilter :
    SelectFilter(
        "Ordenar por",
        listOf(
            "Mais populares" to "views.desc,id.desc",
            "Mais recentes" to "updated_at.desc,id.desc",
            "Melhor avaliados" to "nota.desc,views.desc,id.desc",
            "Ordem alfabética (A–Z)" to "titulo.asc,id.desc",
            "Adicionados recentemente" to "created_at.desc,id.desc",
        ),
    )

class StatusFilter :
    SelectFilter(
        "Status",
        listOf(
            "Todos" to null,
            "Em Andamento" to "Em Andamento",
            "Concluído" to "Concluído",
            "Hiatus" to "Hiatus",
        ),
    )

class RatingFilter(includeAdult: Boolean = true) :
    SelectFilter(
        "Classificação",
        buildList {
            add("Todas" to null)
            if (includeAdult) add("18+" to "18+")
            add("16+" to "16+")
            add("-18" to "-18")
        },
    )

class PublicationFilter :
    SelectFilter(
        "Publicação",
        listOf(
            "Todas" to null,
            "Próprias (Mighty Scan)" to "propria",
            "Hospedadas" to "hospedada",
        ),
    )

class TagFilter(tags: List<String>) :
    SelectFilter(
        "Gênero / Tag",
        listOf("Todos" to null) + tags.map { it to it },
    )
