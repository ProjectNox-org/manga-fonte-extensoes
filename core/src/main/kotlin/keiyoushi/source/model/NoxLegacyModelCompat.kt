package keiyoushi.source.model

/**
 * Compatibility shim for Nox units that predate the upstream `genres`/`scanlators` API.
 *
 * Upstream f8ef75b replaced the singular `genre`/`scanlator` members with lists. Legacy Nox
 * units still assign and read the singular form; these extensions keep them compiling without
 * rewriting each unit.
 */
@Deprecated("Use genres", ReplaceWith("genres"))
var SManga.genre: String?
    get() = genres.joinToString(", ")
    set(value) {
        genres = value
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
    }

@Deprecated("Use scanlators", ReplaceWith("scanlators"))
var SChapter.scanlator: String?
    get() = scanlators.joinToString(", ")
    set(value) {
        scanlators = listOfNotNull(value)
    }
