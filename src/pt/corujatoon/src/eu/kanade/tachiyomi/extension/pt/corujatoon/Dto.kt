package eu.kanade.tachiyomi.extension.pt.corujatoon

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

@Serializable
internal class SeriesListDto(
    val series: List<SeriesDto>,
    val pagination: PaginationDto,
)

@Serializable
internal class LatestFeedDto(val updates: List<LatestSeriesDto> = emptyList())

// The /api/series/latest payload names the relation "chapters" (lowercase), unlike /api/series/list.
@Serializable
internal class LatestSeriesDto(
    val id: String,
    val title: String,
    val slug: String,
    val cover: String? = null,
    val type: String? = null,
    val chapters: List<ChapterDto> = emptyList(),
) {
    fun toSeries() = SeriesDto(id = id, title = title, slug = slug, cover = cover, type = type, chapter = chapters)
}

@Serializable
internal class PaginationDto(val page: Int, val totalPages: Int)

@Serializable
internal class SeriesDto(
    val id: String,
    val title: String,
    val slug: String,
    val description: String? = null,
    val cover: String? = null,
    val status: String? = null,
    val type: String? = null,
    val artist: String? = null,
    val author: String? = null,
    @SerialName("SeriesGenre") val seriesGenres: List<SeriesGenreDto> = emptyList(),
    val genres: List<GenreDto> = emptyList(),
    @SerialName("Chapter") val chapter: List<ChapterDto> = emptyList(),
    val chapters: List<ChapterDto> = emptyList(),
) {
    val allChapters: List<ChapterDto> get() = chapter.ifEmpty { chapters }

    fun toSManga() = SManga.create().apply {
        url = "$slug|$id"
        title = this@SeriesDto.title.trim()
        thumbnailUrl = this@SeriesDto.cover
        description = this@SeriesDto.description
        author = this@SeriesDto.author?.takeIf(String::isNotBlank)
        artist = this@SeriesDto.artist?.takeIf(String::isNotBlank)
        genres = this@SeriesDto.genres.mapNotNull { it.name?.takeIf(String::isNotBlank) }
            .ifEmpty { seriesGenres.mapNotNull { it.Genre?.name?.takeIf(String::isNotBlank) } }
        status = this@SeriesDto.status.toStatus()
    }
}

@Serializable
internal class SeriesGenreDto(val Genre: GenreDto? = null)

internal fun List<SeriesDto>.orderedByNewestChapter() = distinctBy { it.id }.sortedByDescending { series ->
    series.allChapters.maxOfOrNull { it.publishedAt.orEmpty() }.orEmpty()
}

internal fun List<SeriesDto>.selectSeries(slug: String, id: String): SeriesDto? = firstOrNull { it.id == id } ?: firstOrNull { it.slug == slug }

@Serializable
internal class GenreDto(val name: String? = null)

@Serializable
internal class ChapterDto(
    val id: String = "",
    val number: Double,
    val title: String? = null,
    val publishedAt: String? = null,
) {
    fun toSChapter(slug: String, seriesId: String? = null) = SChapter.create().apply {
        url = "$slug/$id"
        name = title?.takeIf(String::isNotBlank) ?: "Capítulo ${this@ChapterDto.number.display()}"
        chapterNumber = this@ChapterDto.number.toFloat()
        dateUpload = publishedAt?.let(::parseDate) ?: 0L
        memo = buildJsonObject {
            put("id", id)
            put("slug", slug)
            put("number", this@ChapterDto.number.display())
            seriesId?.takeIf(String::isNotBlank)?.let { put("seriesId", it) }
        }
    }
}

@Serializable
internal class ChapterResponseDto(val chapter: ChapterPagesDto)

@Serializable
internal class ChapterPagesDto(val pages: List<String>)

private fun String?.toStatus(): SManga.Status = when (this?.uppercase(Locale.ROOT)) {
    "ONGOING" -> SManga.Status.ONGOING
    "COMPLETED", "FINISHED" -> SManga.Status.COMPLETED
    "HIATUS" -> SManga.Status.ON_HIATUS
    "CANCELLED", "CANCELED" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}

private fun Double.display(): String = if (this % 1 == 0.0) toInt().toString() else toString()

private fun parseDate(value: String): Long? = runCatching {
    val normalized = value.removePrefix("${'$'}D")
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.parse(normalized)?.time
}.getOrNull()
