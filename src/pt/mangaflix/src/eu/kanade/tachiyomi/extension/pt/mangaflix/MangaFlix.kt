package eu.kanade.tachiyomi.extension.pt.mangaflix

import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class MangaFlix :
    KeiSource(),
    ConfigurableSource {

    private val apiUrl = "https://api.mangaflix.net/v1"

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2)

    private val preferences by getPreferencesLazy()

    private val showAdult: Boolean
        get() = showAdultFromPreference(preferences.getBoolean(PREF_SHOW_ADULT, DEFAULT_SHOW_ADULT))

    private var genresList: List<Genre> = emptyList()
    private var cachedGenres: List<GenreItemDto>? = null
    private var adultCatalogCache: List<SManga>? = null

    // ============================== Popular ===============================
    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val result = client.get("$apiUrl/browse?include_adult=$showAdult", Fetch.XHR).parseAs<BrowseResponseDto>()
        val popularSection = result.data.firstOrNull { it.key == "most-read" }

        val mangas = popularSection?.items?.let { itemsElement ->
            itemsElement.parseAs<List<MangaDto>>()
                .filter { shouldIncludeAdultContent(showAdult, it.is_adult) }
                .map { it.toSManga() }
        } ?: emptyList()

        val adultCatalog = if (showAdult) adultCatalog().take(20) else emptyList()
        return MangasPage((mangas + adultCatalog).distinctBy { it.url }, false)
    }

    // =============================== Latest ===============================
    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val result = client.get("$apiUrl/latest-releases?selected_language=pt-br&include_adult=$showAdult", Fetch.XHR)
            .parseAs<LatestResponseDto>()
        val mangas = result.data
            .filter { shouldIncludeAdultContent(showAdult, it.is_adult) }
            .map { it.toSManga() }
        return MangasPage(mangas, false)
    }

    // =============================== Search ===============================
    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotEmpty()) {
            val result = client.get("$apiUrl/search/mangas?query=$query&selected_language=pt-br&include_adult=$showAdult", Fetch.XHR)
                .parseAs<SearchResponseDto>()
            val adultIds = if (showAdult) emptySet() else adultGenreIds()
            val mangas = result.data.works
                .filter { work -> adultIds.none { it in work.genres } }
                .map { item ->
                    SManga.create().apply {
                        title = item.name
                        thumbnailUrl = item.poster?.default_url
                        description = item.description
                        genres = item.genres.mapNotNull { id -> genresList.find { it.id == id }?.name }
                        url = "/br/manga/${item._id}"
                    }
                }
            val adultMatches = if (showAdult) {
                adultCatalog().filter { it.title.contains(query, ignoreCase = true) }
            } else {
                emptyList()
            }
            return MangasPage((mangas + adultMatches).distinctBy { it.url }, false)
        }

        val genreId = filters.firstInstanceOrNull<GenreFilter>()?.state?.firstOrNull { it.state }?.id
            ?: return getLatestMangaList(page)

        val offset = (page - 1) * 20
        val result = client.get("$apiUrl/genres/$genreId/mangas/?offset=$offset&limit=20&include_adult=$showAdult", Fetch.XHR)
            .parseAs<GenreResponseDto>()
        val mangas = result.data
            .filter { shouldIncludeAdultContent(showAdult, it.is_adult) }
            .map { it.toSManga() }
        val totalItems = result.metadata?.total ?: 0

        return MangasPage(mangas, offset + result.data.size < totalItems)
    }

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = fetchGenres()
        .filter { shouldIncludeAdultContent(showAdult, it.adult) }
        .toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList {
        data ?: return FilterList()
        genresList = data.parseAs<List<GenreItemDto>>().map { Genre(it.name, it._id) }
        return FilterList(GenreFilter(genresList))
    }

    // =========================== Manga Details ============================
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val id = manga.url.substringAfterLast("/")
        val details = client.get("$apiUrl/mangas/$id", Fetch.XHR).parseAs<MangaDetailsResponseDto>().data

        val updatedManga = SManga.create().apply {
            url = manga.url
            title = details.name
            thumbnailUrl = details.poster?.default_url
            description = details.description
            genres = details.genres.map { it.name }
            author = details.chapters.firstOrNull()?.owners?.firstOrNull()?.name
            status = SManga.Status.UNKNOWN
        }

        val chapterList = details.chapters.map { it.toSChapter() }

        return SMangaUpdate(updatedManga, chapterList)
    }

    // =============================== Pages ================================
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = chapter.url.substringAfterLast("/")
        val result = client.get("$apiUrl/chapters/$id?selected_language=pt-br", Fetch.XHR).parseAs<ChapterDetailsResponseDto>()
        return result.data.images.mapIndexed { index, image ->
            Page(index, imageUrl = image.default_url)
        }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_SHOW_ADULT
            title = "Exibir conteúdo +18"
            summary = "Inclui obras classificadas como adultas pela fonte."
            setDefaultValue(DEFAULT_SHOW_ADULT)
        }.also(screen::addPreference)
    }

    private suspend fun fetchGenres(): List<GenreItemDto> = cachedGenres ?: client
        .get("$apiUrl/genres?include_adult=true&selected_language=pt-br", Fetch.XHR)
        .parseAs<GenreListResponseDto>()
        .data
        .also { cachedGenres = it }

    private suspend fun adultGenreIds(): Set<String> = fetchGenres()
        .filter { it.adult }
        .map { it._id }
        .toSet()

    private suspend fun adultCatalog(): List<SManga> {
        adultCatalogCache?.let { return it }

        val adultGenre = fetchGenres()
            .filter { it.adult }
            .let { genres -> genres.firstOrNull { it.name.equals("Adulto", ignoreCase = true) } ?: genres.firstOrNull() }
            ?: return emptyList()

        val catalog = mutableListOf<SManga>()
        for (offset in ADULT_CATALOG_OFFSETS) {
            val page = client.get(
                "$apiUrl/genres/${adultGenre._id}/mangas/?offset=$offset&limit=$ADULT_CATALOG_LIMIT&include_adult=true",
                Fetch.XHR,
            ).parseAs<GenreResponseDto>().data
            if (page.isEmpty()) break
            catalog += page.map { it.toSManga() }
        }

        return catalog.also { adultCatalogCache = it }
    }

    private fun MangaDto.toSManga() = SManga.create().apply {
        title = name
        thumbnailUrl = poster?.default_url
        description = this@toSManga.description
        genres = this@toSManga.genres.map { it.name }
        url = "/br/manga/$_id"
    }

    companion object {
        private const val ADULT_CATALOG_LIMIT = 1000
        private val ADULT_CATALOG_OFFSETS = listOf(0, 1000)
    }
}

internal const val PREF_SHOW_ADULT = "show_adult_content"
internal const val DEFAULT_SHOW_ADULT = false

internal fun showAdultFromPreference(value: Boolean?): Boolean = value ?: DEFAULT_SHOW_ADULT

internal fun shouldIncludeAdultContent(showAdult: Boolean, isAdult: Boolean): Boolean = showAdult || !isAdult

private val chapterDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)

internal fun ChapterDto.toSChapter(): SChapter {
    val chapterNumberValue = number?.toFloatOrNull() ?: -1F
    val chapterName = name?.ifBlank { null } ?: number?.let { "Capítulo $it" } ?: "Capítulo"
    return SChapter.create().apply {
        chapterNumber = chapterNumberValue
        name = chapterName
        url = "/br/manga/${this@toSChapter._id}"
        dateUpload = chapterDateFormat.tryParseDateTime(iso_date, ZoneId.of("America/Sao_Paulo"))
        scanlators = owners.map { it.name }
    }
}
