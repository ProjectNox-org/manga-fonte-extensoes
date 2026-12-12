package eu.kanade.tachiyomi.extension.pt.projectnox

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable

@Serializable
class NoxTagDto(
    val id: String = "",
    val name: String = "",
    val slug: String = "",
    val kind: String = "",
)

@Serializable
class NoxTagsResponseDto(
    val tags: List<NoxTagDto> = emptyList(),
)

class SortOption(val label: String, val value: String)

class SortFilter(
    options: Array<SortOption>,
) : Filter.Select<String>("Ordenar por", options.map { it.label }.toTypedArray()) {
    private val optionValues = options.map { it.value }
    val selectedValue: String get() = optionValues.getOrElse(state) { "views" }
}

class KindOption(val label: String, val value: String)

class KindFilter(
    options: Array<KindOption>,
) : Filter.Select<String>("Tipo de obra", options.map { it.label }.toTypedArray()) {
    private val optionValues = options.map { it.value }
    val selectedValue: String get() = optionValues.getOrElse(state) { "" }
}

class StatusOption(val label: String, val value: String)

class StatusFilter(
    options: Array<StatusOption>,
) : Filter.Select<String>("Status", options.map { it.label }.toTypedArray()) {
    private val optionValues = options.map { it.value }
    val selectedValue: String get() = optionValues.getOrElse(state) { "" }
}

class CatalogModeOption(val label: String, val value: String)

class CatalogModeFilter(
    options: Array<CatalogModeOption>,
) : Filter.Select<String>("Classificação do catálogo", options.map { it.label }.toTypedArray()) {
    private val optionValues = options.map { it.value }
    val selectedValue: String get() = optionValues.getOrElse(state) { "default" }
}

class TagCheckBox(
    name: String,
    val slug: String,
) : Filter.CheckBox(name, false)

class GenreGroupFilter(
    title: String,
    tags: List<TagCheckBox>,
) : Filter.Group<TagCheckBox>(title, tags)

object ProjectNoxFilters {
    val sortOptions = arrayOf(
        SortOption("Mais populares", "views"),
        SortOption("Atualizados recentemente", "recent"),
        SortOption("Melhor avaliados", "rating"),
        SortOption("Mais recentes no site", "newest"),
        SortOption("Ordem alfabética (A-Z)", "title"),
    )

    val kindOptions = arrayOf(
        KindOption("Todos os tipos", ""),
        KindOption("Mangá", "MANGA"),
        KindOption("Manhwa", "MANHWA"),
        KindOption("Manhua", "MANHUA"),
        KindOption("Webtoon", "WEBTOON"),
        KindOption("Novel / Outro", "OTHER"),
    )

    val statusOptions = arrayOf(
        StatusOption("Todos os status", ""),
        StatusOption("Em lançamento", "ONGOING"),
        StatusOption("Concluído", "COMPLETED"),
        StatusOption("Em hiato", "HIATUS"),
        StatusOption("Cancelado", "CANCELLED"),
    )

    val catalogModeOptions = arrayOf(
        CatalogModeOption("Usar configuração da extensão", "default"),
        CatalogModeOption("Apenas catálogo normal", "safe"),
        CatalogModeOption("Apenas catálogo adulto (+18)", "adult"),
        CatalogModeOption("Normal + adulto (+18) se autorizado", "all"),
    )

    private val defaultTags = listOf(
        NoxTagDto(name = "Ação", slug = "acao", kind = "GENRE"),
        NoxTagDto(name = "Aventura", slug = "aventura", kind = "GENRE"),
        NoxTagDto(name = "Comédia", slug = "comedia", kind = "GENRE"),
        NoxTagDto(name = "Drama", slug = "drama", kind = "GENRE"),
        NoxTagDto(name = "Fantasia", slug = "fantasia", kind = "GENRE"),
        NoxTagDto(name = "Mistério", slug = "misterio", kind = "GENRE"),
        NoxTagDto(name = "Psicológico", slug = "psicologico", kind = "GENRE"),
        NoxTagDto(name = "Romance", slug = "romance", kind = "GENRE"),
        NoxTagDto(name = "Seinen", slug = "seinen", kind = "GENRE"),
        NoxTagDto(name = "Shounen", slug = "shounen", kind = "GENRE"),
        NoxTagDto(name = "Sobrenatural", slug = "sobrenatural", kind = "GENRE"),
        NoxTagDto(name = "Suspense", slug = "suspense", kind = "GENRE"),
    )

    fun buildFilterList(
        tags: List<NoxTagDto>,
        adultAllowed: Boolean,
    ): FilterList {
        val effectiveTags = tags.ifEmpty { defaultTags }
        val genres = effectiveTags.filter { it.kind.equals("GENRE", ignoreCase = true) || it.kind.isBlank() }
        val themes = effectiveTags.filter { !it.kind.equals("GENRE", ignoreCase = true) && it.kind.isNotBlank() }

        val filters = mutableListOf<Filter<*>>(
            SortFilter(sortOptions),
            KindFilter(kindOptions),
            StatusFilter(statusOptions),
        )

        if (adultAllowed) {
            filters += CatalogModeFilter(catalogModeOptions)
        }

        if (genres.isNotEmpty()) {
            filters += GenreGroupFilter(
                "Gêneros",
                genres.distinctBy { it.slug }.map { TagCheckBox(it.name, it.slug) },
            )
        }

        if (themes.isNotEmpty()) {
            filters += GenreGroupFilter(
                "Tags",
                themes.distinctBy { it.slug }.map { TagCheckBox(it.name, it.slug) },
            )
        }

        return FilterList(filters)
    }
}
