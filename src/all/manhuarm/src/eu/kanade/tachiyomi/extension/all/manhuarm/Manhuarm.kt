package eu.kanade.tachiyomi.extension.all.manhuarm

import android.content.SharedPreferences
import eu.kanade.tachiyomi.multisrc.manhuarm.Language
import eu.kanade.tachiyomi.multisrc.manhuarm.UrlFilter
import eu.kanade.tachiyomi.multisrc.manhuarm.interceptors.ComposedImageInterceptor
import eu.kanade.tachiyomi.multisrc.manhuarm.interceptors.TranslationInterceptor
import eu.kanade.tachiyomi.multisrc.manhuarm.translator.TranslatorEngine
import eu.kanade.tachiyomi.multisrc.manhuarm.translator.bing.BingTranslator
import eu.kanade.tachiyomi.multisrc.manhuarm.translator.google.GoogleTranslator
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.asJsoup
import keiyoushi.utils.getPreferencesLazy
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import eu.kanade.tachiyomi.multisrc.manhuarm.Manhuarm as BaseManhuarm

@Source
abstract class Manhuarm : BaseManhuarm() {

    private val localPrefs: SharedPreferences by getPreferencesLazy()

    private val localLanguage: Language
        get() = when (lang) {
            "ar" -> Language(lang, disableFontSettings = true)
            "fr", "id" -> Language(lang, supportNativeTranslation = true)
            "pt-BR" -> Language(lang, "pt", supportNativeTranslation = true)
            else -> Language(lang)
        }

    private val localSettings: Language
        get() {
            val base = localLanguage
            val fontName = localPrefs.getString(FONT_NAME_PREF, base.fontName) ?: base.fontName
            return base.copy(
                fontSize = localPrefs.getString(FONT_SIZE_PREF, DEFAULT_FONT_SIZE)?.toIntOrNull()
                    ?: DEFAULT_FONT_SIZE.toInt(),
                fontName = fontName,
                dialogBoxScale = localPrefs.getString(DIALOG_BOX_SCALE_PREF, base.dialogBoxScale.toString())
                    ?.toFloatOrNull() ?: base.dialogBoxScale,
                disableWordBreak = localPrefs.getBoolean(DISABLE_WORD_BREAK_PREF, base.disableWordBreak),
                disableTranslator = localPrefs.getBoolean(DISABLE_TRANSLATOR_PREF, base.disableTranslator),
                translateSynopsis = localPrefs.getBoolean(TRANSLATE_SYNOPSIS_PREF, base.translateSynopsis),
                disableFontSettings = base.disableFontSettings || fontName == DEVICE_FONT,
            )
        }

    private val localBingTranslator by lazy { BingTranslator(client) { headers } }
    private val localGoogleTranslator by lazy { GoogleTranslator(client) { headers } }

    private val localTranslator: TranslatorEngine
        get() = when (localPrefs.getString(TRANSLATOR_PROVIDER_PREF, "Bing")) {
            "Google" -> localGoogleTranslator
            else -> localBingTranslator
        }

    private val v10Reader by lazy {
        ManhuarmV10Reader(
            httpClientProvider = { client },
            baseHeadersProvider = { headers },
        )
    }

    override fun Headers.Builder.configureHeaders(): Headers.Builder = apply {
        // Do not apply customUserAgentPref: overriding User-Agent breaks Cloudflare cf_clearance from WebView.
        // Browsers omit Origin on same-origin GETs; BrowserHeadersInterceptor adds it on POST XHRs.
        removeAll("Origin")
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = connectTimeout(1.minutes)
        .readTimeout(2.minutes)
        .addInterceptor(TranslationInterceptor({ localSettings }, { localTranslator }))
        .addInterceptor(ComposedImageInterceptor { localSettings })
        .addInterceptor(v10Reader::intercept)
        .addInterceptor(AltUsedHeaderInterceptor)
        .rateLimit(3, 2.seconds) { it.host == BingTranslator.HOST || it.host == GoogleTranslator.HOST }
        .rateLimit(2)

    override suspend fun getPopularMangaList(page: Int): MangasPage = fetchArchivePage(page, "trending")

    override suspend fun getLatestMangaList(page: Int): MangasPage = fetchArchivePage(page, "latest")

    private suspend fun fetchArchivePage(page: Int, sort: String): MangasPage {
        val path = if (page == 1) "/manga/" else "/manga/page/$page/"
        val document = client.get("$baseUrl$path?sort=$sort", Fetch.DOCUMENT).asJsoup()
        return ManhuarmListingParser.parseListingPage(document, baseUrl, isSearch = false)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            addQueryParameter("s", query)
            addQueryParameter("post_type", "wp-manga")
            filters.filterIsInstance<UrlFilter>().forEach { it.addToUrl(this) }
            if (page > 1) addQueryParameter("pg", page.toString())
        }.build()
        val document = client.get(url, Fetch.DOCUMENT).asJsoup()
        return ManhuarmListingParser.parseListingPage(document, baseUrl, isSearch = true)
    }

    override fun getMangaUrl(manga: SManga): String = ManhuarmListingParser.resolveSiteUrl(manga.url, baseUrl)

    override fun getChapterUrl(chapter: SChapter): String = ManhuarmListingParser.resolveSiteUrl(chapter.url, baseUrl)

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val path = ManhuarmListingParser.extractMangaPath(url) ?: return null
        val manga = SManga(url = path, title = "")
        val update = getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
        return update.manga()
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = v10Reader.getPageListOrNull(getChapterUrl(chapter), localSettings)
        ?: throw IOException("Unable to load chapter pages from Manhuarm (unsupported reader layout or missing metadata)")

    companion object {
        private const val FONT_SIZE_PREF = "fontSizePref"
        private const val FONT_NAME_PREF = "fontNamePref"
        private const val DIALOG_BOX_SCALE_PREF = "dialogBoxScalePref"
        private const val DISABLE_WORD_BREAK_PREF = "disableWordBreakPref"
        private const val DISABLE_TRANSLATOR_PREF = "disableTranslatorPref"
        private const val TRANSLATE_SYNOPSIS_PREF = "translateSynopsisPref"
        private const val TRANSLATOR_PROVIDER_PREF = "translatorProviderPref"
        private const val CUSTOM_UA_PREF = "customUserAgentPref"
        private const val DEFAULT_FONT_SIZE = "28"
    }
}

internal object AltUsedHeaderInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val altUsed = request.header("Alt-Used") ?: return chain.proceed(request)
        if (!altUsed.contains("://")) return chain.proceed(request)
        val normalized = altUsed.toHttpUrlOrNull()?.host ?: return chain.proceed(request)
        return chain.proceed(
            request.newBuilder()
                .header("Alt-Used", normalized)
                .build(),
        )
    }
}

internal object ManhuarmListingParser {
    private const val ARCHIVE_CARD_SELECTOR = ".mrm-arch__grid .mrm-ac"
    private const val SEARCH_CARD_SELECTOR = ".mrm-results__grid .mrm-r-item"
    private const val ARCHIVE_NEXT_SELECTOR = "nav.mrm-arch__pager a.next, a.next.page-numbers, a.next"
    private const val SEARCH_NEXT_SELECTOR = "a.mrm-pager__btn[rel=next], nav.mrm-arch__pager a.next, a.next.page-numbers, a.next"

    private val SUPPORTED_PATH_PREFIXES = setOf("manga", "adult")
    private val IMAGE_ATTR_PRIORITY = listOf("data-src", "data-lazy-src", "data-original", "src")

    fun parseListingPage(document: Document, baseUrl: String, isSearch: Boolean): MangasPage {
        ensureValidListingDocument(document, isSearch)
        val mangas = parseMangaList(document, baseUrl)
        val nextSelector = if (isSearch) SEARCH_NEXT_SELECTOR else ARCHIVE_NEXT_SELECTOR
        val hasNextPage = mangas.isNotEmpty() && document.selectFirst(nextSelector) != null
        return MangasPage(mangas, hasNextPage)
    }

    fun parseMangaList(document: Document, baseUrl: String): List<SManga> {
        val archiveCards = document.select(ARCHIVE_CARD_SELECTOR)
        if (archiveCards.isNotEmpty()) {
            return archiveCards.mapNotNull { parseArchiveCard(it, baseUrl) }
        }
        return document.select(SEARCH_CARD_SELECTOR).mapNotNull { parseSearchCard(it, baseUrl) }
    }

    fun extractMangaPath(url: HttpUrl): String? {
        val segments = url.pathSegments
        if (segments.size < 2) return null
        val prefix = segments[0].lowercase()
        val slug = segments[1].trim()
        if (prefix !in SUPPORTED_PATH_PREFIXES || slug.isEmpty()) return null
        return "/$prefix/$slug/"
    }

    fun resolveSiteUrl(rawUrl: String, baseUrl: String): String {
        val trimmed = rawUrl.trim()
        val base = baseUrl.trimEnd('/')
        val parsed = trimmed.runCatching { toHttpUrl() }.getOrNull()
        if (parsed != null) {
            val baseHost = baseUrl.runCatching { toHttpUrl().host }.getOrNull()
            if (parsed.host == baseHost || extractMangaPath(parsed) != null) {
                val path = parsed.encodedPath
                val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
                if (path.isNotBlank()) return "$base$path$query"
            }
            return trimmed
        }
        return "$base/${trimmed.trimStart('/')}"
    }

    fun resolveImageUrl(element: Element?, baseUrl: String): String? {
        if (element == null) return null
        for (attr in IMAGE_ATTR_PRIORITY) {
            val raw = element.attr(attr).trim()
            if (raw.isEmpty() || raw.startsWith("data:", ignoreCase = true)) continue
            return normalizeUrl(raw, element.absUrl(attr), baseUrl)
        }
        val srcsetUrl = element.attr("srcset")
            .split(',')
            .mapNotNull { candidate ->
                val part = candidate.trim().substringBefore(' ').trim()
                part.takeIf { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
            }
            .lastOrNull()
        return srcsetUrl?.let { normalizeUrl(it, "", baseUrl) }
    }

    private fun parseArchiveCard(element: Element, baseUrl: String): SManga? {
        val titleLink = element.selectFirst(".mrm-ac__title a")
        val coverLink = element.selectFirst("a.mrm-ac__cover")
        val link = titleLink ?: coverLink ?: return null
        val href = normalizeUrl(link.attr("href"), link.absUrl("href"), baseUrl) ?: return null
        val path = toRelativePath(href, baseUrl) ?: return null
        val img = element.selectFirst(".mrm-ac__cover img") ?: element.selectFirst("img")
        val title = titleLink?.text()?.trim()?.takeIf(String::isNotEmpty)
            ?: link.attr("title").trim().takeIf(String::isNotEmpty)
            ?: img?.attr("alt")?.trim()?.takeIf(String::isNotEmpty)
            ?: return null
        return SManga(
            url = path,
            title = title,
            thumbnailUrl = resolveImageUrl(img, baseUrl),
        )
    }

    private fun parseSearchCard(element: Element, baseUrl: String): SManga? {
        val link = element.selectFirst("a.mrm-r-item__link") ?: return null
        val href = normalizeUrl(link.attr("href"), link.absUrl("href"), baseUrl) ?: return null
        val path = toRelativePath(href, baseUrl) ?: return null
        val img = element.selectFirst(".mrm-r-item__art img") ?: element.selectFirst("img")
        val title = element.selectFirst(".mrm-r-item__title")?.text()?.trim()?.takeIf(String::isNotEmpty)
            ?: link.attr("title").trim().takeIf(String::isNotEmpty)
            ?: img?.attr("alt")?.trim()?.takeIf(String::isNotEmpty)
            ?: return null
        return SManga(
            url = path,
            title = title,
            thumbnailUrl = resolveImageUrl(img, baseUrl),
        )
    }

    private fun ensureValidListingDocument(document: Document, isSearch: Boolean) {
        val title = document.title()
        if (title.contains("Just a moment", ignoreCase = true) ||
            document.selectFirst("#challenge-form, #cf-challenge-running") != null
        ) {
            throw IOException("Cloudflare challenge encountered. Open in WebView to continue.")
        }
        val hasKnownContainer = document.selectFirst(
            ".mrm-arch__grid, .mrm-results__grid, .mrm-empty, .mrm-arch, .mrm-search",
        ) != null
        if (!hasKnownContainer) {
            val kind = if (isSearch) "search" else "archive"
            throw IOException("Unexpected Manhuarm $kind layout (title='$title')")
        }
    }

    private fun normalizeUrl(raw: String, absCandidate: String, baseUrl: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.startsWith("data:", ignoreCase = true)) return null
        return when {
            value.startsWith("https://", ignoreCase = true) ||
                value.startsWith("http://", ignoreCase = true) -> value
            value.startsWith("//") -> "https:$value"
            absCandidate.startsWith("http://", ignoreCase = true) ||
                absCandidate.startsWith("https://", ignoreCase = true) -> absCandidate
            else -> baseUrl.trimEnd('/') + "/" + value.trimStart('/')
        }
    }

    private fun toRelativePath(absoluteUrl: String, baseUrl: String): String? {
        val parsed = absoluteUrl.runCatching { toHttpUrl() }.getOrNull() ?: return null
        val base = baseUrl.runCatching { toHttpUrl() }.getOrNull() ?: return null
        if (parsed.host != base.host) return extractMangaPath(parsed)
        val path = parsed.encodedPath
        return if (path.isNotBlank()) path else null
    }
}
