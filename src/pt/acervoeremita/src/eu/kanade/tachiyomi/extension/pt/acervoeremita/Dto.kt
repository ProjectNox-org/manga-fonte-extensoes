package eu.kanade.tachiyomi.extension.pt.acervoeremita

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.string
import keiyoushi.utils.tryParse
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

@Serializable
class MangaDto(
    private val title: String,
    private val slug: String,
    private val coverUrl: String? = null,
    private val categoryNames: List<String> = emptyList(),
) {
    fun toSManga() = SManga.create().apply {
        url = slug
        title = this@MangaDto.title
        thumbnailUrl = coverUrl
        genre = categoryNames.joinToString()
        memo = buildJsonObject {
            put("slug", slug)
        }
    }
}

@Serializable
class PageableMangas(
    val works: List<MangaDto>,
    val pagination: Page,
)

@Serializable
class Page(
    @JsonNames("hasMore")
    val hasNext: Boolean,
    val nextCursor: String? = null,
)

@Serializable
class PageableChapters(
    val chapters: List<ChapterDto>,
    val pagination: Page,
)

@Serializable
class ChapterDto(
    val chapterId: Long,
    private val chapterNumber: String,
    private val name: String,
    private val releasedAt: String,
) {
    fun toSChapter(manga: SManga) = SChapter.create().apply {
        name = this@ChapterDto.name
        chapterNumber = this@ChapterDto.chapterNumber.toFloatOrNull() ?: -1f
        dateUpload = Instant.tryParse(releasedAt)
        url = chapterId.toString()
        memo = buildJsonObject {
            put("slug", manga.memo["slug"]!!.string)
        }
    }
}
