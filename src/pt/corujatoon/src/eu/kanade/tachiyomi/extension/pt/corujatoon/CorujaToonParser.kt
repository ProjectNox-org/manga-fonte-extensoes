package eu.kanade.tachiyomi.extension.pt.corujatoon

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document

internal data class CorujaParsedPage(
    val details: SManga,
    val chapters: List<SChapter>,
)

internal fun parseSeriesPage(document: Document, source: SManga): CorujaParsedPage {
    val title = document.selectFirst("h1")?.text()?.trim().takeIf { !it.isNullOrEmpty() } ?: source.title
    val details = SManga.create().apply {
        url = source.url
        this.title = title
        thumbnailUrl = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf(String::isNotBlank)
            ?: source.thumbnailUrl
        description = source.description
            ?: document.selectFirst("meta[name=description]")?.attr("content")?.takeIf(String::isNotBlank)
        author = source.author
        artist = source.artist
        genres = source.genres
        status = document.select("span").asSequence()
            .map { it.text().trim() }
            .firstNotNullOfOrNull(::parseStatus)
            ?: source.status
        initialized = true
    }

    val slug = source.url.substringBefore('|')
    val seriesId = source.url.substringAfter('|', "")
    val scriptData = document.select("script").joinToString("\n") { it.data() }
    val chapterDtos = parseChapterPayload(scriptData).ifEmpty {
        parseChapterLinks(document)
    }
    val chapters = chapterDtos.map { it.toSChapter(slug, seriesId) }
        .distinctBy { it.url }
        .sortedByDescending { it.chapterNumber }

    return CorujaParsedPage(details, chapters)
}

internal fun parseChapterPayload(payload: String): List<ChapterDto> = CHAPTER_START.findAll(payload).mapNotNull { match ->
    val tail = payload.substring(match.range.last + 1).substringBefore('}')
    val title = CHAPTER_TITLE.find(tail)?.groupValues?.get(1)
    val publishedAt = CHAPTER_DATE.find(tail)?.groupValues?.get(1)
    ChapterDto(
        id = match.groupValues[1],
        number = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null,
        title = title,
        publishedAt = publishedAt,
    )
}.toList()
    .distinctBy { it.id }
    .sortedByDescending { it.number }

internal fun parseChapterLinks(document: Document): List<ChapterDto> = document
    .select("a[href*='/series/'][href*='/capitulo/']")
    .mapNotNull { link ->
        val href = link.attr("abs:href").ifBlank { link.attr("href") }
        val number = href.substringAfterLast("/capitulo/").substringBefore('?')
        val parsedNumber = number.toDoubleOrNull() ?: return@mapNotNull null
        ChapterDto(
            id = number,
            number = parsedNumber,
            title = link.selectFirst("h3")?.text()?.trim(),
        )
    }
    .distinctBy { it.id }
    .sortedByDescending { it.number }

internal fun parseChapterPageImages(document: Document, baseUrl: HttpUrl, body: String = ""): List<String> {
    val payload = body.ifEmpty { document.data() }
    parseChapterContent(payload, baseUrl).takeIf(List<String>::isNotEmpty)?.let { return it }

    val domCandidates = document.select("main img").mapNotNull { image ->
        sequenceOf("data-src", "data-lazy-src", "data-original", "src", "srcset")
            .map { image.attr(it).substringBefore(',').substringBefore(' ').trim() }
            .filter(String::isNotBlank)
            .mapNotNull { source -> runCatching { baseUrl.resolve(source) }.getOrNull() }
            .firstOrNull { url -> !isNoiseImage(url) }
    }

    val payloadCandidates = READER_IMAGE.findAll(body)
        .mapNotNull { match -> runCatching { match.value.replace("\\/", "/").toHttpUrl() }.getOrNull() }
        .filter { !isNoiseImage(it) }
        .toList()

    return pickPageGroup(domCandidates) ?: pickPageGroup(payloadCandidates) ?: emptyList()
}

// The reader renders only the chapter's own "content" array; anything else on the page is branding.
internal fun parseChapterContent(body: String, baseUrl: HttpUrl): List<String> {
    val normalized = body.replace("\\\"", "\"").replace("\\\\/", "/").replace("\\/", "/")
    val array = CONTENT_ARRAY.find(normalized)?.groupValues?.get(1) ?: return emptyList()
    return QUOTED_URL.findAll(array)
        .map { it.groupValues[1] }
        .mapNotNull { runCatching { baseUrl.resolve(it) }.getOrNull() }
        .map(HttpUrl::toString)
        .toList()
}

internal fun isVipLocked(body: String): Boolean = body.replace("\\\"", "\"").contains("\"lockedInfo\":{\"type\":\"VIP\"")

private val CONTENT_ARRAY = Regex("\"content\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
private val QUOTED_URL = Regex("\"([^\"]*(?:https?:)?//[^\"]*)\"")

// Page images of one chapter share a directory; covers share only /obras/<slug>, so the deepest
// group with at least two images wins.
private fun pickPageGroup(candidates: List<HttpUrl>): List<String>? {
    val groups = candidates
        .distinct()
        .groupBy { it.host + it.encodedPath.substringBeforeLast('/', "") }
        .filter { it.value.size >= 2 }
    val strongest = groups.maxWithOrNull(
        compareBy<Map.Entry<String, List<HttpUrl>>> { it.key.count { char -> char == '/' } }
            .thenBy { it.value.size },
    ) ?: return null
    return strongest.value.distinct().map(HttpUrl::toString)
}

private val READER_IMAGE = Regex(
    """https?:(?:\\/\\/|//)[^"'\\\s<>]+?\.(?:webp|jpe?g|png|avif)""",
    RegexOption.IGNORE_CASE,
)

private fun isNoiseImage(url: HttpUrl): Boolean = Regex("(?i)(favicon|logo|mascot|avatar|banner|thumbnail|placeholder|advert|/ads?/)")
    .containsMatchIn(url.encodedPath)

private fun parseStatus(value: String): SManga.Status? = when (value.lowercase()) {
    "em andamento", "ongoing" -> SManga.Status.ONGOING
    "completo", "completed", "finished" -> SManga.Status.COMPLETED
    "hiato", "on hiatus" -> SManga.Status.ON_HIATUS
    "cancelado", "cancelled", "canceled" -> SManga.Status.CANCELLED
    else -> null
}

private val CHAPTER_START = Regex(
    """\\?"id\\?"\s*:\s*\\?"([^"\\]+)\\?"\s*,\s*\\?"number\\?"\s*:\s*(-?\d+(?:\.\d+)?)""",
)
private val CHAPTER_TITLE = Regex("""\\?"title\\?"\s*:\s*\\?"([^"\\]*)\\?"""")
private val CHAPTER_DATE = Regex("""\\?"publishedAt\\?"\s*:\s*\\?"([^"\\]+)\\?"""")
