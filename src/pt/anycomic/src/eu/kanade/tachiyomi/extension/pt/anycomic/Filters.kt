package eu.kanade.tachiyomi.extension.pt.anycomic

import eu.kanade.tachiyomi.source.model.Filter

internal class Tag(name: String, val value: String) : Filter.CheckBox(name)

internal class Separator : Filter.Separator()

internal class SortFilter :
    Filter.Select<String>(
        "Ordenar por",
        arrayOf(
            "Mais recentes",
            "Mais antigos",
            "Mais populares",
            "Últimos lançamentos",
            "Descobrir",
            "Título (A-Z)",
            "Título (Z-A)",
            "Autor (A-Z)",
            "Autor (Z-A)",
        ),
    ) {
    fun toQuery() = SORTS.getOrNull(state) ?: "data_desc"
}

internal class AdultFilter : Filter.Select<String>("Classificação", arrayOf("Qualquer", "Livre (sem +18)", "+18 (adulto)")) {
    fun toQuery() = when (state) {
        1 -> "false"
        2 -> "true"
        else -> null
    }
}

internal class AuthorFilter : Filter.Text("Autor")

// Tags expostas pelo filtro da própria listagem do site (/Manga).
internal class TagFilter :
    Filter.Group<Tag>(
        "Gênero",
        listOf(
            Tag("4-koma", "4-koma"),
            Tag("absolute cinema", "absolute cinema"),
            Tag("adaptation", "adaptation"),
            Tag("aliens", "aliens"),
            Tag("animals", "animals"),
            Tag("anthology", "anthology"),
            Tag("apocalipse", "apocalipse"),
            Tag("arte foda", "arte foda"),
            Tag("artes marciais", "artes marciais"),
            Tag("aventura", "aventura"),
            Tag("award winning", "award winning"),
            Tag("ação", "ação"),
            Tag("battle / action", "battle / action"),
            Tag("boys' love", "boys' love"),
            Tag("colorido", "colorido"),
            Tag("comic", "comic"),
            Tag("comédia", "comédia"),
            Tag("construção", "construção"),
            Tag("cooking", "cooking"),
            Tag("coreana", "coreana"),
            Tag("crime", "crime"),
            Tag("crossdressing", "crossdressing"),
            Tag("cultivo", "cultivo"),
            Tag("culto", "culto"),
            Tag("delinquents", "delinquents"),
            Tag("demônios", "demônios"),
            Tag("doujinshi", "doujinshi"),
            Tag("dragões", "dragões"),
            Tag("drama", "drama"),
            Tag("dungeon", "dungeon"),
            Tag("ecchi", "ecchi"),
            Tag("escola", "escola"),
            Tag("escolar", "escolar"),
            Tag("esporte", "esporte"),
            Tag("esportes", "esportes"),
            Tag("estratégia", "estratégia"),
            Tag("evolução", "evolução"),
            Tag("fantasia", "fantasia"),
            Tag("ficção científica", "ficção científica"),
            Tag("full collor", "full collor"),
            Tag("full color", "full color"),
            Tag("genderswap", "genderswap"),
            Tag("ghosts", "ghosts"),
            Tag("girls' love", "girls' love"),
            Tag("gore", "gore"),
            Tag("gyaru", "gyaru"),
            Tag("gênio", "gênio"),
            Tag("harém", "harém"),
            Tag("heterossexual", "heterossexual"),
            Tag("historical", "historical"),
            Tag("histórico", "histórico"),
            Tag("horror", "horror"),
            Tag("incest", "incest"),
            Tag("isekai", "isekai"),
            Tag("jogo", "jogo"),
            Tag("jogos", "jogos"),
            Tag("kemonomimi", "kemonomimi"),
            Tag("litrpg", "litrpg"),
            Tag("loli", "loli"),
            Tag("long strip", "long strip"),
            Tag("luta", "luta"),
            Tag("mafia", "mafia"),
            Tag("magia", "magia"),
            Tag("magical girls", "magical girls"),
            Tag("maldição", "maldição"),
            Tag("mecha", "mecha"),
            Tag("medical", "medical"),
            Tag("militar", "militar"),
            Tag("military", "military"),
            Tag("mistério", "mistério"),
            Tag("monster girls", "monster girls"),
            Tag("monstros", "monstros"),
            Tag("murim", "murim"),
            Tag("music", "music"),
            Tag("ninja", "ninja"),
            Tag("oda gênio", "oda gênio"),
            Tag("office workers", "office workers"),
            Tag("oneshot", "oneshot"),
            Tag("overpower", "overpower"),
            Tag("peak", "peak"),
            Tag("peak arte", "peak arte"),
            Tag("petel o leal", "petel o leal"),
            Tag("philosophical", "philosophical"),
            Tag("police", "police"),
            Tag("post-apocalyptic", "post-apocalyptic"),
            Tag("psicológico", "psicológico"),
            Tag("pós-apocalíptico", "pós-apocalíptico"),
            Tag("realidade virtual", "realidade virtual"),
            Tag("reencarnação", "reencarnação"),
            Tag("regressão", "regressão"),
            Tag("reincarnation", "reincarnation"),
            Tag("retorno", "retorno"),
            Tag("reverse harem", "reverse harem"),
            Tag("romance", "romance"),
            Tag("samurai", "samurai"),
            Tag("seinen", "seinen"),
            Tag("self-published", "self-published"),
            Tag("sexual violence", "sexual violence"),
            Tag("shota", "shota"),
            Tag("shounen", "shounen"),
            Tag("sistema", "sistema"),
            Tag("slice of life", "slice of life"),
            Tag("sobrenatural", "sobrenatural"),
            Tag("sobrevivência", "sobrevivência"),
            Tag("super poderes", "super poderes"),
            Tag("superhero", "superhero"),
            Tag("superpoder", "superpoder"),
            Tag("survival", "survival"),
            Tag("suspense", "suspense"),
            Tag("tela de sistema", "tela de sistema"),
            Tag("thriller", "thriller"),
            Tag("time travel", "time travel"),
            Tag("traditional games", "traditional games"),
            Tag("tragédia", "tragédia"),
            Tag("traição", "traição"),
            Tag("vampires", "vampires"),
            Tag("viagem no tempo", "viagem no tempo"),
            Tag("vida escolar", "vida escolar"),
            Tag("video games", "video games"),
            Tag("villainess", "villainess"),
            Tag("vingança", "vingança"),
            Tag("virtual reality", "virtual reality"),
            Tag("web comic", "web comic"),
            Tag("wuxia", "wuxia"),
            Tag("yandere", "yandere"),
            Tag("zombies", "zombies"),
        ),
    ) {
    fun toQuery() = state.filter { it.state }.firstOrNull()?.value
}

private val SORTS = arrayOf("data_desc", "data_asc", "popular", "latest", "discover", "titulo_asc", "titulo_desc", "autor_asc", "autor_desc")
