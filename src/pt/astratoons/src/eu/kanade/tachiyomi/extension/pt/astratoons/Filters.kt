package eu.kanade.tachiyomi.extension.pt.astratoons

import eu.kanade.tachiyomi.source.model.Filter

internal class CheckBox(name: String, val value: String) : Filter.CheckBox(name)

internal class SortFilter :
    Filter.Select<String>(
        "Ordenar por",
        arrayOf("Atualizadas", "Novas", "Mais Lidas", "Nota", "Nº de Capítulos", "A-Z", "Z-A"),
    ) {
    fun toQuery() = when (state) {
        0 -> "atualizadas"
        1 -> "novas"
        2 -> "vistas"
        3 -> "nota"
        4 -> "capitulos"
        5 -> "az"
        6 -> "za"
        else -> "atualizadas"
    }
}

internal class StatusFilter :
    Filter.Select<String>(
        "Status",
        arrayOf("Todo Status", "Em andamento", "Completo", "Hiato", "Cancelado"),
    ) {
    fun toQuery() = when (state) {
        1 -> "OG"
        2 -> "CP"
        3 -> "HT"
        4 -> "CL"
        else -> ""
    }
}

internal class TypeFilter :
    Filter.Group<CheckBox>(
        "Tipos",
        listOf(
            CheckBox("Manhwa", "MH"),
            CheckBox("Manhua", "MU"),
            CheckBox("Webtoon", "WT"),
        ),
    )

internal class TagFilter :
    Filter.Group<CheckBox>(
        "Gêneros",
        listOf(
            CheckBox("Ação", "acao"),
            CheckBox("Artes Marciais", "artes-marciais"),
            CheckBox("Aventura", "aventura"),
            CheckBox("Comédia", "comedia"),
            CheckBox("Crime", "crime"),
            CheckBox("Cultivo", "cultivo"),
            CheckBox("Dança", "danca"),
            CheckBox("Drama", "drama"),
            CheckBox("Ecchi", "ecchi"),
            CheckBox("Esporte", "esporte"),
            CheckBox("Fantasia", "fantasia"),
            CheckBox("Harém", "harem"),
            CheckBox("Histórico", "historico"),
            CheckBox("Isekai", "isekai"),
            CheckBox("Iskai", "iskai"),
            CheckBox("Magia", "magia"),
            CheckBox("Mistério", "misterio"),
            CheckBox("Monstros", "monstros"),
            CheckBox("Murim", "murim"),
            CheckBox("Reencarnação", "reencarnacao"),
            CheckBox("Regressão", "regressao"),
            CheckBox("Romance", "romance"),
            CheckBox("Sci-fi", "sci-fi"),
            CheckBox("Seinen", "seinen"),
            CheckBox("Shounen", "shounen"),
            CheckBox("Silence", "silence"),
            CheckBox("Slice of Life", "slice-of-life"),
            CheckBox("Sobrenatural", "sobrenatural"),
            CheckBox("Super poderes", "super-poderes"),
            CheckBox("Suspense", "suspense"),
            CheckBox("Tragédia", "tragedia"),
            CheckBox("Troca de gênero", "troca-de-genero"),
            CheckBox("Viagem no tempo", "viagem-no-tempo"),
            CheckBox("Vida Cotidiana", "vida-cotidiana"),
            CheckBox("Vida Escolar", "vida-escolar"),
        ),
    )
