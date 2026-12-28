package eu.kanade.tachiyomi.extension.pt.tomato

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable class FeedResponseDto(val data: List<FeedSectionDto> = emptyList())

@Serializable class FeedSectionDto(val type: Int, val data: List<FeedMangaDto> = emptyList(), val meta: FeedMetaDto? = null)

@Serializable class FeedMetaDto(val type: String? = null)

@Serializable class FeedMangaDto(val id: Long, val name: String, val thumbnail: String? = null)

@Serializable class SearchRequestDto(
    val token: String,
    val search: String,
    val page: Int,
    val tags: List<String>? = null,
    @SerialName("content_type") val contentType: String,
)

@Serializable class SearchResponseDto(val result: List<SearchMangaDto> = emptyList())

@Serializable class SearchMangaDto(val id: Long, val name: String, val type: String, val image: String? = null)

@Serializable class MangaIdRequestDto(val id: Long, val token: String)

@Serializable class MangaDetailsResponseDto(val details: MangaDetailsDto)

@Serializable class MangaDetailsDto(
    val id: Long,
    val name: String,
    val cover: String? = null,
    val description: String? = null,
    val genre: String? = null,
    val author: String? = null,
    val status: String? = null,
)

@Serializable class ChaptersPaginationDto(
    val total: Int? = null,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable class ChaptersResponseDto(
    val status: Boolean? = null,
    val chapters: List<ChapterDto> = emptyList(),
    val data: List<ChapterDto> = emptyList(),
    val pagination: ChaptersPaginationDto? = null,
) {
    val resolvedChapters: List<ChapterDto>
        get() = if (chapters.isNotEmpty()) chapters else data
}

@Serializable class ChapterDto(
    val id: Long,
    val name: String = "",
    val number: Float = 0f,
    @SerialName("source_url") val sourceUrl: String? = null,
    val date: String? = null,
    @SerialName("dateUpload") val dateUpload: String? = null,
    val scanlator: String? = null,
) {
    fun toSChapter() = SChapter.create().apply {
        url = "/chapter/${this@ChapterDto.id}"
        name = this@ChapterDto.name
        chapterNumber = this@ChapterDto.number
        dateUpload = parseChapterDate(this@ChapterDto.date ?: this@ChapterDto.dateUpload)
        this.scanlators = listOfNotNull(this@ChapterDto.scanlator)
    }
}

private fun parseChapterDate(raw: String?): Long {
    if (raw.isNullOrBlank()) return 0L
    return runCatching { java.time.Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
}

@Serializable class PagesResponseDto(val data: List<PageDto> = emptyList())

@Serializable class PageDto(@SerialName("page_url") val pageUrl: String)

@Serializable class CategoriesResponseDto(val categories: List<CategoryDto> = emptyList())

@Serializable class CategoryDto(val name: String)

@Serializable class LoginRequestDto(
    val email: String,
    val password: String,
    val verification: String,
    val fingerprint: String,
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

@Serializable class CheckUpdateRequestDto(@SerialName("app_version") val appVersion: String)

@Serializable class CheckUpdateResponseDto(@SerialName("status_code") val statusCode: Int? = null, @SerialName("server_version") val serverVersion: String? = null, @SerialName("require_captcha") val requireCaptcha: Boolean? = null)

@Serializable class RegisterRequestDto(
    val username: String,
    val email: String,
    val password: String,
    val verification: String,
    val fingerprint: String,
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

@Serializable class RefreshRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("device_model") val deviceModel: String,
)

@Serializable class AuthAccountDto(
    val uuid: String? = null,
    @SerialName("user_name") val userName: String? = null,
    @SerialName("user_email") val userEmail: String? = null,
    @SerialName("user_isbanned") val userIsBanned: Int? = null,
    @SerialName("user_ban_reason_text") val userBanReasonText: String? = null,
)

@Serializable class AuthErrorDetailsDto(
    val account: AuthAccountDto? = null,
)

@Serializable class AuthErrorDto(
    val code: String? = null,
    val message: String? = null,
    val details: AuthErrorDetailsDto? = null,
)

@Serializable class AuthResponseDto(
    val status: Boolean? = null,
    @SerialName("status_code") val statusCode: Int? = null,
    val token: String? = null,
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("session_id") val sessionId: String? = null,
    val account: AuthAccountDto? = null,
    val error: AuthErrorDto? = null,
    @SerialName("user_name") val userName: String? = null,
    @SerialName("user_isbanned") val userIsBanned: Int? = null,
    @SerialName("user_ban_reason_text") val userBanReasonText: String? = null,
    val message: String? = null,
) {
    val resolvedToken: String?
        get() = accessToken?.takeIf(String::isNotBlank) ?: token?.takeIf(String::isNotBlank)

    val resolvedUserName: String?
        get() = account?.userName?.takeIf(String::isNotBlank) ?: userName?.takeIf(String::isNotBlank)

    val resolvedBanned: Boolean
        get() = userIsBanned == 1 || error?.details?.account?.userIsBanned == 1

    val resolvedBanReason: String?
        get() = (userBanReasonText ?: error?.details?.account?.userBanReasonText)?.trim()?.takeIf(String::isNotEmpty)
}

@Serializable class TokenLoginRequestDto(val token: String, val fingerprint: String)

@Serializable class TokenLoginResponseDto(@SerialName("status_code") val statusCode: Int? = null, @SerialName("user_name") val userName: String? = null)

fun FeedMangaDto.toSManga() = SManga.create().apply {
    url = "/v2/manga/$id"
    title = name
    thumbnailUrl = thumbnail
}
fun SearchMangaDto.toSManga() = SManga.create().apply {
    url = "/v2/manga/$id"
    title = name
    thumbnailUrl = image
}

internal class CatalogPager<T>(
    private val idOf: (T) -> Long,
    private val pageSize: Int,
    private val tags: List<String>,
    private val apiPageSize: Int = SEARCH_PAGE_SIZE,
    private val maxEmptyFilteredPages: Int = 3,
) {
    private val lock = Any()
    private val seenIds = mutableSetOf<Long>()
    private val seenRawIdsForTag = mutableSetOf<Long>()
    private val buffer = ArrayDeque<T>()
    private var tagIndex = 0
    private var nextApiPage = 0
    private var exhausted = tags.isEmpty()
    private var emptyFilteredStreak = 0
    private var generation = 0

    data class Cursor(
        val generation: Int,
        val tagIndex: Int,
        val tag: String?,
        val apiPage: Int,
        val exhausted: Boolean,
    )

    fun reset(seedItems: List<T>): List<T> = synchronized(lock) {
        generation++
        seenIds.clear()
        seenRawIdsForTag.clear()
        buffer.clear()
        tagIndex = 0
        nextApiPage = 0
        exhausted = tags.isEmpty()
        emptyFilteredStreak = 0
        val unique = mutableListOf<T>()
        for (item in seedItems) {
            if (seenIds.add(idOf(item))) {
                unique.add(item)
            }
        }
        unique
    }

    fun cursor(): Cursor = synchronized(lock) {
        val currentTag = tags.getOrNull(tagIndex)
        Cursor(generation, tagIndex, currentTag, nextApiPage, exhausted || currentTag == null)
    }

    private fun advanceTagLocked() {
        tagIndex++
        nextApiPage = 0
        emptyFilteredStreak = 0
        seenRawIdsForTag.clear()
        if (tagIndex >= tags.size) {
            exhausted = true
        }
    }

    fun appendApiPage(
        expectedGeneration: Int,
        expectedTagIndex: Int,
        apiPage: Int,
        rawIds: List<Long>,
        filteredItems: List<T>,
    ): Int = synchronized(lock) {
        if (generation != expectedGeneration || tagIndex != expectedTagIndex || apiPage != nextApiPage) {
            return@synchronized 0
        }
        nextApiPage = apiPage + 1
        var rawNew = 0
        for (rawId in rawIds) {
            if (seenRawIdsForTag.add(rawId)) rawNew++
        }
        var added = 0
        for (item in filteredItems) {
            if (seenIds.add(idOf(item))) {
                buffer.addLast(item)
                added++
            }
        }
        emptyFilteredStreak = if (added == 0) emptyFilteredStreak + 1 else 0
        if (rawIds.size < apiPageSize || rawNew == 0 || emptyFilteredStreak >= maxEmptyFilteredPages) {
            advanceTagLocked()
        }
        added
    }

    fun skipTag(expectedGeneration: Int, expectedTagIndex: Int) = synchronized(lock) {
        if (generation == expectedGeneration && tagIndex == expectedTagIndex) {
            advanceTagLocked()
        }
    }

    fun markExhausted(expectedGeneration: Int) = synchronized(lock) {
        if (generation == expectedGeneration) {
            exhausted = true
        }
    }

    fun takeSlice(): List<T> = synchronized(lock) {
        val out = mutableListOf<T>()
        while (out.size < pageSize && buffer.isNotEmpty()) {
            out.add(buffer.removeFirst())
        }
        out
    }

    fun hasBufferedItems(): Boolean = synchronized(lock) { buffer.isNotEmpty() }

    fun needsMoreBuffer(): Boolean = synchronized(lock) { buffer.size < pageSize && !exhausted }

    companion object {
        const val SEARCH_PAGE_SIZE = 50
    }
}
