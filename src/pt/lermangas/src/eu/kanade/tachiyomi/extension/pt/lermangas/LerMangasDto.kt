package eu.kanade.tachiyomi.extension.pt.lermangas

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal class SearchResponseDto(
    val results: List<SearchResultDto> = emptyList(),
)

@Serializable
internal class SearchResultDto(
    val slug: String = "",
    val title: String = "",
    val type: String? = null,
    val status: String? = null,
    val coverUrl: String? = null,
    val ratingAvg: Double? = null,
    val contentRating: String? = null,
    val genres: List<String> = emptyList(),
    @SerialName("_count")
    val count: SearchCountDto? = null,
)

@Serializable
internal class SearchCountDto(
    val chapters: Int? = null,
)

@Serializable
internal class ComicSeriesLdJsonDto(
    @SerialName("@graph")
    val graph: List<ComicSeriesGraphItemDto> = emptyList(),
)

@Serializable
internal class ComicSeriesGraphItemDto(
    @SerialName("@type")
    val type: String? = null,
    val name: String? = null,
    val alternateName: String? = null,
    val description: String? = null,
    val image: String? = null,
    val genre: List<String> = emptyList(),
    val aggregateRating: AggregateRatingDto? = null,
)

@Serializable
internal class AggregateRatingDto(
    val ratingValue: Double? = null,
    val bestRating: Double? = null,
    val ratingCount: Int? = null,
)

@Serializable
internal class ObraRscPayloadDto(
    val seriesId: String? = null,
    val seriesSlug: String = "",
    val seriesTitle: String? = null,
    val seriesStatus: String? = null,
    val chapters: List<ChapterRscDto> = emptyList(),
)

@Serializable
internal class ChapterRscDto(
    val id: String? = null,
    val number: Double? = null,
    val title: String? = null,
    val slug: String = "",
    val status: String? = null,
    val publishedAt: String? = null,
    val earlyAccessUntil: String? = null,
    val views: Long? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

@Serializable
internal class ReaderRscPayloadDto(
    val series: ReaderSeriesDto? = null,
    val initialPages: List<ReaderPageDto> = emptyList(),
)

@Serializable
internal class ReaderSeriesDto(
    val slug: String? = null,
    val title: String? = null,
    val readingDirection: String? = null,
    val contentRating: String? = null,
)

@Serializable
internal class ReaderPageDto(
    val index: Int = 0,
    val urlHd: String? = null,
    val urlMobile: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)
