package eu.kanade.tachiyomi.extension.pt.mangaflix

import android.app.Application
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class MangaFlix :
    KeiSource(),
    ConfigurableSource {

    private val apiUrl = "https://api.mangaflix.net/v1"

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2)

    private val preferences = Injekt.get<Application>().getSharedPreferences("source_$id", 0)

    // The site splits its catalog by genre flags: /browse never returns adult works,
    // so "including" them means appending the adult catalog when the option is on.
    private val showAdult: Boolean
        get() = preferences.getBoolean(PREF_SHOW_ADULT, false)

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_SHOW_ADULT
            title = "Exibir conteúdo +18"
            summary = "Inclui obras classificadas como adultas pela fonte."
            setDefaultValue(false)
        }.also(screen::addPreference)
    }

    private var genresList: List<Genre> = emptyList()
    private var cachedGenres: List<GenreItemDto>? = null
    private var adultCatalogCache: List<SManga>? = null

    private suspend fun fetchGenres(): List<GenreItemDto> = cachedGenres ?: client
        .get("$apiUrl/genres?include_adult=true&selected_language=pt-br", Fetch.XHR)
        .parseAs<GenreListResponseDto>()
        .data
        .also { cachedGenres = it }

    private suspend fun adultGenreIds(): Set<String> = fetchGenres()
        .filter { it.adult }
        .map { it._id }
        .toSet()

    // ============================== Popular ===============================
    override suspend fun getPopularManga(page: Int): MangasPage {
        val result = client.get("$apiUrl/browse?include_adult=$showAdult", Fetch.XHR).parseAs<BrowseResponseDto>()
        val popularSection = result.data.firstOrNull { it.key == "most-read" }

        val mangas = popularSection?.items?.let { itemsElement ->
            itemsElement.parseAs<List<MangaDto>>().map { it.toSManga() }
        } ?: emptyList()

        val adultCatalog = if (showAdult) adultCatalog() else emptyList()
        return MangasPage((mangas + adultCatalog.take(20)).distinctBy { it.url }, false)
    }

    // The search endpoint does not index adult works, so they are matched locally from the adult catalog.
    private suspend fun adultCatalog(): List<SManga> {
        adultCatalogCache?.let { return it }
        val genres = fetchGenres().filter { it.adult }
        val adult = genres.firstOrNull { it.name.equals("Adulto", ignoreCase = true) } ?: genres.firstOrNull() ?: return emptyList()
        val mangas = mutableListOf<SManga>()
        for (offset in listOf(0, 1000)) {
            val data = client.get("$apiUrl/genres/${adult._id}/mangas/?offset=$offset&limit=1000&include_adult=true", Fetch.XHR)
                .parseAs<GenreResponseDto>()
                .data
            if (data.isEmpty()) break
            mangas += data.map { it.toSManga() }
        }
        return mangas.also { adultCatalogCache = it }
    }

    // =============================== Latest ===============================
    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val result = client.get("$apiUrl/latest-releases?selected_language=pt-br&include_adult=$showAdult", Fetch.XHR)
            .parseAs<LatestResponseDto>()
        val mangas = result.data.filter { showAdult || !it.is_adult }.map { it.toSManga() }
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
                        thumbnail_url = item.poster?.default_url
                        description = item.description
                        genre = item.genres.mapNotNull { id -> genresList.find { it.id == id }?.name }.joinToString()
                        url = "/br/manga/${item._id}"
                    }
                }
            val adultMatches = if (showAdult) adultCatalog().filter { it.title.contains(query, ignoreCase = true) } else emptyList()
            return MangasPage((mangas + adultMatches).distinctBy { it.url }, false)
        }

        val genreId = filters.firstInstanceOrNull<GenreFilter>()?.state?.firstOrNull { it.state }?.id
            ?: return getLatestUpdates(page)

        val offset = (page - 1) * 20
        val result = client.get("$apiUrl/genres/$genreId/mangas/?offset=$offset&limit=20&include_adult=$showAdult", Fetch.XHR)
            .parseAs<GenreResponseDto>()
        val mangas = result.data.filter { showAdult || !it.is_adult }.map { it.toSManga() }
        val totalItems = result.metadata?.total ?: 0

        return MangasPage(mangas, offset + result.data.size < totalItems)
    }

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement {
        val genres = fetchGenres()
        return genres.filter { showAdult || !it.adult }.toJsonElement()
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        data ?: return FilterList()
        genresList = data.parseAs<List<GenreItemDto>>().map { Genre(it.name, it._id) }
        return FilterList(GenreFilter(genresList))
    }

    // =========================== Manga Details ============================
    override suspend fun fetchMangaUpdate(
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
            thumbnail_url = details.poster?.default_url
            description = details.description
            genre = details.genres.joinToString { it.name }
            author = details.chapters.firstOrNull()?.owners?.firstOrNull()?.name
            status = SManga.UNKNOWN
        }

        val chapterList = details.chapters.map { chapter ->
            SChapter.create().apply {
                val number = chapter.number
                chapter_number = number?.toFloatOrNull() ?: -1F
                name = chapter.name?.ifBlank { null } ?: number?.let { "Capítulo $it" } ?: "Capítulo"
                url = "/br/manga/${chapter._id}"
                date_upload = dateFormat.tryParseDateTime(chapter.iso_date, ZoneId.of("America/Sao_Paulo"))
                scanlator = chapter.owners.joinToString(separator = ",", transform = { it.name })
            }
        }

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

    private fun MangaDto.toSManga() = SManga.create().apply {
        title = name
        thumbnail_url = poster?.default_url
        description = this@toSManga.description
        genre = genres.joinToString { it.name }
        url = "/br/manga/$_id"
    }

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)

    companion object {
        private const val PREF_SHOW_ADULT = "show_adult_content"
    }
}
