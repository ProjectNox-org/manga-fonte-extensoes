package eu.kanade.tachiyomi.extension.pt.auratoons

import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.asJsoup
import keiyoushi.utils.parseAs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.Instant

@Source
abstract class Auratoons : KeiSource() {
    override suspend fun getPopularMangaList(page: Int) = home(page, POPULAR_SECTION_TITLE)

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = client.get(baseUrl).asJsoup()
        val latest = doc.select("section")
            .firstOrNull { it.selectFirst("h2")?.text()?.trim() == "ÚLTIMAS ATUALIZAÇÕES" }
            ?.select("article:has(a[href^=/manga/])")
            .orEmpty()
            .mapNotNull { card ->
                val link = card.selectFirst("a[href^=/manga/]") ?: return@mapNotNull null
                val image = card.selectFirst("img[alt]") ?: return@mapNotNull null
                toManga(link.attr("href"), image)
            }
            .distinctBy { it.url }
        return MangasPage(latest, false)
    }

    private suspend fun home(page: Int, sectionTitle: String): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val doc = client.get(baseUrl).asJsoup()
        return MangasPage(parseHomeSection(doc, baseUrl, sectionTitle), false)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val all = client.get(baseUrl).asJsoup().select("a[href^=/manga/]:has(img[alt])")
            .mapNotNull(::toManga)
            .distinctBy { it.url }
            .filter { it.title.contains(query, true) }
        return MangasPage(all, false)
    }
    override suspend fun getMangaByUrl(url: HttpUrl) = SManga.create().apply { this.url = url.encodedPath }
    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
        val doc = client.get("$baseUrl${manga.url}").asJsoup()
        val details = manga.apply {
            title = doc.selectFirst("h1")?.text().orEmpty()
            thumbnailUrl = doc.select("img").firstOrNull { it.attr("alt") == title }?.attr("src")?.let(::absoluteUrl)
            description = doc.selectFirst("meta[name=description]")?.attr("content")
        }
        val list = chapterPattern.findAll(doc.html().replace("\\\"", "\"")).map { m ->
            SChapter.create().apply {
                val id = m.groupValues[1]
                val number = m.groupValues[2]
                url = "${manga.url}/capitulo/$id"
                name = listOfNotNull("Capítulo $number", m.groupValues[3].trim().takeUnless { it.isEmpty() || it.equals("null", true) })
                    .joinToString(" - ")
                chapterNumber = number.replace(',', '.').toFloatOrNull() ?: -1F
                dateUpload = m.groupValues[4].let { runCatching { Instant.parse(it).toEpochMilli() }.getOrDefault(0L) }
                memo = buildJsonObject { put("id", id) }
            }
        }.toList()
        return SMangaUpdate(details, list)
    }
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val id = chapter.memo["id"]?.jsonPrimitive?.content ?: chapter.url.substringAfterLast('/')
        val slug = extractMangaSlug(chapter.url)
        val url = buildChapterPagesUrl(baseUrl, id, slug).toString()
        val dto = client.get(url).parseAs<PagesDto>()
        return dto.urls.mapIndexed { i, pageUrl -> Page(i, imageUrl = absoluteUrl(pageUrl)) }
    }
    override fun getMangaUrl(manga: SManga) = "$baseUrl${manga.url}"
    override fun getChapterUrl(chapter: SChapter) = "$baseUrl${chapter.url}"

    private fun toManga(a: Element): SManga? = toManga(a, baseUrl)

    private fun toManga(url: String, image: Element): SManga? = toManga(url, image, baseUrl)

    private fun absoluteUrl(url: String) = absoluteUrl(url, baseUrl)

    private companion object {
        val chapterPattern = Regex(
            """\{"id":"(\d+)","chapterNumber":"([^"]+)","volume":(?:null|"[^"]*"),"title":(?:null|"([^"]*)"),"readableAt":"([^"]+)""",
        )
    }
}

@Serializable internal class PagesDto(val urls: List<String> = emptyList())

internal const val POPULAR_SECTION_TITLE = "MAIS LIDOS AGORA"

internal fun parseHomeSection(doc: Document, baseUrl: String, sectionTitle: String): List<SManga> = doc.selectFirst("section:has(h2:contains($sectionTitle))")
    ?.select("a[href^=/manga/]:has(img[alt])")
    .orEmpty()
    .mapNotNull { toManga(it, baseUrl) }
    .distinctBy { it.url }

internal fun extractMangaSlug(chapterUrl: String): String = chapterUrl
    .substringBefore('?')
    .substringBefore('#')
    .substringAfter("/manga/", "")
    .substringBefore('/')

internal fun buildChapterPagesUrl(baseUrl: String, chapterId: String, mangaSlug: String): HttpUrl = "$baseUrl/api/nxtoons/chapter-pages".toHttpUrl().newBuilder()
    .addQueryParameter("chapterId", chapterId)
    .apply {
        if (mangaSlug.isNotBlank()) {
            addQueryParameter("mangaSlug", mangaSlug)
        }
    }
    .build()

internal fun toManga(a: Element, baseUrl: String): SManga? {
    val url = a.attr("href").substringBefore('#').takeIf { it.count { c -> c == '/' } == 2 } ?: return null
    val image = a.selectFirst("img[alt]") ?: return null
    return toManga(url, image, baseUrl)
}

internal fun toManga(url: String, image: Element, baseUrl: String): SManga? {
    val mangaUrl = url.substringBefore('#').takeIf { it.count { c -> c == '/' } == 2 } ?: return null
    return SManga.create().apply {
        this.url = mangaUrl
        title = image.attr("alt").trim()
        thumbnailUrl = absoluteUrl(image.attr("src"), baseUrl)
    }.takeIf { it.title.isNotBlank() }
}

internal fun absoluteUrl(url: String, baseUrl: String): String = if (url.startsWith("http")) url else "$baseUrl$url"
