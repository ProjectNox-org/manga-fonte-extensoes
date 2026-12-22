package eu.kanade.tachiyomi.multisrc.aurora

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.string
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale

@Serializable
class SeriesDto(
    @JsonNames("updates", "items", "data")
    val series: List<MangaDto>,
) {
    fun toSMangaList(): List<SManga> = series.map(MangaDto::toSManga)
}

@Serializable
class MangaDto(
    @JsonNames("name", "displayTitle")
    val title: String,
    @JsonNames("image", "cover", "cover_url", "coverUrl")
    val coverUrl: String?,
    @JsonNames("url", "href")
    val slug: String,
    var type: String? = null,
    @JsonNames("alternate_name", "altName")
    val alternateName: String? = null,
    val description: String? = null,
    @JsonNames("creator", "writer")
    val author: Value? = null,
    @JsonNames("genres")
    val genre: List<String> = emptyList(),
) {
    fun toSManga(createManga: () -> SManga = SManga::create) = createManga().apply {
        title = this@MangaDto.title
        thumbnailUrl = coverUrl
        description = MarkdownDescription.Builder()
            .description(this@MangaDto.description)
            .altTitles(listOfNotNull(alternateName), "Títulos alternativos")
            .build()
        author = this@MangaDto.author?.name
        genre = this@MangaDto.genre.joinToString()
        val location = slug.toHttpUrlOrNull()
        url = location?.pathSegments?.last() ?: slug

        memo = buildJsonObject {
            put("slug", url)
            put("type", (location?.pathSegments?.first() ?: type)?.lowercase())
        }
    }
}

@Serializable
class Value(
    @JsonNames("title", "username")
    val name: String,
)

@Serializable
class ChapterListDto(
    @JsonNames("slug", "seriesSlug", "mangaSlug")
    val serieSlug: String,
    @JsonNames("items", "data", "episodes")
    val chapters: List<ChapterDto>,
) {
    fun toSChapterList(manga: SManga) = chapters.map { it.toSChapter(manga, serieSlug) }
}

@Serializable
class ChapterDto(
    @JsonNames("chapterId", "chapter_id")
    val id: String,
    @JsonNames("chapterNumber", "chapter_number")
    val number: String,
    @JsonNames("release_date", "upload_date", "uploadDate", "date")
    val releaseDate: String,
) {
    fun toSChapter(
        manga: SManga,
        serieSlug: String,
        createChapter: () -> SChapter = SChapter::create,
    ) = createChapter().apply {
        val type = manga.memo["type"]!!.string
        name = "Capítulo ${this@ChapterDto.number}"
        dateUpload = dateFormat.tryParseDate(releaseDate).takeIf { it > 0L }
            ?: fallbackDateFormat.tryParseDate(releaseDate.replace(".", ""))
        chapterNumber = this@ChapterDto.number.toFloat()
        url = id
        memo = buildJsonObject {
            put("id", id)
            put("number", this@ChapterDto.number)
            put("slug", serieSlug)
            put("type", type)
        }
    }

    companion object {
        private val dateFormat = DateTimeFormatter.ofPattern("d 'de' MMM 'de' yyyy", Locale.forLanguageTag("pt-BR"))
        private val fallbackDateFormat = DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("d 'de' ")
            .appendText(
                ChronoField.MONTH_OF_YEAR,
                mapOf(
                    1L to "jan",
                    2L to "fev",
                    3L to "mar",
                    4L to "abr",
                    5L to "mai",
                    6L to "jun",
                    7L to "jul",
                    8L to "ago",
                    9L to "set",
                    10L to "out",
                    11L to "nov",
                    12L to "dez",
                ),
            )
            .appendPattern(" 'de' yyyy")
            .toFormatter(Locale.forLanguageTag("pt-BR"))
    }
}

@Serializable
class PagesDto(
    @JsonNames("images", "pageList", "data")
    val pages: List<ImageDto>,
)

@Serializable
class ImageDto(
    @JsonNames("imageUrl", "image_url", "src", "link")
    val url: String,
)

@Serializable
class KeyDto(
    @JsonNames("key", "token", "value")
    val k: String,
    @JsonNames("version")
    val v: Int? = null,
    @JsonNames("expires", "expiry", "exp")
    val e: Long? = null,
)
