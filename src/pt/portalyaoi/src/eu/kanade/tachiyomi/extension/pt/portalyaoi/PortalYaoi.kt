package eu.kanade.tachiyomi.extension.pt.portalyaoi

import eu.kanade.tachiyomi.multisrc.madara.MadaraNoAjax
import eu.kanade.tachiyomi.network.HttpException
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.asJsoup
import keiyoushi.utils.getTurnstileToken
import keiyoushi.utils.parseAs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.Inet4Address
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class PortalYaoi : MadaraNoAjax() {
    override val chapterDateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

    // Avoid background view-count POSTs and parallel per-genre related-manga bursts.
    override val sendViewCount get() = false
    override val supportsRelatedMangas get() = false

    override suspend fun getPopularMangaList(page: Int) = archivePage(page, "views", "/?post_type=wp-manga")

    override suspend fun getLatestMangaList(page: Int) = archivePage(page, "latest", "/?post_type=wp-manga")

    override fun nextPageSelector(): String = NEXT_PAGE_SELECTOR

    override fun OkHttpClient.Builder.configureClient() = rateLimit(1, 2.seconds) {
        !it.encodedPath.startsWith("/wp-content/uploads/")
    }.dns { hostname ->
        val addresses = Dns.SYSTEM.lookup(hostname)
        addresses.sortedBy { it !is Inet4Address }
    }.apply {
        // Android injects `X-Requested-With: <app id>` in every WebView navigation and this site's
        // firewall answers that with the hard block page, so the rule must exist before the pass.
        WebViewOriginHeader.ensure(baseUrl)
        // The host interceptor opens a WebView on the engine's default UA, which is exactly the
        // signature Cloudflare hard-blocks here, so it can never finish. Ours solves the challenge
        // with the same UA OkHttp uses, which also makes the issued cf_clearance reusable.
        interceptors().removeAll { it.javaClass.simpleName == "CloudflareInterceptor" }
        addInterceptor(PortalYaoiChallengeInterceptor())
    }

    override fun Headers.Builder.configureHeaders() = apply {
        WebViewOriginHeader.ensure(baseUrl)
        // Same header, same rule: OkHttp must not reintroduce what the WebView rule strips.
        removeAll("X-Requested-With")
        // Measured on the device (2026-12-05): a UA carrying the WebView markers "; wv" and
        // "Version/4.0" gets Cloudflare's hard "You are unable to access" block, while a plain mobile
        // Chrome UA gets the ordinary solvable "Just a moment..." challenge. The engine's own string
        // is therefore the one value that must never be sent.
        set("User-Agent", BROWSER_USER_AGENT)
        set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")
    }

    override fun parseArchive(document: Document): List<SManga> {
        ensureNotChallenged(document)
        val pyhMangas = parsePyhArchive(document, baseUrl)
        if (pyhMangas.isNotEmpty()) return pyhMangas
        val items = document.select("div.manga-item")
        // The site moved to a custom listing grid; the stock Madara card selectors match nothing.
        if (items.isEmpty()) return super.parseArchive(document)
        return items.mapNotNull { item ->
            val titleLink = item.selectFirst("h3.manga-title a") ?: item.selectFirst("a.manga-thumbnail") ?: return@mapNotNull null
            val href = titleLink.absUrl("href").ifBlank { titleLink.attr("href") }
            if (href.isBlank()) return@mapNotNull null
            val cover = item.selectFirst("img.manga-thumbnail-img") ?: item.selectFirst("img")
            SManga.create().apply {
                setUrlWithoutDomain(href)
                title = item.selectFirst("h3.manga-title a")?.text()?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: titleLink.attr("title").trim()
                thumbnailUrl = cover?.let { img ->
                    img.absUrl("src").ifBlank { img.absUrl("data-src") }.ifBlank { img.attr("src") }
                }
            }
        }.distinctBy { it.url }
    }

    // The site's theme renamed the chapter row; keep legacy selectors as fallback.
    override fun chapterListSelector(): String = CHAPTER_LIST_SELECTOR

    override val chapterNameSelector: String = CHAPTER_NAME_SELECTOR

    override val chapterDateSelector: String = CHAPTER_DATE_SELECTOR

    override fun parseDetails(document: Document, id: String, preserveUrl: String?): SManga {
        if (document.selectFirst("section.pyh-manga-hero h1") != null) {
            ensureNotChallenged(document)
            return parsePyhDetails(document, id, preserveUrl, baseUrl)
        }
        val heroTitle = document.selectFirst("h1.manga-hero-title") ?: return super.parseDetails(document, id, preserveUrl)
        ensureNotChallenged(document)
        val location = document.location()
        return SManga.create().apply {
            url = preserveUrl?.takeIf { path -> path.any { !it.isDigit() } }
                ?: location.substringAfter(baseUrl).trimEnd('/').ifBlank { "/manga/$id" }
            title = heroTitle.text().trim()
            author = document.select(".manga-hero-author .author-name a").eachText()
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifBlank { null }
            artist = document.select(".brand-badge.badge-artist a").eachText()
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifBlank { null }
            description = document.selectFirst(".manga-hero-synopsis-box")?.text()?.trim()?.ifBlank { null }
            genres = document.select("a[href*='/genero/']").eachText()
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val badge = document.selectFirst(".brand-badge.badge-status")?.text().orEmpty()
            status = parseStatusBadge(badge)
            thumbnailUrl = document.selectFirst("meta[property=og:image]")?.attr("content")
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val first = fetchChapterDocument(chapterUrl)
        val document = if (first.selectFirst("#single-pager") != null) {
            client.get(chapterUrl.toHttpUrl().newBuilder().addQueryParameter("style", "list").build(), Fetch.DOCUMENT).asJsoup()
        } else {
            first
        }
        ensureNotChallenged(document)
        val pyIdxImgs = document.select(".wp-manga-chapter-img[data-py-idx]")
        if (pyIdxImgs.isNotEmpty()) {
            return fetchPyIdxPages(document, chapterUrl, pyIdxImgs)
        }
        return parsePages(document)
    }

    private suspend fun fetchPyIdxPages(
        document: Document,
        chapterUrl: String,
        pyIdxImgs: List<Element>,
    ): List<Page> {
        val config = extractPyStreamConfig(document, baseUrl, pyIdxImgs)
            ?: throw IOException("ID do capítulo não encontrado no leitor do Portal Yaoi.")
        var verified = false
        val collected = LinkedHashMap<String, String>()

        suspend fun loadStage(stage: Int) {
            var response = fetchPyStreamStage(config.ajaxUrl, chapterUrl, config.chapId, stage)
            if (response == null && !verified) {
                verifyPyTurnstile(config.ajaxUrl, chapterUrl, config.siteKey)
                verified = true
                response = fetchPyStreamStage(config.ajaxUrl, chapterUrl, config.chapId, stage)
            }
            if (response == null) throw HttpException(401)
            collected.putAll(decodePyStreamResponse(response, config.chapId))
        }

        loadStage(1)
        if (config.indices.any { it !in collected }) {
            loadStage(2)
        }
        val pages = config.indices.mapIndexedNotNull { pageIndex, pyIdx ->
            val url = collected[pyIdx]?.let(::normalizePageUrl)
            url?.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                Page(pageIndex, chapterUrl, it)
            }
        }
        if (pages.isEmpty()) {
            throw IOException("Nenhuma página retornada pelo leitor do Portal Yaoi.")
        }
        return pages
    }

    private fun ajaxHeaders(): Headers = headersBuilder()
        .set("Accept", "*/*")
        .set("X-Requested-With", "XMLHttpRequest")
        .set("Origin", baseUrl.trimEnd('/'))
        .build()

    private suspend fun fetchPyStreamStage(
        ajaxUrl: String,
        chapterUrl: String,
        chapId: String,
        stage: Int,
    ): PyStreamResponse? {
        val body = FormBody.Builder()
            .add("action", "py_r_stream")
            .add("cid", chapId)
            .add("stage", stage.toString())
            .build()
        val response = client.post(ajaxUrl, ajaxHeaders(), Fetch.XHR.from(chapterUrl), body, ensureSuccess = false)
        if (response.code == 401) {
            response.close()
            return null
        }
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw HttpException(code)
        }
        return response.parseAs()
    }

    private suspend fun verifyPyTurnstile(
        ajaxUrl: String,
        chapterUrl: String,
        siteKey: String,
    ) {
        val token = getTurnstileToken(chapterUrl, siteKey)
        val body = FormBody.Builder()
            .add("action", "py_r_verify")
            .add("token", token)
            .build()
        val response = client.post(ajaxUrl, ajaxHeaders(), Fetch.XHR.from(chapterUrl), body, ensureSuccess = false)
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw HttpException(code)
        }
        val result = runCatching { response.parseAs<PyVerifyResponse>() }.getOrNull()
        if (result?.success == false) {
            throw IOException("O Portal Yaoi recusou a verificação de segurança.")
        }
    }

    public override fun parsePages(document: Document): List<Page> {
        ensureNotChallenged(document)
        val pages = parsePagesFromDocument(document)
        if (pages.isEmpty()) {
            System.err.println(
                "[PortalYaoi] pages=0 html=${document.html().length} at=${document.location()} " +
                    "pyIdx=${document.selectFirst("img[data-py-idx]") != null} " +
                    "pySrc=${document.selectFirst("img[data-py-src]") != null} " +
                    "pyKey=${extractPySrcKey(document).isNotEmpty()} " +
                    "streamToken=${document.selectFirst("img[data-stream-token]") != null} " +
                    "key=${extractStreamKey(document).isNotEmpty()}",
            )
        }
        return pages
    }

    // A managed challenge answers HTTP 403 with a 5 KB page, so the parser used to read zero cards and
    // report "nenhum encontrado". Failing loudly tells the user to solve the check in the WebView.
    private fun ensureNotChallenged(document: Document) {
        if (isCloudflareWafBlock(document)) throw Exception(CLOUDFLARE_WAF_BLOCK_MESSAGE)
        if (isCloudflareChallenge(document)) throw Exception(CLOUDFLARE_CHALLENGE_MESSAGE)
    }

    open fun pageListParse(document: Document): List<Page> = parsePagesFromDocument(document)

    override fun imageFromElement(element: Element): String? {
        val url = when {
            element.hasAttr("data-py-src") -> {
                decodePySrc(element.attr("data-py-src"), extractPySrcKey(element.ownerDocument()))
            }
            element.hasAttr("data-stream-token") -> {
                decodeStreamToken(element.attr("data-stream-token"), extractStreamKey(element.ownerDocument()))
            }
            element.hasAttr("data-py-vnode") -> {
                val key = extractVnodeKey(element.ownerDocument())
                decodePyVnode(element.attr("data-py-vnode"), key)
            }
            element.hasAttr("data-content-node") -> {
                val key = extractKey(element.ownerDocument())
                decodeContentNode(element.attr("data-content-node"), key)
            }
            element.hasAttr("data-obf") -> decodePageUrl(element.attr("data-obf"))
            else -> {
                val dataSrc = resolveImageUrl(element.attr("data-src"), element.attr("abs:data-src"))
                val dataLazy = resolveImageUrl(element.attr("data-lazy-src"), element.attr("abs:data-lazy-src"))
                dataSrc ?: dataLazy ?: super.imageFromElement(element)
            }
        }
        return url?.takeUnless { it.isBlank() || it.startsWith("data:") }
    }

    data class ParsedMangaDetails(
        val title: String,
        val author: String?,
        val artist: String?,
        val description: String?,
        val genre: String?,
        val thumbnailUrl: String?,
    )

    companion object {
        const val DEFAULT_NODE_KEY = "8a4346524681d2d9322f02ebb94cf4bd7f4f57f1811d326936efc760cf140a88"
        const val DEFAULT_VNODE_KEY = "ec348a190c6be32a50747ae7be0dcbdda3da8e0bd3a0b76bf1a4bfa3b0dc3903"
        const val DEFAULT_TURNSTILE_SITE_KEY = "0x4AAAAAAHBFLB0k0vopn5X5"

        private val PY_AJAX_URL_REGEX = """(?:var|let|const)\s+ajaxUrl\s*=\s*["']([^"']+)["']""".toRegex()
        private val PY_SITE_KEY_REGEX = """(?:var|let|const)\s+tsSiteKey\s*=\s*["']([^"']+)["']""".toRegex()

        internal class PyStreamConfig(
            val chapId: String,
            val ajaxUrl: String,
            val siteKey: String,
            val indices: List<String>,
        )

        private fun isSameOrigin(candidate: String, baseUrl: String): Boolean {
            val c = candidate.toHttpUrlOrNull() ?: return false
            val b = baseUrl.toHttpUrlOrNull() ?: return false
            return c.scheme == b.scheme && c.host == b.host && c.port == b.port
        }

        private fun normalizePageUrl(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        }

        internal fun extractPyStreamConfig(
            document: Document,
            baseUrl: String,
            pyIdxImgs: List<Element> = document.select(".wp-manga-chapter-img[data-py-idx]"),
        ): PyStreamConfig? {
            val chapId = document.selectFirst("#wp-manga-current-chap")?.attr("data-id")?.trim().orEmpty()
            if (chapId.isEmpty()) return null
            val cleanBase = baseUrl.trimEnd('/')
            val scripts = document.select("script:containsData(py_r_stream)")
                .ifEmpty { document.select("script:containsData(tsSiteKey)") }
            var ajaxRaw: String? = null
            var siteKeyRaw: String? = null
            for (script in scripts) {
                val data = script.data()
                if (ajaxRaw == null) ajaxRaw = PY_AJAX_URL_REGEX.find(data)?.groupValues?.get(1)
                if (siteKeyRaw == null) siteKeyRaw = PY_SITE_KEY_REGEX.find(data)?.groupValues?.get(1)
            }
            val ajaxUrl = ajaxRaw?.let { raw ->
                val unescaped = raw.replace("\\/", "/").trim()
                val resolved = if (unescaped.startsWith("/") && !unescaped.startsWith("//")) {
                    "$cleanBase$unescaped"
                } else {
                    unescaped
                }
                resolved.takeIf { isSameOrigin(it, cleanBase) }
            } ?: "$cleanBase/wp-admin/admin-ajax.php"
            val siteKey = siteKeyRaw?.trim()?.takeIf(String::isNotEmpty) ?: DEFAULT_TURNSTILE_SITE_KEY
            val indices = pyIdxImgs.mapNotNull { it.attr("data-py-idx").trim().takeIf(String::isNotEmpty) }
            return PyStreamConfig(chapId, ajaxUrl, siteKey, indices)
        }

        fun unpackPyStreamPayload(value: String, key: String): String {
            if (value.isBlank() || key.isEmpty()) return ""
            return runCatching {
                val raw = try {
                    java.util.Base64.getDecoder().decode(value.trim())
                } catch (_: Throwable) {
                    android.util.Base64.decode(value.trim(), android.util.Base64.DEFAULT)
                }
                val keyBytes = key.toByteArray(Charsets.ISO_8859_1)
                val out = ByteArray(raw.size) { i ->
                    ((raw[i].toInt() and 0xFF) xor (keyBytes[i % keyBytes.size].toInt() and 0xFF)).toByte()
                }
                String(out, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        internal fun parsePyStreamPages(element: JsonElement): Map<String, String> = when (element) {
            is JsonObject -> buildMap {
                for ((key, value) in element) {
                    val url = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
                    if (!url.isNullOrEmpty()) put(key, url)
                }
            }
            is JsonArray -> buildMap {
                element.forEachIndexed { index, value ->
                    val url = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
                    if (!url.isNullOrEmpty()) put(index.toString(), url)
                }
            }
            else -> emptyMap()
        }

        internal fun decodePyStreamResponse(
            response: PyStreamResponse,
            chapId: String,
        ): Map<String, String> {
            if (response.success != true || chapId.isBlank()) return emptyMap()
            val data = response.data ?: return emptyMap()
            val payload = data.p?.takeIf(String::isNotBlank) ?: return emptyMap()
            val key = data.k?.takeIf(String::isNotBlank) ?: return emptyMap()
            val unpacked = unpackPyStreamPayload(payload, "$key:$chapId")
            if (unpacked.isBlank()) return emptyMap()
            return runCatching { parsePyStreamPages(unpacked.parseAs<JsonElement>()) }.getOrDefault(emptyMap())
        }

        const val NEXT_PAGE_SELECTOR = "nav.pyh-pagination a.next.page-numbers, a.next.page-numbers, div.nav-previous, a.nextpostslink, #navigation-ajax"
        const val CHAPTER_LIST_SELECTOR = "a.pyh-chap-card, li.c-manga-chapter"
        const val CHAPTER_NAME_SELECTOR = ".pyh-chap-card-title"
        const val CHAPTER_DATE_SELECTOR = ".pyh-chap-card-date, span.chapter-release-date"

        private fun parseStatusBadge(badge: String): SManga.Status = when {
            badge.contains("Em Andamento", true) ||
                badge.contains("Lançamento", true) ||
                badge.contains("Lancamento", true) -> SManga.Status.ONGOING
            badge.contains("Completo", true) ||
                badge.contains("Finalizado", true) ||
                badge.contains("Concluído", true) ||
                badge.contains("Concluido", true) -> SManga.Status.COMPLETED
            badge.contains("Hiato", true) -> SManga.Status.ON_HIATUS
            badge.contains("Cancelado", true) -> SManga.Status.CANCELLED
            else -> SManga.Status.UNKNOWN
        }

        fun parsePyhArchive(document: Document, baseUrl: String): List<SManga> {
            val cards = document.select("article.pyh-card")
            if (cards.isEmpty()) return emptyList()
            val cleanBase = baseUrl.trimEnd('/')
            return cards.mapNotNull { card ->
                val titleLink = card.selectFirst("h3.pyh-card-title a")
                val coverLink = card.selectFirst("a.pyh-card-cover")
                val link = titleLink ?: coverLink ?: return@mapNotNull null
                val href = link.absUrl("href").ifBlank { link.attr("href") }.trim()
                if (href.isBlank()) return@mapNotNull null
                val relativeUrl = when {
                    href.startsWith(cleanBase) -> href.removePrefix(cleanBase).ifBlank { "/" }
                    href.startsWith("http://") || href.startsWith("https://") -> {
                        val afterScheme = href.substringAfter("://")
                        val slashIdx = afterScheme.indexOf('/')
                        if (slashIdx >= 0) afterScheme.substring(slashIdx) else href
                    }
                    else -> href
                }
                val cover = card.selectFirst("a.pyh-card-cover img") ?: card.selectFirst("img")
                val title = titleLink?.text()?.trim()?.takeIf(String::isNotEmpty)
                    ?: link.attr("title").trim().takeIf(String::isNotEmpty)
                    ?: cover?.attr("alt")?.trim()?.takeIf(String::isNotEmpty)
                    ?: return@mapNotNull null
                SManga(
                    url = relativeUrl,
                    title = title,
                    thumbnailUrl = cover?.let { img ->
                        resolveImageUrl(img.attr("data-src"), img.absUrl("data-src"))
                            ?: resolveImageUrl(img.attr("data-lazy-src"), img.absUrl("data-lazy-src"))
                            ?: resolveImageUrl(img.attr("src"), img.absUrl("src"))
                    },
                )
            }.distinctBy { it.url }
        }

        fun parsePyhDetails(document: Document, id: String, preserveUrl: String?, baseUrl: String): SManga {
            val heroTitle = document.selectFirst("section.pyh-manga-hero h1")?.text()?.trim().orEmpty()
            val location = document.location()
            val cleanBase = baseUrl.trimEnd('/')
            val statusText = document.selectFirst(".pyh-meta-chip.is-accent")?.text().orEmpty()
                .ifBlank { document.selectFirst(".brand-badge.badge-status")?.text().orEmpty() }
            val authorText = document.select(".pyh-meta-chip:has(i.fa-pen-nib)").eachText()
                .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ").ifBlank { null }
                ?: document.select(".manga-hero-author .author-name a").eachText()
                    .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ").ifBlank { null }
            val poster = document.selectFirst(".pyh-manga-poster img")
            val thumb = poster?.let { img ->
                resolveImageUrl(img.attr("data-src"), img.absUrl("data-src"))
                    ?: resolveImageUrl(img.attr("src"), img.absUrl("src"))
            } ?: document.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.ifBlank { null }
            val mangaUrl = preserveUrl?.takeIf { path -> path.any { !it.isDigit() } }
                ?: location.substringAfter(cleanBase).trimEnd('/').ifBlank { "/manga/$id" }
            val genreList = document.select(".pyh-manga-genres a.pyh-genre-pill").eachText()
                .ifEmpty { document.select("a[href*='/genero/']").eachText() }
                .map(String::trim).filter(String::isNotEmpty).distinct()
            return SManga(
                url = mangaUrl,
                title = heroTitle,
                author = authorText,
                artist = document.select(".brand-badge.badge-artist a").eachText()
                    .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ").ifBlank { null },
                description = document.selectFirst(".pyh-manga-synopsis")?.text()?.trim()?.ifBlank { null },
                genres = genreList,
                status = parseStatusBadge(statusText),
                thumbnailUrl = thumb,
            )
        }

        // A Chrome-for-Android UA: identical to the WebView engine's string minus the "; wv" marker and
        // "Version/4.0", which are exactly what the site's firewall turns into the hard block.
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

        const val CLOUDFLARE_CHALLENGE_MESSAGE = "O Portal Yaoi está pedindo a verificação do Cloudflare. " +
            "Abra a página no WebView do Mihon (menu da extensão → Abrir no WebView), " +
            "conclua a verificação e tente novamente."

        // A firewall block is not a challenge: reloading or solving anything does not clear it.
        const val CLOUDFLARE_WAF_BLOCK_MESSAGE = "O Portal Yaoi recusou a conexão no firewall do Cloudflare " +
            "(bloqueio, não verificação). Atualize o Android System WebView e tente novamente."

        private val CHALLENGE_TITLES = listOf("Just a moment", "Um momento")

        /** The hard block page: `Attention Required! | Cloudflare` plus `Sorry, you have been blocked`. */
        fun isCloudflareWafBlock(document: Document): Boolean {
            val title = document.title()
            if (title.contains("Attention Required", ignoreCase = true)) return true
            if (document.selectFirst("#cf-error-details, .cf-error-details") != null) return true
            val body = document.body()?.text().orEmpty()
            return body.contains("Sorry, you have been blocked", ignoreCase = true) ||
                body.contains("error code: 1020", ignoreCase = true)
        }

        fun isCloudflareChallenge(document: Document): Boolean {
            val title = document.title()
            if (CHALLENGE_TITLES.any { title.contains(it, ignoreCase = true) }) return true
            if (document.selectFirst("form#challenge-form, #cf-chl-widget, #challenge-running, script[src*=challenge-platform]") != null) {
                return true
            }
            return document.select("script").any { it.data().contains("cf_chl_opt") }
        }

        private val VNODE_KEY_REGEX = """(?:var|let|const)\s+__k\s*=\s*["']([^"']+)["']""".toRegex()
        private val KEY_REGEX = """(?:var|let|const)\s+_+k\s*=\s*["']([^"']+)["']""".toRegex()

        fun extractKey(document: Document?): String {
            if (document == null) return DEFAULT_NODE_KEY
            val scripts = document.select("script#lbl-shield-decrypt, script:containsData(_k)")
            for (element in scripts) {
                val match = KEY_REGEX.find(element.data())
                if (match != null) {
                    val found = match.groupValues[1].trim()
                    if (found.isNotEmpty()) return found
                }
            }
            return DEFAULT_NODE_KEY
        }

        fun extractVnodeKey(document: Document?): String {
            if (document == null) return DEFAULT_VNODE_KEY
            val scripts = document.select("script:containsData(__k), script:containsData(_k)")
            for (element in scripts) {
                val match = VNODE_KEY_REGEX.find(element.data()) ?: KEY_REGEX.find(element.data())
                if (match != null) {
                    val found = match.groupValues[1].trim()
                    if (found.isNotEmpty()) return found
                }
            }
            return DEFAULT_VNODE_KEY
        }

        private val PY_SRC_KEY_REGEX = """var\s+_m([0-3])\s*=\s*["']([0-9a-fA-F]+)["']""".toRegex()

        fun extractPySrcKey(document: Document?): String {
            if (document == null) return ""
            for (element in document.select("script:containsData(_m0)")) {
                val map = PY_SRC_KEY_REGEX.findAll(element.data())
                    .associate { it.groupValues[1] to it.groupValues[2] }
                val parts = (0..3).map { map[it.toString()] }
                if (parts.all { it != null }) {
                    return parts.joinToString("") { it.orEmpty() }
                }
            }
            return ""
        }

        fun decodePySrc(value: String, key: String): String {
            if (value.isBlank() || key.isEmpty()) return ""
            return runCatching {
                val raw = try {
                    java.util.Base64.getDecoder().decode(value.trim())
                } catch (_: Throwable) {
                    android.util.Base64.decode(value.trim(), android.util.Base64.DEFAULT)
                }
                if (raw.size <= 4) return ""
                val keyBytes = key.toByteArray(Charsets.ISO_8859_1)
                val fullKey = ByteArray(4 + keyBytes.size)
                raw.copyInto(fullKey, destinationOffset = 0, startIndex = 0, endIndex = 4)
                keyBytes.copyInto(fullKey, destinationOffset = 4)
                val s = IntArray(256) { it }
                var j = 0
                for (i in 0 until 256) {
                    j = (j + s[i] + (fullKey[i % fullKey.size].toInt() and 0xFF)) and 0xFF
                    val tmp = s[i]
                    s[i] = s[j]
                    s[j] = tmp
                }
                var i = 0
                j = 0
                val out = ByteArray(raw.size - 4)
                for (idx in out.indices) {
                    i = (i + 1) and 0xFF
                    j = (j + s[i]) and 0xFF
                    val tmp = s[i]
                    s[i] = s[j]
                    s[j] = tmp
                    val k = s[(s[i] + s[j]) and 0xFF]
                    out[idx] = ((raw[idx + 4].toInt() and 0xFF) xor k).toByte()
                }
                String(out, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        private val STREAM_KEY_REGEX = """var\s+_t([0-3])\s*=\s*["']([0-9a-fA-F]+)["']""".toRegex()

        fun extractStreamKey(document: Document?): String {
            if (document == null) return ""
            for (element in document.select("script:containsData(_t0)")) {
                val map = STREAM_KEY_REGEX.findAll(element.data())
                    .associate { it.groupValues[1] to it.groupValues[2] }
                val parts = (0..3).map { map[it.toString()] }
                if (parts.all { it != null }) {
                    return parts.joinToString("") { it.orEmpty() }
                }
            }
            return ""
        }

        fun decodeStreamToken(value: String, key: String): String {
            if (value.isBlank() || key.isEmpty()) return ""
            return runCatching {
                val raw = try {
                    java.util.Base64.getDecoder().decode(value.trim())
                } catch (_: Throwable) {
                    android.util.Base64.decode(value.trim(), android.util.Base64.DEFAULT)
                }
                val out = ByteArray(raw.size) { i ->
                    val shifted = ((raw[i].toInt() and 0xFF) - 23) and 0xFF
                    (shifted xor key[i % key.length].code).toByte()
                }
                String(out, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        fun decodePyVnode(value: String, key: String = DEFAULT_VNODE_KEY): String {
            if (value.isBlank()) return ""
            return runCatching {
                val s = value.reversed().trim()
                val klen = key.length
                val raw = ByteArray(s.length / 2) { i ->
                    val byteVal = s.substring(i * 2, i * 2 + 2).toInt(16)
                    val keyChar = key[i % klen].code
                    val xored = byteVal xor keyChar
                    val orig = (xored - 17 + 256) % 256
                    orig.toByte()
                }
                String(raw, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        fun decodeContentNode(value: String, key: String = DEFAULT_NODE_KEY): String {
            if (value.isBlank()) return ""
            return runCatching {
                val raw = try {
                    java.util.Base64.getDecoder().decode(value.reversed().trim())
                } catch (_: Throwable) {
                    android.util.Base64.decode(value.reversed().trim(), android.util.Base64.DEFAULT)
                }
                val keyBytes = key.toByteArray(Charsets.UTF_8)
                val out = ByteArray(raw.size) { i ->
                    (raw[i].toInt() and 0xFF xor (keyBytes[i % keyBytes.size].toInt() and 0xFF)).toByte()
                }
                String(out, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        fun decodePageUrl(value: String): String {
            if (value.isBlank()) return ""
            return runCatching {
                val raw = try {
                    java.util.Base64.getDecoder().decode(value.reversed().trim())
                } catch (_: Throwable) {
                    android.util.Base64.decode(value.reversed().trim(), android.util.Base64.DEFAULT)
                }
                String(raw, Charsets.UTF_8).trim()
            }.getOrDefault("")
        }

        fun resolveImageUrl(raw: String?, abs: String?): String? {
            if (raw == null) return null
            val trimmed = raw.trim()
            if (trimmed.isBlank() || trimmed.startsWith("data:")) return null
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
            return abs?.trim()?.takeIf(String::isNotBlank)
        }

        fun parsePagesFromDocument(document: Document): List<Page> {
            // Current reader uses a 1x1 gif plus `data-py-src` (RC4 with 4-byte salt + `_m0.._m3` key).
            val pySrcImgs = document.select(".wp-manga-chapter-img[data-py-src]")
            if (pySrcImgs.isNotEmpty()) {
                val key = extractPySrcKey(document)
                return pySrcImgs.mapIndexedNotNull { index, element ->
                    val realUrl = decodePySrc(element.attr("data-py-src"), key)
                    realUrl.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                        Page(index, document.location(), it)
                    }
                }
            }

            // Legacy reader replaces chapter images with a 1x1 gif plus `data-stream-token`; the real URL is
            // base64 → (-23) → XOR with the per-page `_t0.._t3` key that the inline script publishes.
            val streamImgs = document.select(".wp-manga-chapter-img[data-stream-token]")
            if (streamImgs.isNotEmpty()) {
                val key = extractStreamKey(document)
                return streamImgs.mapIndexedNotNull { index, element ->
                    val realUrl = decodeStreamToken(element.attr("data-stream-token"), key)
                    realUrl.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                        Page(index, document.location(), it)
                    }
                }
            }

            val vnodeImgs = document.select(".wp-manga-chapter-img[data-py-vnode]")
            if (vnodeImgs.isNotEmpty()) {
                val key = extractVnodeKey(document)
                return vnodeImgs.mapIndexedNotNull { index, element ->
                    val obfuscatedUrl = element.attr("data-py-vnode")
                    val realUrl = decodePyVnode(obfuscatedUrl, key)
                    realUrl.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                        Page(index, document.location(), it)
                    }
                }
            }

            val contentNodeImgs = document.select(".wp-manga-chapter-img[data-content-node]")
            if (contentNodeImgs.isNotEmpty()) {
                val key = extractKey(document)
                return contentNodeImgs.mapIndexedNotNull { index, element ->
                    val obfuscatedUrl = element.attr("data-content-node")
                    val realUrl = decodeContentNode(obfuscatedUrl, key)
                    realUrl.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                        Page(index, document.location(), it)
                    }
                }
            }

            val containerElements = document.select("div.page-break, li.blocks-gallery-item, .reading-content .text-left:not(:has(.blocks-gallery-item))")
            val imgElements = if (containerElements.isNotEmpty()) {
                containerElements.mapNotNull { it.selectFirst("img") }
            } else {
                document.select(".wp-manga-chapter-img, .reading-content img")
            }

            return imgElements.mapIndexedNotNull { index, img ->
                val url = when {
                    img.hasAttr("data-py-vnode") -> decodePyVnode(img.attr("data-py-vnode"), extractVnodeKey(img.ownerDocument()))
                    img.hasAttr("data-content-node") -> decodeContentNode(img.attr("data-content-node"), extractKey(img.ownerDocument()))
                    img.hasAttr("data-obf") -> decodePageUrl(img.attr("data-obf"))
                    else -> {
                        val dataSrc = resolveImageUrl(img.attr("data-src"), img.attr("abs:data-src"))
                        val dataLazy = resolveImageUrl(img.attr("data-lazy-src"), img.attr("abs:data-lazy-src"))
                        val src = resolveImageUrl(img.attr("src"), img.attr("abs:src"))
                        dataSrc ?: dataLazy ?: src
                    }
                }
                url?.takeUnless { it.isBlank() || it.startsWith("data:") }?.let {
                    Page(index, document.location(), it)
                }
            }
        }

        fun parseDetailsFromDocument(document: Document): ParsedMangaDetails = ParsedMangaDetails(
            title = document.selectFirst("div.post-title h3, div.post-title h1, #manga-title > h1")?.ownText()
                ?: document.selectFirst("div.post-title h1")?.text().orEmpty(),
            author = document.select("div.author-content > a, div.manga-authors > a").eachText().joinToString().ifBlank { null },
            artist = document.select("div.artist-content > a").eachText().joinToString().ifBlank { null },
            description = document.selectFirst("div.description-summary div.summary__content, div.summary_content div.post-content_item > h5 + div, div.summary_content div.manga-excerpt")?.text(),
            thumbnailUrl = document.selectFirst("div.summary_image img")?.attr("abs:src"),
            genre = document.select("div.genres-content a").eachText().joinToString().ifBlank { null },
        )

        fun parseChapterListFromDocument(document: Document): List<Pair<String, String>> = document.select("li.wp-manga-chapter").mapNotNull { element ->
            val link = element.selectFirst("a") ?: return@mapNotNull null
            val href = link.attr("abs:href").trimEnd('/')
            val slug = href.substringAfterLast('/')
            val name = link.text().trim()
            slug to name
        }
    }
}

@Serializable
internal class PyStreamResponse(
    val success: Boolean?,
    val data: PyStreamData?,
)

@Serializable
internal class PyStreamData(
    val p: String?,
    val k: String?,
)

@Serializable
private class PyVerifyResponse(
    val success: Boolean?,
)
