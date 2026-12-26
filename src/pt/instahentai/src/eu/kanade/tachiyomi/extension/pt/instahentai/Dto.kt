package eu.kanade.tachiyomi.extension.pt.instahentai

import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import java.text.SimpleDateFormat
import java.util.Locale

internal fun parseMangas(document: Document, baseUrl: String): List<SManga> = document.select("article.card_item").mapNotNull { article ->
    val link = article.selectFirst("a[href*=/serie/]") ?: return@mapNotNull null
    val title = link.attr("aria-label").ifBlank { link.text() }.trim()
    val slug = link.attr("href").substringAfter("/serie/").substringBefore("/")
    if (title.isBlank() || slug.isBlank()) return@mapNotNull null
    SManga.create().apply {
        this.title = title
        url = "/serie/$slug/"
        thumbnailUrl = article.selectFirst("img[src*=/uploads/], img[data-src*=/uploads/]")
            ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?.absoluteUrl(baseUrl)
    }
}.distinctBy { it.url }

internal fun String.absoluteUrl(baseUrl: String): String = when {
    startsWith("http") -> this
    startsWith("//") -> "https:$this"
    startsWith("/") -> baseUrl + this
    else -> "$baseUrl/$this"
}

internal fun parseChapterNumber(value: String): Float = Regex("""(?:capitulo|capítulo)[- ]([0-9]+(?:[.,][0-9]+)?)""", RegexOption.IGNORE_CASE)
    .find(value)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull() ?: -1f

internal fun parseDate(value: String): Long = SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).tryParse(value)

internal fun parsePageUrls(document: Document, baseUrl: String): List<String> = document
    .select(".cap img[src*=/static/], .cap img[data-src*=/static/]")
    .mapNotNull { img ->
        val raw = img.attr("data-src").ifBlank { img.attr("src") }.trim()
        if (raw.isBlank() || raw.startsWith("data:")) return@mapNotNull null
        raw.absoluteUrl(baseUrl)
    }
    .filter { it.contains("cdn.instahentai.com/static/") }
    .distinct()

internal fun extractProtectorTokenUrl(document: Document, baseUrl: String): String? {
    val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return null
    val lerBaseUrl = "${baseUrl.trimEnd('/')}/ler/".toHttpUrlOrNull() ?: return null
    val links = document.select("a:has(img[src*=protetor.webp]), a:has(img[data-src*=protetor.webp]), a[href*=token]")

    for (link in links) {
        val href = link.attr("href").trim()
        val hrefUrl = href.toHttpUrlOrNull() ?: continue

        if (hrefUrl.host == baseHttpUrl.host && !hrefUrl.queryParameter("token").isNullOrBlank()) {
            return hrefUrl.toString()
        }

        val targetPath = hrefUrl.queryParameter("a")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val resolved = lerBaseUrl.resolve(targetPath) ?: continue
        if (resolved.host == baseHttpUrl.host && !resolved.queryParameter("token").isNullOrBlank()) {
            return resolved.toString()
        }
    }

    return null
}
