package eu.kanade.tachiyomi.extension.all.globalcomix.dto

import keiyoushi.source.model.SManga
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
class SearchQueryResponseDto(
    val payload: SearchQueryPayloadDto? = null,
)

@Serializable
class SearchQueryPayloadDto(
    val results: SearchQueryResultsDto? = null,
)

@Serializable
class SearchQueryResultsDto(
    val semantic: Boolean = false,
    val series: SearchSeriesResultDto? = null,
)

@Serializable
class SearchSeriesResultDto(
    val total: Int = 0,
    val items: List<SearchSeriesItemDto> = emptyList(),
)

@Suppress("PropertyName")
@Serializable
class SearchSeriesItemDto(
    val id: Long,
    val name: String,
    val slug: String? = null,
    val cover_full_url: String? = null,
    val cover_image_url: String? = null,
    val artist_name: String? = null,
) {
    fun toSManga(): SManga = SManga.create().also { manga ->
        manga.url = id.toString()
        manga.title = name
        manga.thumbnailUrl = cover_full_url ?: cover_image_url
        manga.author = artist_name
        if (!slug.isNullOrBlank()) {
            manga.memo = buildJsonObject { put("slug", slug) }
        }
    }
}
