package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import app.cash.quickjs.QuickJs
import keiyoushi.utils.attrOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal const val READER_CHANGED = "Não foi possível ler as páginas do capítulo após todas as camadas"
internal const val LIBRARY_CHANGED = "Não foi possível ler a biblioteca do site"
internal const val CHAPTER_UNAVAILABLE = "Capítulo indisponível ou não encontrado no site"
internal const val VIDEO_CHAPTER = "Este capítulo usa um player de vídeo e não possui páginas de imagem"
internal const val CLOUDFLARE_BLOCKED = "Bloqueado pelo Cloudflare; abra a fonte no WebView para concluir a verificação"
internal const val SITE_PERMANENT_BAN =
    "O site XXX Yaoi (3xyaoi.com) bloqueou permanentemente esta conexão/IP (Sistema Antifraude). Não insista em novas tentativas nesta rede."
internal const val RATE_LIMITED =
    "O site limitou temporariamente as requisições (HTTP 429). Aguarde alguns instantes antes de tentar novamente"
internal const val PAGES_NOT_LOADED = "As páginas do capítulo não carregaram, tente novamente"
internal const val IMAGE_PATH = "/WP-manga/data/"

internal class ReaderExtraction(
    val urls: List<String>,
    val siteKey: String = "",
    val headers: Map<String, String> = emptyMap(),
    val format: String = "",
    val gate: GateConfig = GateConfig(),
    val diagnostics: List<String> = emptyList(),
)

/** Abstraction for evaluating sandboxed JS so tests can stub/verify the QuickJS layer on JVM. */
internal fun interface JsEvaluator {
    fun eval(script: String): String?
}

private val quickJsExecutor by lazy {
    Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "xxxyaoi-quickjs").apply { isDaemon = true }
    }
}

internal val defaultQuickJsEvaluator: JsEvaluator = JsEvaluator { script ->
    val future = quickJsExecutor.submit<String?> {
        try {
            QuickJs.create().use { it.evaluate(script) as? String }
        } catch (e: Throwable) {
            SafeLog.w("quickjs: eval failed (${e.javaClass.simpleName}: ${e.message?.take(120)})")
            null
        }
    }
    try {
        future.get(4, TimeUnit.SECONDS)
    } catch (e: Throwable) {
        future.cancel(true)
        SafeLog.w("quickjs: evaluation timed out or failed (${e.javaClass.simpleName})")
        null
    }
}

internal fun parseJsonOrNull(value: String): JsonElement? = runCatching { Json.parseToJsonElement(value.trim()) }.getOrNull()

private fun JsonObject.string(field: String): String? = (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private fun JsonObject.int(field: String): Int? = (this[field] as? JsonPrimitive)?.intOrNull

private fun JsonPrimitive.stringContentOrNull(): String? = if (isString) content else null

private fun originOf(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')

// ---------------------------------------------------------------------------
// Inline obfuscation helpers (hex-XOR string decoders & CSS z-index map)
// ---------------------------------------------------------------------------

/**
 * Finds inline hex-XOR string decoder functions (`function(h){...parseInt(h.substr(i,2),16)^K...}`)
 * and replaces their literal calls `fn('hex')` with decoded string literals so structural parsers
 * never break when the site rotates variable names or hides strings like `JSON.parse` / `/xy-gate`.
 */
internal fun deobfuscateHexXorStrings(script: String): Pair<String, List<String>> {
    val decodedValues = mutableListOf<String>()
    val fnPattern = Regex(
        """(?:var|let|const)\s+([\w$]+)\s*=\s*function\s*\(\s*[\w$]+\s*\)\s*\{[^\}]{0,220}?parseInt\([\s\S]{1,40}?,\s*16\s*\)\s*\^\s*(\d+)\s*\)""",
    )
    val fnNamedPattern = Regex(
        """function\s+([\w$]+)\s*\(\s*[\w$]+\s*\)\s*\{[^\}]{0,220}?parseInt\([\s\S]{1,40}?,\s*16\s*\)\s*\^\s*(\d+)\s*\)""",
    )
    val decoders = (fnPattern.findAll(script) + fnNamedPattern.findAll(script))
        .associate { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: return script to emptyList()) }
    if (decoders.isEmpty()) return script to emptyList()

    var out = script
    for ((name, xorKey) in decoders) {
        val callPattern = Regex("""\b${Regex.escape(name)}\(\s*(['"])([0-9a-fA-F]+)\1\s*\)""")
        out = callPattern.replace(out) { match ->
            val hex = match.groupValues[2]
            val decoded = decodeSingleByteXorHex(hex, xorKey)
            if (decoded != null) {
                decodedValues += decoded
                jsStringLiteral(decoded)
            } else {
                match.value
            }
        }
    }
    return out to decodedValues.distinct()
}

private fun decodeSingleByteXorHex(hex: String, key: Int): String? {
    if (hex.isEmpty() || hex.length % 2 != 0) return null
    val bytes = ByteArray(hex.length / 2)
    for (i in bytes.indices) {
        val b = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        bytes[i] = ((b xor key) and 0xFF).toByte()
    }
    return bytes.decodeToString()
}

/** Extracts `.class`/id -> z-index and CSS custom property (`--*`) mappings from `<style>` blocks. */
internal fun parseCssZIndexMap(document: Document): Map<String, String> {
    val map = mutableMapOf<String, String>()
    val blockRegex = Regex("""([.#][\w-]+|:root)\s*\{([^\}]*)\}""", RegexOption.IGNORE_CASE)
    val zRegex = Regex("""\bz-index\s*:\s*(-?\d+)""", RegexOption.IGNORE_CASE)
    val propRegex = Regex("""(--[\w-]+)\s*:\s*([^;!\}\r\n]+)""")
    for (style in document.select("style")) {
        for (block in blockRegex.findAll(style.data())) {
            val selector = block.groupValues[1]
            val body = block.groupValues[2]
            zRegex.find(body)?.groupValues?.get(1)?.let { map[selector] = it }
            for (prop in propRegex.findAll(body)) {
                map["$selector|${prop.groupValues[1]}"] = prop.groupValues[2].trim()
                if (selector == ":root") map["*|${prop.groupValues[1]}"] = prop.groupValues[2].trim()
            }
        }
    }
    return map
}

private fun Element.computedZIndex(cssMap: Map<String, String>): String {
    val inlineStyle = attrOrNull("style").orEmpty()
    Regex("""\bz-index\s*:\s*(-?\d+)""", RegexOption.IGNORE_CASE)
        .find(inlineStyle)?.groupValues?.get(1)?.let { return it }
    val idVal = id().takeIf { it.isNotBlank() }?.let { cssMap["#$it"] }
    if (idVal != null) return idVal
    for (cls in classNames()) {
        cssMap[".$cls"]?.let { return it }
    }
    return "0"
}

private fun Element.computedCustomProps(cssMap: Map<String, String>): Map<String, String> {
    val props = linkedMapOf<String, String>()
    cssMap.forEach { (k, v) -> if (k.startsWith("*|--")) props[k.removePrefix("*|")] = v }
    for (cls in classNames()) {
        cssMap.forEach { (k, v) -> if (k.startsWith(".$cls|--")) props[k.substringAfter('|')] = v }
    }
    if (id().isNotBlank()) {
        cssMap.forEach { (k, v) -> if (k.startsWith("#${id()}|--")) props[k.substringAfter('|')] = v }
    }
    val inlineStyle = attrOrNull("style").orEmpty()
    Regex("""(--[\w-]+)\s*:\s*([^;!\}\r\n]+)""").findAll(inlineStyle).forEach { m ->
        props[m.groupValues[1]] = m.groupValues[2].trim()
    }
    return props
}

/** Detects the query parameter used for pagination (`pg`, `page`, `pagina`, `paged`). */
internal fun extractPaginationParam(document: Document): String {
    val supported = listOf("pg", "page", "pagina", "paged")
    val scripts = document.select("script:not([src]):not([type=application/ld+json])").joinToString("\n") { it.data() }
    val spRegex = Regex("""searchParams\.(?:set|get|delete)\(\s*['"](pg|page|pagina|paged)['"]""")
    spRegex.find(scripts)?.groupValues?.get(1)?.let { return it }
    val hrefs = document.select("a[href*=?], .xyaoi-pagination-wrap a").joinToString(" ") { it.attrOrNull("href").orEmpty() }
    for (param in supported) {
        if (Regex("""[?&]$param=\d+""").containsMatchIn(hrefs)) return param
    }
    return "pg"
}

/** Extracts up to 2 same-origin external reader script URLs (skipping CDNs, analytics, jquery, Turnstile). */
internal fun extractExternalScriptCandidates(document: Document, baseUrl: String): List<String> {
    val siteHost = baseUrl.toHttpUrlOrNull()?.host ?: return emptyList()
    val keywords = listOf("reader", "vault", "leitor", "token", "chapter", "cap", "xy-", "xyaoi")
    val ignored = listOf("jquery", "wp-includes", "wp-emoji", "gtag", "analytics", "turnstile", "cloudflare", "ads", "recaptcha")
    val results = LinkedHashSet<String>()
    for (script in document.select("script[src]")) {
        val raw = script.attrOrNull("src")?.trim().orEmpty()
        if (raw.isEmpty()) continue
        val resolved = raw.toHttpUrlOrNull()
            ?: (if (raw.startsWith("//")) "https:$raw".toHttpUrlOrNull() else baseUrl.toHttpUrlOrNull()?.resolve(raw))
            ?: continue
        if (!resolved.host.equals(siteHost, ignoreCase = true)) continue
        val lower = resolved.encodedPath.lowercase()
        if (ignored.any { it in lower }) continue
        if (keywords.any { it in lower }) {
            results += resolved.toString()
            if (results.size >= 2) break
        }
    }
    return results.toList()
}

/** Parameters for chained XOR-CBC decoding extracted dynamically from inline scripts. */
internal data class ChainedXorSpec(
    val mul: Int,
    val iv: Int,
    val keyShift: Int = 0,
    val pvXorIndex: Boolean = false,
)

/** Extracts `(multiplier, iv, keyShift, pvXorIndex)` specs from chained XOR-CBC snippets in inline scripts. */
internal fun extractChainedXorSpecs(document: Document): List<ChainedXorSpec> {
    val specs = LinkedHashSet<ChainedXorSpec>()
    val scripts = document.select("script:not([src]):not([type=application/ld+json])").map { it.data() }
    val pairNamed = Regex(
        """(?:var|let|const)\s+[\w$]*mul[\w$]*\s*=\s*(\d+)\s*;\s*(?:var|let|const)\s+[\w$]*iv[\w$]*\s*=\s*(\d+)""",
        RegexOption.IGNORE_CASE,
    )
    val pairInline = Regex(
        """(?:var|let|const)\s+[\w$]+\s*=\s*(\d+)\s*;\s*(?:var|let|const)\s+[\w$]+\s*=\s*(\d+)\s*(?:&\s*255)?\s*;[\s\S]{0,280}?\^\s*pv""",
    )
    val keyShiftRegex = Regex("""charCodeAt\(\s*\(\s*[\w$]+\s*\+\s*(\d+)\s*\)\s*%""")
    val pvXorIdxRegex = Regex("""pv\s*=\s*\(\s*\(\s*[\w$]+\s*\^\s*\(\s*[\w$]+\s*&\s*255\s*\)\s*\)""")
    for (script in scripts) {
        val detectedShift = keyShiftRegex.find(script)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val detectedPvXor = pvXorIdxRegex.containsMatchIn(script)
        pairNamed.findAll(script).forEach { m ->
            val mul = m.groupValues[1].toIntOrNull()
            val iv = m.groupValues[2].toIntOrNull()
            if (mul != null && iv != null) {
                specs += ChainedXorSpec(mul and 0xFF, iv and 0xFF, detectedShift, detectedPvXor)
                specs += ChainedXorSpec(mul and 0xFF, iv and 0xFF, 0, false)
            }
        }
        pairInline.findAll(script).forEach { m ->
            val mul = m.groupValues[1].toIntOrNull()
            val iv = m.groupValues[2].toIntOrNull()
            if (mul != null && iv != null) {
                specs += ChainedXorSpec(mul and 0xFF, iv and 0xFF, detectedShift, detectedPvXor)
                specs += ChainedXorSpec(mul and 0xFF, iv and 0xFF, 0, false)
            }
        }
    }
    // Known historical defaults as fallbacks (2026-12-20 & 2026-12-21)
    specs += ChainedXorSpec(47, 82, keyShift = 5, pvXorIndex = true)
    specs += ChainedXorSpec(50, 135)
    specs += ChainedXorSpec(41, 160)
    return specs.toList()
}

internal fun extractChainedXorParams(document: Document): List<Pair<Int, Int>> = extractChainedXorSpecs(document).map { it.mul to it.iv }.distinct()

// ---------------------------------------------------------------------------
// Library config decoding (v3~, plain XOR-hex, chained XOR-CBC, QuickJS)
// ---------------------------------------------------------------------------

internal fun decodeLibraryConfig(
    document: Document,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): LibraryConfig? {
    val (ajaxAction, ajaxEndpoint) = extractLibraryAjaxTarget(document)
    val attributes = document.getAllElements().flatMap { element ->
        element.attributes().map { it.key to it.value }
    }

    // 1. Legacy v3~ reversed base64 JSON
    attributes.firstNotNullOfOrNull { (_, value) ->
        value.takeIf { it.startsWith("v3~") }?.let { decodeLegacyLibraryConfig(it, ajaxAction, ajaxEndpoint) }
    }?.let { return it }

    val dataAttributes = attributes.filter { (name, value) ->
        name.startsWith("data-", ignoreCase = true) && value.length >= 6
    }
    val encoded = dataAttributes.filter { (_, value) -> isHexString(value) && value.length >= 32 }
    val keys = dataAttributes.map { it.second }.distinct().filter { !isHexString(it) && it.length in 6..128 }

    // 2. Chained XOR-CBC (2026-12-20+ format, parameters extracted dynamically from inline JS)
    val cbcSpecs = extractChainedXorSpecs(document)
    for ((_, value) in encoded) {
        for (key in keys) {
            for (spec in cbcSpecs) {
                val decoded = decodeChainedXorHex(value, key, spec.mul, spec.iv, spec.keyShift, spec.pvXorIndex) ?: continue
                parseLibraryConfigArray(decoded, ajaxAction, ajaxEndpoint)?.let { return it }
            }
        }
    }

    // 3. Plain XOR-hex (2026-12-19 format) with k=17 fast path and 0..255 auto-discovery
    for ((_, value) in encoded) {
        val b0 = value.substring(0, 2).toIntOrNull(16) ?: continue
        val b1 = value.substring(2, 4).toIntOrNull(16) ?: continue
        for (key in keys) {
            val k0 = key[0].code
            val k1 = key[1 % key.length].code
            val candidates = buildList {
                add(17)
                for (k in 0..255) {
                    if (k != 17 && (b0 xor k0) == '['.code && (b1 xor k1 xor (k and 0xFF)) == '"'.code) {
                        add(k)
                    }
                }
            }
            for (k in candidates) {
                val decoded = decodeXorHex(value, key, k) ?: continue
                parseLibraryConfigArray(decoded, ajaxAction, ajaxEndpoint)?.let { return it }
            }
        }
    }

    // 4. QuickJS fallback executing the library page's own inline decoder against a virtual DOM
    decodeLibraryConfigQuickJs(document, ajaxAction, ajaxEndpoint, jsEvaluator)?.let { return it }

    return null
}

private fun parseLibraryConfigArray(
    decoded: String,
    ajaxAction: String,
    ajaxEndpoint: String,
): LibraryConfig? {
    val json = parseJsonOrNull(decoded) as? JsonArray ?: return null
    val primitives = json.mapNotNull { it as? JsonPrimitive }
    if (primitives.size < 10) return null
    val strings = primitives.slice(0..2).takeIf { slice -> slice.all { it.isString } } ?: return null
    val numbers = primitives.slice(3..7).mapNotNull { it.intOrNull }.takeIf { it.size == 5 } ?: return null
    val last = primitives.slice(8..9).takeIf { slice -> slice.all { it.isString } } ?: return null
    if (strings.any { it.content.isBlank() } || last.any { it.content.isBlank() }) return null
    return LibraryConfig(
        tokenName = strings[0].content,
        tokenValue = strings[1].content,
        checksumName = strings[2].content,
        pageFactor = numbers[0],
        searchFactor = numbers[1],
        statusFactor = numbers[2],
        genreFactor = numbers[3],
        checksumBase = numbers[4],
        cookieName = last[0].content,
        cookieValue = last[1].content,
        ajaxAction = ajaxAction,
        ajaxEndpoint = ajaxEndpoint,
    )
}

internal fun extractLibraryAjaxTarget(document: Document): Pair<String, String> {
    var action = LibraryConfig.DEFAULT_LIBRARY_ACTION
    var endpoint = LibraryConfig.DEFAULT_LIBRARY_ENDPOINT
    val splitJoinRegex = Regex("""\[([^\]]+)\]\.join\((['"])([^'"]*)\2\)""")
    val actionLiteralRegex = Regex("""append\(\s*['"]action['"]\s*,\s*(['"])([^'"]+)\1""")
    val ajaxUrlRegex = Regex("""fetch\(\s*(['"])((?:https?://[^'"]+)?/[^'"]*ajax[^'"]*)\1""", RegexOption.IGNORE_CASE)

    for (script in document.select("script:not([src]):not([type=application/ld+json])").map { it.data() }) {
        val (deobf, _) = deobfuscateHexXorStrings(script)
        val joined = splitJoinRegex.replace(deobf) { m ->
            val parts = Regex("""(['"])([^'"]*)\1""").findAll(m.groupValues[1]).map { it.groupValues[2] }.toList()
            if (parts.isNotEmpty()) jsStringLiteral(parts.joinToString(m.groupValues[3])) else m.value
        }
        actionLiteralRegex.find(joined)?.groupValues?.get(2)?.takeIf { it.isNotBlank() }?.let { action = it }
        ajaxUrlRegex.find(joined)?.groupValues?.get(2)?.takeIf { it.isNotBlank() }?.let { raw ->
            endpoint = raw.toHttpUrlOrNull()?.encodedPath ?: raw
        }
    }
    return action to endpoint
}

private fun decodeLegacyLibraryConfig(
    value: String,
    ajaxAction: String,
    ajaxEndpoint: String,
): LibraryConfig? {
    val encoded = value.removePrefix("v3~").reversed()
    val json = encoded.decodeBase64()?.utf8() ?: return null
    val data = parseJsonOrNull(json) as? JsonObject ?: return null
    return LibraryConfig(
        tokenName = data.string("f0") ?: return null,
        tokenValue = data.string("f1") ?: return null,
        checksumName = data.string("f2") ?: return null,
        pageFactor = data.int("n3") ?: return null,
        searchFactor = data.int("n4") ?: return null,
        statusFactor = data.int("n5") ?: return null,
        genreFactor = data.int("n6") ?: return null,
        checksumBase = data.int("n7") ?: return null,
        cookieName = data.string("c8") ?: return null,
        cookieValue = data.string("c9") ?: return null,
        ajaxAction = ajaxAction,
        ajaxEndpoint = ajaxEndpoint,
    )
}

private fun decodeLibraryConfigQuickJs(
    document: Document,
    ajaxAction: String,
    ajaxEndpoint: String,
    jsEvaluator: JsEvaluator,
): LibraryConfig? {
    val script = document.select("script:not([src]):not([type=application/ld+json])")
        .map { it.data() }
        .firstOrNull {
            (it.contains("cardsContainer") || it.contains("xyaoi-cards-container")) &&
                (it.contains("JSON.parse") || it.contains("decHex") || it.contains("TextDecoder"))
        }
        ?: return null
    val harness = buildVirtualDomHarness(document) + """
        var cardsContainer = document.getElementById('xyaoi-cards-container');
        var __captured = [];
        var __origParse = JSON.parse;
        JSON.parse = function(s) {
            var res = __origParse(s);
            if (Array.isArray(res) && res.length >= 10) __captured.push(res);
            return res;
        };
        try {
            $script
        } catch (e) {}
        JSON.stringify(__captured);
    """.trimIndent()
    val raw = jsEvaluator.eval(harness) ?: return null
    val arrays = parseJsonOrNull(raw) as? JsonArray ?: return null
    for (entry in arrays) {
        parseLibraryConfigArray(entry.toString(), ajaxAction, ajaxEndpoint)?.let { return it }
    }
    return null
}

// ---------------------------------------------------------------------------
// Chapter attribute decoding (plain XOR-hex, chained XOR-CBC, QuickJS)
// ---------------------------------------------------------------------------

internal fun decodeChapterHexCandidate(
    hex: String,
    keys: List<String>,
    cbcSpecs: List<ChainedXorSpec>,
): String? {
    if (!isHexString(hex) || hex.length < 4 || keys.isEmpty()) return null
    for (key in keys) {
        // 1. Chained XOR-CBC (2026-12-20 & 2026-12-21+)
        for (spec in cbcSpecs) {
            val decoded = decodeChainedXorHex(hex, key, spec.mul, spec.iv, spec.keyShift, spec.pvXorIndex) ?: continue
            if (looksLikeChapterPayload(decoded)) return decoded
        }
        // 2. Plain XOR-hex (2026-12-19) with k=13 fast path and 0..255 auto-discovery
        val b0 = hex.substring(0, 2).toIntOrNull(16) ?: continue
        val k0 = key[0].code
        decodeXorHex(hex, key, 13)?.takeIf(::looksLikeChapterPayload)?.let { return it }
        val expectedFirst = setOf('['.code, '{'.code, 'h'.code, '/'.code)
        if ((b0 xor k0) in expectedFirst) {
            for (k in 0..255) {
                if (k == 13) continue
                decodeXorHex(hex, key, k)?.takeIf(::looksLikeChapterPayload)?.let { return it }
            }
        }
    }
    return null
}

private fun looksLikeChapterPayload(text: String): Boolean {
    val trimmed = text.trim()
    return trimmed.startsWith("http://", true) ||
        trimmed.startsWith("https://", true) ||
        trimmed.startsWith("/") ||
        trimmed.startsWith("[\"") ||
        trimmed.startsWith("{")
}

internal fun decodeChapterLinksQuickJs(
    document: Document,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): Map<Int, Triple<String?, String?, String?>> {
    val script = document.select("script:not([src]):not([type=application/ld+json])")
        .map { it.data() }
        .firstOrNull {
            it.contains("xyaoi-chapters-wrapper") ||
                (it.contains("querySelectorAll") && it.contains("getAttribute") && (it.contains("setAttribute") || it.contains(".href")))
        }
        ?: return emptyMap()
    val harness = buildVirtualDomHarness(document) + """
        try {
            $script
        } catch (e) {}
        var __out = [];
        for (var i = 0; i < __els.length; i++) {
            var el = __els[i];
            var href = el.href || el.attrs['href'] || '';
            if (el.tag === 'A' && href && href !== '#cap') {
                __out.push({ idx: i, href: href, slug: el._xySlug || '', name: el._xyName || '' });
            } else if (el._xySlug) {
                __out.push({ idx: i, href: '', slug: String(el._xySlug), name: String(el._xyName || '') });
            }
        }
        JSON.stringify(__out);
    """.trimIndent()
    val raw = jsEvaluator.eval(harness) ?: return emptyMap()
    val arr = parseJsonOrNull(raw) as? JsonArray ?: return emptyMap()
    return buildMap {
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val idx = obj.int("idx") ?: continue
            put(
                idx,
                Triple(
                    obj.string("href"),
                    obj.string("slug"),
                    obj.string("name"),
                ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Reader Page Extraction Pipeline (Layers 1a -> 1b -> 2 -> 4)
// ---------------------------------------------------------------------------

/**
 * Runs the static & QuickJS reader layers on [document], recording concise diagnostics for every
 * layer attempted. Layer 3 (hidden WebView runtime) is orchestrated by [PageExtractionPipeline]
 * in `XXXYaoi.kt` because it requires suspending `runWebView`.
 */
internal fun decodeReaderPages(
    document: Document,
    baseUrl: String,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): ReaderExtraction? = decodeReaderPagesWithDiagnostics(document, baseUrl, jsEvaluator).first

internal fun decodeReaderPagesWithDiagnostics(
    document: Document,
    baseUrl: String,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): Pair<ReaderExtraction?, List<String>> {
    val diagnostics = mutableListOf<String>()
    val origin = originOf(baseUrl)
    val scripts = document.select("script:not([src]):not([type=application/ld+json])")
        .map { it.data() }
        .filter { it.isNotBlank() }

    // Layer 1a: Structural vault decoder (zero hardcoded identifiers)
    for (script in scripts) {
        val result = runCatching { decodeVaultReaderStructural(document, script, origin, baseUrl) }
            .onFailure { SafeLog.w("vault-structural: threw ${it.javaClass.simpleName}") }
            .getOrNull()
        if (result != null) {
            return ReaderExtraction(
                urls = result.urls,
                siteKey = result.siteKey,
                headers = result.headers,
                format = "vault-structural",
                gate = result.gate,
                diagnostics = diagnostics + "vault-structural:ok(${result.urls.size})",
            ) to diagnostics
        }
    }
    diagnostics += "vault-structural:miss"

    // Layer 1b: Sandboxed QuickJS vault evaluator (survives new cipher arithmetic / shuffles)
    for (script in scripts) {
        if (!script.contains("getElementById") && !script.contains("getAttribute") && !script.contains("Uint8Array")) continue
        val result = runCatching { decodeVaultReaderQuickJs(document, script, origin, baseUrl, jsEvaluator) }
            .onFailure { SafeLog.w("vault-quickjs: threw ${it.javaClass.simpleName}") }
            .getOrNull()
        if (result != null) {
            return ReaderExtraction(
                urls = result.urls,
                siteKey = result.siteKey,
                headers = result.headers,
                format = "vault-quickjs",
                gate = result.gate,
                diagnostics = diagnostics + "vault-quickjs:ok(${result.urls.size})",
            ) to diagnostics
        }
    }
    diagnostics += "vault-quickjs:miss"

    // Layer 2: Legacy inline QuickJS & reversed base64 lists
    LegacyReader.find(document)?.let { reader ->
        runCatching {
            val urls = reader.pageUrls(origin)
            return ReaderExtraction(
                urls = urls,
                siteKey = reader.siteKey,
                headers = reader.imageHeaders,
                format = "legacy-inline",
                diagnostics = diagnostics + "legacy-inline:ok(${urls.size})",
            ) to diagnostics
        }
    }
    decodeLegacyBase64Lists(document)?.let {
        return ReaderExtraction(
            urls = it.urls,
            format = "legacy-list",
            diagnostics = diagnostics + "legacy-list:ok(${it.urls.size})",
        ) to diagnostics
    }
    diagnostics += "legacy:miss"

    // Layer 4: Broad HTML / inline JSON fallback (strict decoy filtering)
    extractHtmlPageUrls(document).takeIf { it.isNotEmpty() }?.let { urls ->
        return ReaderExtraction(
            urls = urls,
            format = "html-fallback",
            diagnostics = diagnostics + "html-fallback:ok(${urls.size})",
        ) to diagnostics
    }
    diagnostics += "html-fallback:miss"

    return null to diagnostics
}

/**
 * Layer 1a — Structural vault decoder decoupled from variable/attribute names, chunk order,
 * separator, `cap` branch value, CSS z-index token, cipher coefficients (4-int or 5-int+rotate),
 * gate endpoint/fields, cookie name, and custom `X-*` header name.
 */
private fun decodeVaultReaderStructural(
    document: Document,
    rawScript: String,
    origin: String,
    baseUrl: String,
): ReaderExtraction? {
    val (script, decodedStrings) = deobfuscateHexXorStrings(rawScript)
    if (!script.contains("parse") || !script.contains("parseInt")) return null

    // 1. Locate vault hex payload (supporting chunk arrays + shuffled concatenation)
    val payloadHex = extractVaultHexPayload(script) ?: return null

    // 2. Locate cipher specs (4-int legacy or 5-int rotated + IV)
    val cipherSpecs = extractVaultCipherSpecs(script)
    if (cipherSpecs.isEmpty()) return null

    // 3. Build candidate decryption keys from `.join(sep)` expression symbolically
    val keyCandidates = buildVaultKeyCandidates(document, script)
    if (keyCandidates.isEmpty()) return null

    // 4. Decrypt vault JSON object
    var matchedSpec: VaultCipherSpec? = null
    var data: JsonObject? = null
    outer@ for (spec in cipherSpecs) {
        for (key in keyCandidates) {
            val text = decryptVaultWithSpec(payloadHex, key, spec) ?: continue
            val parsed = parseJsonOrNull(text) as? JsonObject ?: continue
            if (parsed.size >= 2) {
                matchedSpec = spec
                data = parsed
                break@outer
            }
        }
    }
    val json = data ?: return null
    val spec = matchedSpec ?: return null

    // 5. Semantic extraction from decrypted JSON + deobfuscated script strings
    val gate = extractDynamicGateConfig(script, decodedStrings)
    val headers = extractDynamicHeaders(script, json)
    val siteKey = extractDynamicSiteKey(script, json)
    val (marker, prefix) = extractMarkerAndPrefix(script, json)

    // 6. Pick the real image array (strictly rejecting decoy arrays like warning_app / http.cat)
    val pageKeyCandidates = extractVaultPageKeyCandidates(script, json, siteKey, headers, marker, prefix)
    val preferredFields = Regex("""\([^,()]*\b\w+\[\s*['"]([^'"]+)['"]\s*\]\s*(?:\|\|\s*\[\])?\s*,\s*true\s*\)""")
        .findAll(script).map { it.groupValues[1] }.toList()
    val arrayFields = json.keys.filter { json[it] is JsonArray }.sortedByDescending { field ->
        val size = (json[field] as JsonArray).size
        (if (field in preferredFields) 10_000 else 0) + size
    }

    for (pageKey in pageKeyCandidates) {
        for (field in arrayFields) {
            val array = json[field] as? JsonArray ?: continue
            val entries = array.mapNotNull { (it as? JsonPrimitive)?.stringContentOrNull() }
            if (entries.isEmpty()) continue
            val decrypted = entries.map { decryptVaultWithSpec(it, pageKey, spec) }
            if (decrypted.any { it == null }) continue
            val nonNull = decrypted.filterNotNull()
            // Reject any array that contains decoy markers or placeholder URLs
            if (nonNull.any { isDecoyOrPlaceholderEntry(it) }) continue
            val urls = nonNull.mapNotNull { value ->
                resolveVaultPage(value, marker, prefix, origin, baseUrl)
            }.distinct()
            if (urls.isNotEmpty() && urls.size >= maxOf(1, entries.size - 1)) {
                return ReaderExtraction(
                    urls = urls,
                    siteKey = siteKey,
                    headers = headers,
                    format = "vault-structural",
                    gate = gate,
                )
            }
        }
    }
    return null
}

private fun isDecoyOrPlaceholderEntry(raw: String): Boolean {
    val lower = raw.lowercase()
    return "warning_app" in lower || "decoy" in lower || "http.cat" in lower || isPlaceholderImage(raw)
}

internal fun decodeReaderPagesFromScript(
    document: Document,
    script: String,
    baseUrl: String,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): ReaderExtraction? {
    val origin = originOf(baseUrl)
    runCatching { decodeVaultReaderStructural(document, script, origin, baseUrl) }.getOrNull()?.let {
        return ReaderExtraction(
            urls = it.urls,
            siteKey = it.siteKey,
            headers = it.headers,
            format = "vault-external",
            gate = it.gate,
            diagnostics = listOf("vault-external-structural:ok(${it.urls.size})"),
        )
    }
    if (script.contains("getElementById") || script.contains("getAttribute") || script.contains("Uint8Array")) {
        runCatching { decodeVaultReaderQuickJs(document, script, origin, baseUrl, jsEvaluator) }.getOrNull()?.let {
            return ReaderExtraction(
                urls = it.urls,
                siteKey = it.siteKey,
                headers = it.headers,
                format = "vault-external-quickjs",
                gate = it.gate,
                diagnostics = listOf("vault-external-quickjs:ok(${it.urls.size})"),
            )
        }
    }
    return null
}

private fun extractVaultHexPayload(script: String): String? {
    // 1. Array of hex chunks: var <name> = ["abcd...", "ef01...", ...];
    val arrayRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*\[([\s\S]*?)\]\s*;""")
    for (match in arrayRegex.findAll(script)) {
        val name = match.groupValues[1]
        val body = match.groupValues[2]
        val chunks = Regex(""""([0-9a-fA-F]+)"""").findAll(body).map { it.groupValues[1] }.toList()
        if (chunks.isEmpty()) continue
        val combinedLen = chunks.sumOf { it.length }
        if (combinedLen < 128 || combinedLen % 2 != 0) continue

        // 1a. Arbitrary index permutation: arr[i0] + arr[i1] + ... + arr[iN]
        val concatRegex = Regex("""${Regex.escape(name)}\[\s*\d+\s*\](?:\s*\+\s*${Regex.escape(name)}\[\s*\d+\s*\])+""")
        val concatMatch = concatRegex.find(script)
        if (concatMatch != null) {
            val indices = Regex("""\[\s*(\d+)\s*\]""").findAll(concatMatch.value).map { it.groupValues[1].toInt() }.toList()
            if (indices.isNotEmpty() && indices.all { it in chunks.indices }) {
                val joined = indices.joinToString("") { chunks[it] }
                if (joined.length >= 128 && joined.length % 2 == 0) return joined
            }
        }

        // 1b. Reversed array join: arr.slice().reverse().join('') or arr.reverse().join('')
        val reverseJoin = Regex("""${Regex.escape(name)}(?:\.slice\(\s*\))?\.reverse\(\s*\)\.join\(\s*(['"])\1\s*\)""")
        if (reverseJoin.containsMatchIn(script)) {
            return chunks.asReversed().joinToString("")
        }

        // 1c. arr[i].concat(arr[j], ...)
        val fnConcat = Regex("""${Regex.escape(name)}\[\s*(\d+)\s*\]\.concat\(([^)]+)\)""").find(script)
        if (fnConcat != null) {
            val first = fnConcat.groupValues[1].toIntOrNull()
            val rest = Regex("""${Regex.escape(name)}\[\s*(\d+)\s*\]""").findAll(fnConcat.groupValues[2])
                .mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            val allIdx = listOfNotNull(first) + rest
            if (allIdx.isNotEmpty() && allIdx.all { it in chunks.indices }) {
                return allIdx.joinToString("") { chunks[it] }
            }
        }

        return chunks.joinToString("")
    }

    // 2. Separate string variables concatenated: var p1 = "hex"; var p2 = "hex"; p1 + p2
    val hexVars = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*['"]([0-9a-fA-F]{16,})['"]""")
        .findAll(script).associate { it.groupValues[1] to it.groupValues[2] }
    if (hexVars.size >= 2) {
        val varConcat = Regex("""\b([\w$]+)(?:\s*\+\s*[\w$]+)+""").findAll(script)
            .map { m -> m.value.split('+').map { it.trim() } }
            .firstOrNull { names -> names.size >= 2 && names.all { it in hexVars } }
        if (varConcat != null) {
            val joined = varConcat.joinToString("") { hexVars[it].orEmpty() }
            if (joined.length >= 128 && joined.length % 2 == 0) return joined
        }
    }

    // 3. Fallback: direct long hex string literal
    return Regex(""""([0-9a-fA-F]{128,})"""").find(script)?.groupValues?.get(1)?.takeIf { it.length % 2 == 0 }
}

private data class VaultCipherSpec(
    val coeffs: IntArray,
    val iv: Int,
    val rotLeft: Int = 0,
    val rotRight: Int = 0,
    val xorPvUpdate: Boolean = false,
    val subOffset: Boolean = false,
)

private fun extractVaultCipherSpecs(script: String): List<VaultCipherSpec> {
    val coeffLists = mutableListOf<IntArray>()
    // Extract any integer array of length 4..8 (supports 4, 5, 6+ coeff ciphers)
    Regex("""\[\s*(\d+(?:\s*,\s*\d+){3,7})\s*\]""").findAll(script).forEach { m ->
        val nums = m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() }
        if (nums.size in 4..8 && nums.all { it in 0..255 }) {
            coeffLists += nums.toIntArray()
        }
    }
    // Fallbacks from known generations
    coeffLists += intArrayOf(7, 37, 6, 9, 39)
    coeffLists += intArrayOf(3, 35, 10, 29)

    // Detect either left rotation `((ks << L) | (ks >>> R))` or right rotation `((ks >>> R) | (ks << L))`
    val rotLeftMatch = Regex("""<<\s*(\d+)\s*\)\s*\|\s*\([^)]*>>>?\s*(\d+)""").find(script)
    val rotRightMatch = Regex(""">>>?\s*(\d+)\s*\)\s*\|\s*\([^)]*<<\s*(\d+)""").find(script)
    val rotLeft = rotLeftMatch?.groupValues?.get(1)?.toIntOrNull()
        ?: rotRightMatch?.groupValues?.get(2)?.toIntOrNull()
        ?: 0
    val rotRight = rotLeftMatch?.groupValues?.get(2)?.toIntOrNull()
        ?: rotRightMatch?.groupValues?.get(1)?.toIntOrNull()
        ?: 0
    val xorPvUpdate = Regex("""pv\s*=\s*\(\s*\([^)]*\^[^)]*\)""").containsMatchIn(script)
    val subOffset = Regex("""-\s*[\w$]+\[\s*5\s*\]""").containsMatchIn(script)

    val ivs = LinkedHashSet<Int>()
    Regex("""(?:var|let|const)\s+[\w$]+\s*=\s*(\d{1,3})\s*;""").findAll(script).forEach { m ->
        val v = m.groupValues[1].toIntOrNull()
        if (v != null && v in 1..255) ivs += v
    }
    ivs += 24
    ivs += 21

    val specs = mutableListOf<VaultCipherSpec>()
    for (coeffs in coeffLists.distinctBy { it.contentToString() }) {
        val isExtended = coeffs.size >= 5
        for (iv in ivs) {
            if (isExtended) {
                specs += VaultCipherSpec(
                    coeffs = coeffs,
                    iv = iv,
                    rotLeft = if (rotLeft > 0) rotLeft else 3,
                    rotRight = if (rotRight > 0) rotRight else 5,
                    xorPvUpdate = true,
                    subOffset = subOffset,
                )
                if (!xorPvUpdate) {
                    specs += VaultCipherSpec(coeffs, iv, rotLeft, rotRight, xorPvUpdate = false, subOffset = subOffset)
                }
                if (coeffs.size >= 6) {
                    specs += VaultCipherSpec(coeffs, iv, rotLeft, rotRight, xorPvUpdate = true, subOffset = !subOffset)
                }
            } else {
                specs += VaultCipherSpec(coeffs, iv, 0, 0, xorPvUpdate = false, subOffset = false)
            }
        }
    }
    return specs
}

private fun decryptVaultWithSpec(hex: String, key: String, spec: VaultCipherSpec): String? {
    if (key.isEmpty() || hex.isEmpty() || hex.length % 2 != 0) return null
    val f = spec.coeffs
    val n = hex.length / 2
    val output = ByteArray(n)
    var pv = spec.iv and 0xFF
    val kl = key.length
    for (i in 0 until n) {
        val c = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        if (f.size >= 5) {
            val baseKs = ((key[((i * f[0]) + f[3]) % kl].code xor ((pv * f[2]) and 0xFF)) + (i * f[1]) + f[4])
            val ks = (
                if (f.size >= 6) {
                    if (spec.subOffset) baseKs - f[5] else baseKs + f[5]
                } else {
                    baseKs
                }
                ) and 0xFF
            val kOut = if (spec.rotLeft > 0 && spec.rotRight > 0) {
                ((ks shl spec.rotLeft) or (ks ushr spec.rotRight)) and 0xFF
            } else {
                ks
            }
            output[i] = ((c xor kOut xor pv) and 0xFF).toByte()
            pv = if (spec.xorPvUpdate) {
                ((c xor ks) + i + f[3]) and 0xFF
            } else {
                (c + i + f[3]) and 0xFF
            }
        } else {
            val ks = (key[((i * f[0]) + f[3]) % kl].code + (i * f[1]) + (pv * f[2])) and 0xFF
            output[i] = ((c xor ks xor pv) and 0xFF).toByte()
            pv = (c + i + f[3]) and 0xFF
        }
    }
    return output.decodeToString()
}

private fun buildVaultKeyCandidates(document: Document, script: String): List<String> {
    val cssMap = parseCssZIndexMap(document)
    val stringVars = mutableMapOf<String, String>()
    val elementVars = mutableMapOf<String, Element?>()
    val tokenOptions = mutableMapOf<String, List<String>>()

    // 1. String literal assignments (including multi-decl `var a = "x", b = "y";`)
    val multiStrDecl = Regex("""([\w$]+)\s*=\s*(['"])([^'"]*)\2""")
    for (m in multiStrDecl.findAll(script)) {
        stringVars.putIfAbsent(m.groupValues[1], m.groupValues[3])
    }

    // 2. DOM element assignments: var el = document.getElementById(idVar + '_ts') or ('literal')
    val elConcatRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*document\.getElementById\(\s*([\w$]+)\s*\+\s*(['"])([^'"]+)\3\s*\)""")
    for (m in elConcatRegex.findAll(script)) {
        val baseId = stringVars[m.groupValues[2]] ?: continue
        elementVars[m.groupValues[1]] = document.getElementById(baseId + m.groupValues[4])
    }
    val elLitRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*document\.getElementById\(\s*(['"])([^'"]+)\2\s*\)""")
    for (m in elLitRegex.findAll(script)) {
        elementVars[m.groupValues[1]] = document.getElementById(m.groupValues[3])
    }

    // 3. Attribute lookups: elVar.getAttribute(attrVar) or elVar.getAttribute('data-...')
    val attrVarRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*([\w$]+)\s*\?\s*\(\s*\2\.getAttribute\(\s*([\w$]+|['"][^'"]+['"])\s*\)""")
    for (m in attrVarRegex.findAll(script)) {
        val varName = m.groupValues[1]
        val el = elementVars[m.groupValues[2]]
        val attrArg = m.groupValues[3]
        val attrName = stringLiteralOrNull(attrArg) ?: stringVars[attrArg]
        val value = if (el != null && attrName != null) el.attrOrNull(attrName).orEmpty() else ""
        tokenOptions[varName] = listOf(value)
    }

    // 4. CSS getComputedStyle(elVar).zIndex & getPropertyValue('--*') tokens
    val zIndexRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*[^;]*getComputedStyle\(\s*([\w$]+)\s*\)\.zIndex""")
    for (m in zIndexRegex.findAll(script)) {
        val el = elementVars[m.groupValues[2]]
        val z = el?.computedZIndex(cssMap) ?: "0"
        tokenOptions[m.groupValues[1]] = listOf(z)
    }
    val cssPropRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*[^;]*getComputedStyle\(\s*([\w$]+)\s*\)\.getPropertyValue\(\s*['"](--[\w-]+)['"]\s*\)""")
    for (m in cssPropRegex.findAll(script)) {
        val el = elementVars[m.groupValues[2]]
        val propVal = el?.computedCustomProps(cssMap)?.get(m.groupValues[3]).orEmpty()
        if (propVal.isNotEmpty()) tokenOptions[m.groupValues[1]] = listOf(propVal)
    }

    // 5. Ternary capability tokens: var cap = (...) ? '9' : '0'
    val capRegex = Regex("""(?:var|let|const)\s+([\w$]+)\s*=\s*[^;]*\?\s*(['"])([^'"]{1,8})\2\s*:\s*(['"])([^'"]{1,8})\4""")
    for (m in capRegex.findAll(script)) {
        val a = m.groupValues[3]
        val b = m.groupValues[5]
        tokenOptions[m.groupValues[1]] = listOf(a, b, "9", "7", "0").distinct()
    }

    // 6. Seed direct string variables as fallback tokens
    for ((k, v) in stringVars) {
        tokenOptions.putIfAbsent(k, listOf(v))
    }

    // 7. Find all `[tok1, tok2, ...].join(sep)` expressions (skipping obvious string-split helpers)
    val joinRegex = Regex("""\[([a-zA-Z0-9_$,\s'"]+)\]\s*\.join\(\s*(['"])([^'"]{1,4})\2\s*\)""")
    val keys = LinkedHashSet<String>()
    for (m in joinRegex.findAll(script)) {
        val sep = m.groupValues[3]
        val rawTokens = m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (rawTokens.size < 3) continue
        val resolvedLists = rawTokens.map { tok ->
            stringLiteralOrNull(tok)?.let { listOf(it) } ?: tokenOptions[tok] ?: return@map null
        }
        if (resolvedLists.any { it == null }) continue
        // Safe cartesian expansion capped at 32 candidates
        var acc = listOf("")
        for (opts in resolvedLists.filterNotNull()) {
            val next = mutableListOf<String>()
            for (prefix in acc) {
                for (opt in opts) {
                    next += if (prefix.isEmpty()) opt else "$prefix$sep$opt"
                    if (next.size >= 32) break
                }
                if (next.size >= 32) break
            }
            acc = next
        }
        keys.addAll(acc.filter { it.length >= 6 })
    }
    return keys.toList()
}

private fun extractDynamicGateConfig(script: String, decodedStrings: List<String>): GateConfig {
    val endpoint = Regex("""fetch\(\s*(['"])(/[^'"]+)\1\s*,\s*\{[^\}]*method\s*:\s*['"]POST['"]""", RegexOption.IGNORE_CASE)
        .findAll(script)
        .map { it.groupValues[2] }
        .firstOrNull { !it.endsWith(".php", true) }
        ?: decodedStrings.firstOrNull { it.startsWith("/") && it.contains("gate", true) }
        ?: GateConfig.DEFAULT_ENDPOINT

    val jsonStringifyObjs = Regex("""JSON\.stringify\(\s*\{\s*([\w$]+)\s*:\s*([^\},]+)""")
        .findAll(script)
        .map { it.groupValues[1].trim() to it.groupValues[2].trim() }
        .toList()
    val fallbackField = jsonStringifyObjs.firstOrNull { (_, v) -> v == "1" || v == "true" }?.first
        ?: GateConfig.DEFAULT_FALLBACK_FIELD
    val tokenField = jsonStringifyObjs.firstOrNull { (_, v) -> v != "1" && v != "true" && v != "0" && v != "false" }?.first
        ?: GateConfig.DEFAULT_TOKEN_FIELD

    val sessionCookie = decodedStrings.firstOrNull { it.startsWith("xy_") && "exp" in it.lowercase() }
        ?: decodedStrings.firstOrNull { it.endsWith("_exp") }
        ?: GateConfig.DEFAULT_SESSION_COOKIE

    return GateConfig(
        endpoint = endpoint,
        tokenField = tokenField,
        fallbackField = fallbackField,
        sessionCookie = sessionCookie,
    )
}

private fun extractDynamicHeaders(script: String, data: JsonObject): Map<String, String> {
    val headers = LinkedHashMap<String, String>()
    // 1. Direct script pattern: obj[dat["k1"]] = dat["k2"]
    val headerAssign = Regex("""\b[\w$]+\[\s*[\w$]+\[\s*(['"])([^'"]+)\1\s*\]\s*\]\s*=\s*[\w$]+\[\s*(['"])([^'"]+)\3\s*\]""")
    for (m in headerAssign.findAll(script)) {
        val name = data.string(m.groupValues[2])
        val value = data.string(m.groupValues[4])
        if (isValidCustomHeader(name, value)) headers[name!!] = value!!
    }
    if (headers.isNotEmpty()) return headers

    // 2. Semantic fallback: find any JSON string matching `^X-[A-Za-z0-9-]+$` paired with adjacent value
    val entries = data.entries.mapNotNull { (k, v) ->
        (v as? JsonPrimitive)?.stringContentOrNull()?.let { k to it }
    }
    val idx = entries.indexOfFirst { (_, v) ->
        CUSTOM_HEADER_NAME.matches(v) && !v.equals("X-Requested-With", ignoreCase = true)
    }
    if (idx >= 0 && idx + 1 < entries.size) {
        val name = entries[idx].second
        val value = entries[idx + 1].second
        if (isValidCustomHeader(name, value)) headers[name] = value
    }
    return headers
}

private fun isValidCustomHeader(name: String?, value: String?): Boolean = !name.isNullOrBlank() &&
    !value.isNullOrBlank() &&
    '\n' !in name && '\r' !in name && '\n' !in value && '\r' !in value &&
    !name.equals("X-Requested-With", ignoreCase = true)

private fun extractDynamicSiteKey(script: String, data: JsonObject): String {
    val fromScript = Regex("""sitekey\s*:\s*[\w$]+\[\s*(['"])([^'"]+)\1\s*\]""", RegexOption.IGNORE_CASE)
        .find(script)?.let { data.string(it.groupValues[2]) }
    if (!fromScript.isNullOrBlank()) return fromScript
    return data.values.filterIsInstance<JsonPrimitive>()
        .mapNotNull { it.stringContentOrNull() }
        .firstOrNull { TURNSTILE_SITEKEY.matches(it) }
        .orEmpty()
}

private fun extractMarkerAndPrefix(script: String, data: JsonObject): Pair<String, String> {
    val markerFallback = Regex("""[\w$]+\[\s*(['"])([^'"]+)\1\s*\]\s*\|\|\s*'(@[^']*)'""")
        .find(script)?.let { data.string(it.groupValues[2]) to it.groupValues[3] }
    val allStrings = data.values.filterIsInstance<JsonPrimitive>().mapNotNull { it.stringContentOrNull() }

    val marker = markerFallback?.first
        ?: allStrings.firstOrNull { it.length in 1..3 && it.startsWith("@") }
        ?: markerFallback?.second
        ?: "@"
    val prefix = allStrings.firstOrNull { it.startsWith("/wp-content/") || it.startsWith(IMAGE_PATH, true) }
        ?: allStrings.firstOrNull { it.startsWith("/") && "data" in it.lowercase() }
        ?: ""
    return marker to prefix
}

private fun extractVaultPageKeyCandidates(
    script: String,
    data: JsonObject,
    siteKey: String,
    headers: Map<String, String>,
    marker: String,
    prefix: String,
): List<String> {
    val candidates = LinkedHashSet<String>()
    // Field read directly right after JSON.parse(...)
    Regex("""JSON\.parse\([\s\S]{0,120}?;\s*(?:var|let|const)\s+[\w$]+\s*=\s*[\w$]+\[\s*['"]([^'"]+)['"]\s*\]""")
        .find(script)?.groupValues?.get(1)?.let { data.string(it) }?.let { candidates += it }
    // All remaining plausible key strings in the JSON object
    val excluded = buildSet {
        add(siteKey)
        add(marker)
        add(prefix)
        addAll(headers.keys)
        addAll(headers.values)
    }
    data.values.filterIsInstance<JsonPrimitive>()
        .mapNotNull { it.stringContentOrNull() }
        .filter { it !in excluded && !it.startsWith("http", true) && !it.startsWith("/") && it.length in 8..128 }
        .forEach { candidates += it }
    return candidates.toList()
}

// ---------------------------------------------------------------------------
// Layer 1b — Sandboxed QuickJS Vault Evaluator
// ---------------------------------------------------------------------------

internal fun buildVaultQuickJsHarness(
    document: Document,
    rawScript: String,
    origin: String,
    baseUrl: String,
): String {
    val base = origin.ifBlank { baseUrl.trimEnd('/') }
    return buildVirtualDomHarness(document, base) + """
        var __parsed = [];
        var __fetches = [];
        var __siteKey = '';
        var __imgSrcs = [];
        var __errs = [];
        var __q = [];
        var __timers = {};
        var __tid = 1;
        var __intCount = 0;
        function __Thenable(executor) {
            this._v = undefined;
            this._cbs = [];
            this._settled = false;
            var self = this;
            var resFn = function(v) {
                if (self._settled) return;
                self._settled = true;
                self._v = v;
                var cbs = self._cbs.splice(0);
                for (var i = 0; i < cbs.length; i++) cbs[i](v);
            };
            try { executor(resFn); } catch (e) {}
        }
        __Thenable.prototype.then = function(fn) {
            var self = this;
            if (typeof fn !== 'function') return self;
            return new __Thenable(function(resolve) {
                var run = function(v) {
                    __q.push(function() {
                        try {
                            var r = fn(v);
                            if (r && typeof r.then === 'function') {
                                r.then(resolve);
                            } else {
                                resolve(r);
                            }
                        } catch (e) { resolve(undefined); }
                    });
                };
                if (self._settled) run(self._v);
                else self._cbs.push(run);
            });
        };
        __Thenable.prototype.catch = function() { return this; };
        function __resolved(v) { return new __Thenable(function(res) { res(v); }); }
        function setInterval(fn) {
            var id = __tid++;
            if (__intCount < 12 && typeof fn === 'function') {
                __intCount++;
                __timers[id] = true;
                __q.push(function() { if (__timers[id]) fn(); });
            }
            return id;
        }
        function clearInterval(id) { delete __timers[id]; }
        window.setInterval = setInterval;
        window.clearInterval = clearInterval;
        var __origParse = JSON.parse;
        JSON.parse = function(s) {
            var res = __origParse(s);
            if (res && typeof res === 'object' && !Array.isArray(res)) __parsed.push(res);
            return res;
        };
        window.JSON = JSON;
        window.turnstile = {
            render: function(el, opts) {
                if (opts && opts.sitekey) __siteKey = String(opts.sitekey);
                if (opts && typeof opts.callback === 'function') {
                    __q.push(function() { try { opts.callback('__PROBE_TS__'); } catch (e) {} });
                }
                return 'w1';
            },
            reset: function() {},
            remove: function() {}
        };
        function fetch(url, opts) {
            var u = String(url || '');
            var m = (opts && opts.method) ? String(opts.method).toUpperCase() : 'GET';
            var h = (opts && opts.headers) ? opts.headers : {};
            var b = (opts && opts.body && typeof opts.body === 'string') ? opts.body : '';
            __fetches.push({ url: u, method: m, headers: h, body: b });
            if (m === 'POST') {
                var expNow = Math.floor(Date.now() / 1000) + 3600;
                return __resolved({
                    ok: true,
                    status: 200,
                    headers: { get: function() { return ''; } },
                    json: function() { return __resolved({ ok: true, exp: expNow }); },
                    text: function() { return __resolved('{"ok":true,"exp":' + expNow + '}'); }
                });
            }
            if (/\.(css|js|txt)(\?|$)/i.test(u)) {
                var pad = '/* ' + new Array(120).join('x') + ' */';
                return __resolved({
                    ok: true,
                    status: 200,
                    headers: { get: function() { return 'text/css'; } },
                    text: function() { return __resolved(pad); }
                });
            }
            return __resolved({
                ok: true,
                status: 200,
                headers: { get: function() { return 'image/png'; } },
                blob: function() { return __resolved({ size: 4096, type: 'image/png' }); }
            });
        }
        window.fetch = fetch;
        window.URL = URL;
        var __origCreate = document.createElement;
        document.createElement = function(tag) {
            var el = __origCreate.call(document, tag);
            if (String(tag).toLowerCase() === 'img') {
                Object.defineProperty(el, 'src', {
                    get: function() { return this._src || ''; },
                    set: function(v) { this._src = String(v); __imgSrcs.push(String(v)); }
                });
            }
            return el;
        };
        try {
            $rawScript
        } catch (e) {
            __errs.push(String(e).slice(0, 120));
        }
        var __steps = 0;
        while (__q.length > 0 && __steps++ < 8000) {
            try { __q.shift()(); } catch (e) { __errs.push(String(e).slice(0, 120)); }
        }
        JSON.stringify({
            parsed: __parsed,
            fetches: __fetches,
            siteKey: __siteKey,
            imgSrcs: __imgSrcs,
            errs: __errs
        });
    """.trimIndent()
}

internal fun decodeVaultReaderQuickJs(
    document: Document,
    rawScript: String,
    origin: String,
    baseUrl: String,
    jsEvaluator: JsEvaluator,
): ReaderExtraction? {
    val (_, decodedStrings) = deobfuscateHexXorStrings(rawScript)
    val harness = buildVaultQuickJsHarness(document, rawScript, origin, baseUrl)

    val raw = jsEvaluator.eval(harness)
    if (raw == null) {
        if (rawScript.length > 3000) {
            SafeLog.w("vault-quickjs: miss (rawNull=true, scriptLen=${rawScript.length})")
        }
        return null
    }
    val result = parseJsonOrNull(raw) as? JsonObject
    if (result == null) {
        if (rawScript.length > 3000) {
            SafeLog.w("vault-quickjs: miss (rawNull=false, invalidJson=true, rawLen=${raw.length})")
        }
        return null
    }

    // Extract captured URLs (from img.src or fetch GETs)
    val urls = LinkedHashSet<String>()
    val headers = LinkedHashMap<String, String>()
    var gateEndpoint = GateConfig.DEFAULT_ENDPOINT
    var tokenField = GateConfig.DEFAULT_TOKEN_FIELD
    var fallbackField = GateConfig.DEFAULT_FALLBACK_FIELD

    (result["fetches"] as? JsonArray)?.forEach { entry ->
        val obj = entry as? JsonObject ?: return@forEach
        val url = obj.string("url").orEmpty()
        val method = obj.string("method") ?: "GET"
        val body = obj.string("body").orEmpty()
        if (method == "POST" && body.contains("{")) {
            val bodyJson = parseJsonOrNull(body) as? JsonObject
            if (bodyJson != null) {
                if (url.startsWith("/") || originOf(url) == origin) {
                    val path = url.toHttpUrlOrNull()?.encodedPath ?: url
                    if (!path.endsWith(".php", true)) gateEndpoint = path
                }
                for ((k, v) in bodyJson) {
                    val prim = v as? JsonPrimitive ?: continue
                    if (prim.stringContentOrNull() == "__PROBE_TS__") {
                        tokenField = k
                    } else if (prim.intOrNull == 1) {
                        fallbackField = k
                    }
                }
            }
        } else {
            normalizePageUrl(url, baseUrl)?.let { urls += it }
            (obj["headers"] as? JsonObject)?.forEach { (hn, hv) ->
                val valStr = (hv as? JsonPrimitive)?.stringContentOrNull()
                if (isValidCustomHeader(hn, valStr)) headers[hn] = valStr!!
            }
        }
    }
    (result["imgSrcs"] as? JsonArray)?.forEach { entry ->
        (entry as? JsonPrimitive)?.stringContentOrNull()?.let { normalizePageUrl(it, baseUrl) }?.let { urls += it }
    }

    var siteKey = result.string("siteKey").orEmpty()
    // Also check captured JSON objects for decrypted pages + headers + siteKey
    (result["parsed"] as? JsonArray)?.forEach { entry ->
        val obj = entry as? JsonObject ?: return@forEach
        if (siteKey.isEmpty()) siteKey = extractDynamicSiteKey(rawScript, obj)
        if (headers.isEmpty()) headers.putAll(extractDynamicHeaders(rawScript, obj))
        if (urls.isEmpty()) {
            val (marker, prefix) = extractMarkerAndPrefix(rawScript, obj)
            obj.values.filterIsInstance<JsonArray>().forEach { arr ->
                val items = arr.mapNotNull { (it as? JsonPrimitive)?.stringContentOrNull() }
                if (items.isNotEmpty() && items.none { isDecoyOrPlaceholderEntry(it) }) {
                    items.mapNotNull { resolveVaultPage(it, marker, prefix, origin, baseUrl) }.forEach { urls += it }
                }
            }
        }
    }

    if (urls.isEmpty()) {
        if (rawScript.length > 3000) {
            val parsedCount = (result["parsed"] as? JsonArray)?.size ?: 0
            val fetchesCount = (result["fetches"] as? JsonArray)?.size ?: 0
            val errs = (result["errs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.stringContentOrNull() }.orEmpty()
            SafeLog.w("vault-quickjs: miss (rawNull=false, parsed=$parsedCount, fetches=$fetchesCount, errs=${errs.take(2)})")
        }
        return null
    }
    val sessionCookie = decodedStrings.firstOrNull { it.startsWith("xy_") && "exp" in it.lowercase() }
        ?: GateConfig.DEFAULT_SESSION_COOKIE
    return ReaderExtraction(
        urls = urls.toList(),
        siteKey = siteKey,
        headers = headers,
        format = "vault-quickjs",
        gate = GateConfig(
            endpoint = gateEndpoint,
            tokenField = tokenField,
            fallbackField = fallbackField,
            sessionCookie = sessionCookie,
        ),
    )
}

/** Builds a minimal pure-JS DOM harness populated from Jsoup's [document] for QuickJS sandboxing. */
private fun buildVirtualDomHarness(document: Document, origin: String = "https://3xyaoi.com"): String {
    val cssMap = parseCssZIndexMap(document)
    val elementsJson = buildString {
        append('[')
        var first = true
        for (el in document.getAllElements()) {
            val tag = el.tagName()
            if (tag == "#root" || tag == "html" || tag == "script" || tag == "style") continue
            val hasId = el.id().isNotBlank()
            val hasDataAttr = el.attributes().any { it.key.startsWith("data-", ignoreCase = true) }
            val clsLower = el.className().lowercase()
            val relevantClass = "xyaoi" in clsLower || "reading" in clsLower || "chapter" in clsLower ||
                "filter" in clsLower || "page-break" in clsLower || "vault" in clsLower
            val inChapterWrapper = (tag == "a" || tag == "li") && el.parents().any { it.hasClass("xyaoi-chapters-wrapper") }
            if (!hasId && !hasDataAttr && !relevantClass && !inChapterWrapper) continue
            if (!first) append(',')
            first = false
            append("{\"tag\":")
            append(jsStringLiteral(tag.uppercase()))
            append(",\"id\":")
            append(jsStringLiteral(el.id()))
            append(",\"cls\":")
            append(jsStringLiteral(el.className()))
            append(",\"z\":")
            append(jsStringLiteral(el.computedZIndex(cssMap)))
            append(",\"props\":{")
            var pf = true
            for ((pk, pv) in el.computedCustomProps(cssMap)) {
                if (!pf) append(',')
                pf = false
                append(jsStringLiteral(pk))
                append(':')
                append(jsStringLiteral(pv))
            }
            append("},\"attrs\":{")
            var af = true
            for (attr in el.attributes()) {
                val ak = attr.key
                val av = attr.value
                if ((ak.equals("src", ignoreCase = true) || ak.equals("href", ignoreCase = true)) &&
                    av.startsWith("data:", ignoreCase = true) && av.length > 4096
                ) {
                    continue
                }
                if (!af) append(',')
                af = false
                append(jsStringLiteral(ak))
                append(':')
                append(jsStringLiteral(av))
            }
            append("}}")
        }
        append(']')
    }
    val parsedOrigin = origin.toHttpUrlOrNull()
    val host = parsedOrigin?.host ?: "3xyaoi.com"
    return """
        var __elsData = $elementsJson;
        function __mkEl(d) {
            return {
                tagName: d.tag,
                tag: d.tag,
                id: d.id,
                className: d.cls,
                attrs: Object.assign({}, d.attrs),
                _z: d.z,
                _props: d.props || {},
                style: { cssText: '' },
                innerHTML: '',
                textContent: '',
                parentNode: { removeChild: function() {} },
                get href() { return Object.prototype.hasOwnProperty.call(this.attrs, 'href') ? this.attrs['href'] : ''; },
                set href(v) { this.attrs['href'] = String(v); },
                getAttribute: function(n) { return Object.prototype.hasOwnProperty.call(this.attrs, n) ? this.attrs[n] : null; },
                setAttribute: function(n, v) { this.attrs[n] = String(v); },
                removeAttribute: function(n) { delete this.attrs[n]; },
                addEventListener: function() {},
                removeEventListener: function() {},
                remove: function() {},
                getBoundingClientRect: function() { return { top: 0, bottom: 100, left: 0, right: 100, width: 100, height: 100 }; },
                appendChild: function(c) { return c; },
                querySelector: function() { return null; },
                querySelectorAll: function() { return []; },
                attachShadow: function() { return { appendChild: function() {} }; }
            };
        }
        var __els = __elsData.map(__mkEl);
        var __matchesSel = function(el, sel) {
            var s = String(sel || '').trim();
            if (!s) return false;
            var idM = s.match(/#([a-zA-Z0-9_-]+)/);
            if (idM && el.id !== idM[1]) return false;
            var sNoId = s.replace(/#[a-zA-Z0-9_-]+/g, '');
            var attrM = sNoId.match(/\[([a-zA-Z0-9_-]+)(?:=['"]?([^'"\]]+)['"]?)?\]/);
            if (attrM) {
                if (!Object.prototype.hasOwnProperty.call(el.attrs, attrM[1])) return false;
                if (attrM[2] !== undefined && el.attrs[attrM[1]] !== attrM[2]) return false;
            }
            var sNoAttr = sNoId.replace(/\[[^\]]+\]/g, '');
            var clsList = sNoAttr.match(/\.[a-zA-Z0-9_-]+/g) || [];
            for (var ci = 0; ci < clsList.length; ci++) {
                var cName = clsList[ci].slice(1);
                if ((' ' + el.className + ' ').indexOf(' ' + cName + ' ') === -1) return false;
            }
            var tagM = sNoAttr.match(/^([a-zA-Z][a-zA-Z0-9_-]*)/);
            if (tagM && el.tagName !== tagM[1].toUpperCase()) return false;
            return true;
        };
        var __b64chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
        function atob(str) {
            str = String(str || '').replace(/=+$/, '');
            var out = '', bc = 0, bs = 0, ch, i = 0;
            while ((ch = str.charAt(i++))) {
                var idx = __b64chars.indexOf(ch);
                if (idx === -1) continue;
                bs = bc % 4 ? bs * 64 + idx : idx;
                if (bc++ % 4) out += String.fromCharCode(255 & (bs >> ((-2 * bc) & 6)));
            }
            return out;
        }
        function btoa(str) {
            str = String(str || '');
            var out = '', i = 0;
            while (i < str.length) {
                var a = str.charCodeAt(i++), b = str.charCodeAt(i++), c = str.charCodeAt(i++);
                var e1 = a >> 2, e2 = ((a & 3) << 4) | (isNaN(b) ? 0 : b >> 4);
                var e3 = isNaN(b) ? 64 : (((b & 15) << 2) | (isNaN(c) ? 0 : c >> 6));
                var e4 = isNaN(c) ? 64 : (c & 63);
                out += __b64chars.charAt(e1) + __b64chars.charAt(e2) + __b64chars.charAt(e3) + __b64chars.charAt(e4);
            }
            return out;
        }
        function TextEncoder() {}
        TextEncoder.prototype.encode = function(s) {
            var utf8 = unescape(encodeURIComponent(String(s || '')));
            var arr = new Uint8Array(utf8.length);
            for (var i = 0; i < utf8.length; i++) arr[i] = utf8.charCodeAt(i);
            return arr;
        };
        function URL(u, base) {
            var full = String(u || '');
            if (base && !/^https?:\/\//i.test(full)) {
                full = String(base).replace(/\/+$/, '') + (full.charAt(0) === '/' ? '' : '/') + full;
            }
            this.href = full;
            var m = full.match(/^(https?:)\/\/([^/?#]+)([^?#]*)(\?[^#]*)?(#.*)?$/i);
            this.protocol = m ? m[1] : 'https:';
            this.host = m ? m[2] : '';
            this.origin = m ? (m[1] + '//' + m[2]) : '';
            this.pathname = m ? (m[3] || '/') : '/';
            this.search = m ? (m[4] || '') : '';
            this.hash = m ? (m[5] || '') : '';
        }
        URL.createObjectURL = function() { return 'blob:stub'; };
        URL.revokeObjectURL = function() {};
        function XMLHttpRequest() { this._hdrs = {}; }
        XMLHttpRequest.prototype.open = function(m, u) { this._m = m; this._u = u; };
        XMLHttpRequest.prototype.setRequestHeader = function(k, v) { this._hdrs[k] = v; };
        XMLHttpRequest.prototype.send = function(body) {
            if (typeof __fetches !== 'undefined') {
                __fetches.push({ url: String(this._u || ''), method: String(this._m || 'GET').toUpperCase(), headers: this._hdrs, body: body ? String(body) : '' });
            }
        };
        function FormData() { this._d = []; }
        FormData.prototype.append = function(k, v) { this._d.push([k, v]); };
        function Blob(parts, opts) { this.size = 4096; this.type = (opts && opts.type) || 'image/png'; }
        function HTMLCanvasElement() {}
        function HTMLElement() {}
        function Node() {}
        function Document() {}
        function Window() {}
        function Image() {}
        function MutationObserver() { this.observe = function() {}; this.disconnect = function() {}; }
        function IntersectionObserver(cb) { this.observe = function() {}; this.disconnect = function() {}; this._cb = cb; }
        function requestAnimationFrame(cb) { try { if (typeof cb === 'function') cb(Date.now()); } catch (e) {} return 1; }
        var performance = { now: function() { return Date.now(); } };
        function addEventListener(ev, fn) {
            if ((ev === 'DOMContentLoaded' || ev === 'load') && typeof fn === 'function') {
                try { fn(); } catch (e) {}
            }
        }
        function removeEventListener() {}
        function dispatchEvent() { return true; }
        var window = this;
        window.HTMLCanvasElement = HTMLCanvasElement;
        window.HTMLElement = HTMLElement;
        window.Node = Node;
        window.Document = Document;
        window.Window = Window;
        window.Image = Image;
        window.MutationObserver = MutationObserver;
        window.IntersectionObserver = IntersectionObserver;
        window.requestAnimationFrame = requestAnimationFrame;
        window.performance = performance;
        window.addEventListener = addEventListener;
        window.removeEventListener = removeEventListener;
        window.dispatchEvent = dispatchEvent;
        window.FormData = FormData;
        window.Blob = Blob;
        window.TextDecoder = TextDecoder;
        window.TextEncoder = TextEncoder;
        window.Uint8Array = Uint8Array;
        window.URL = URL;
        window.JSON = JSON;
        var navigator = { webdriver: false, userAgent: 'Mozilla/5.0' };
        var location = { origin: ${jsStringLiteral(origin)}, href: ${jsStringLiteral("$origin/")}, host: ${jsStringLiteral(host)}, pathname: '/', search: '' };
        var __store = {};
        var localStorage = { getItem: function(k) { return __store[k] || null; }, setItem: function(k, v) { __store[k] = String(v); }, removeItem: function(k) { delete __store[k]; } };
        var sessionStorage = { getItem: function(k) { return __store['s_' + k] || null; }, setItem: function(k, v) { __store['s_' + k] = String(v); }, removeItem: function(k) { delete __store['s_' + k]; } };
        function Element() {}
        Element.prototype.attachShadow = function() { return { appendChild: function() {} }; };
        function TextDecoder(enc) { this._enc = String(enc || 'utf-8').toLowerCase(); }
        TextDecoder.prototype.decode = function(u) {
            var s = '';
            for (var i = 0; i < u.length; i++) s += String.fromCharCode(u[i]);
            if (this._enc.indexOf('latin') !== -1 || this._enc.indexOf('8859') !== -1) return s;
            try { return decodeURIComponent(escape(s)); } catch (e) { return s; }
        };
        function setTimeout() { return 0; }
        function clearTimeout() {}
        var document = {
            readyState: 'complete',
            visibilityState: 'visible',
            getElementById: function(id) {
                for (var i = 0; i < __els.length; i++) if (__els[i].id === id) return __els[i];
                return null;
            },
            querySelector: function(sel) {
                for (var i = 0; i < __els.length; i++) if (__matchesSel(__els[i], sel)) return __els[i];
                return null;
            },
            querySelectorAll: function(sel) {
                var r = [];
                for (var i = 0; i < __els.length; i++) if (__matchesSel(__els[i], sel)) r.push(__els[i]);
                return r;
            },
            createElement: function(tag) { return __mkEl({ tag: String(tag).toUpperCase(), id: '', cls: '', z: '0', attrs: {} }); },
            addEventListener: function(ev, fn) {
                if ((ev === 'DOMContentLoaded' || ev === 'load') && typeof fn === 'function') {
                    try { fn(); } catch (e) {}
                }
            },
            removeEventListener: function() {}
        };
        window.document = document;
        window.location = location;
        window.navigator = navigator;
        window.getComputedStyle = function(el) {
            return {
                zIndex: (el && el._z) ? String(el._z) : '0',
                getPropertyValue: function(p) { return (el && el._props && el._props[p]) ? String(el._props[p]) : ''; }
            };
        };
        window.innerWidth = 412;
        window.innerHeight = 915;
        window.__xy_rt_ok = 1;
    """.trimIndent() + "\n"
}

private fun stringLiteralOrNull(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.length >= 2 && trimmed.first() == '\'' && trimmed.last() == '\'') {
        return trimmed.substring(1, trimmed.length - 1)
    }
    if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
        return trimmed.substring(1, trimmed.length - 1)
    }
    return null
}

private fun resolveVaultPage(value: String, marker: String, prefix: String, origin: String, baseUrl: String): String? {
    val raw = if (marker.isNotEmpty() && value.startsWith(marker)) {
        val rest = value.removePrefix(marker)
        when {
            prefix.startsWith("http://", true) || prefix.startsWith("https://", true) -> prefix + rest
            prefix.startsWith("/") -> origin + prefix + rest
            prefix.isNotEmpty() -> baseUrl.trimEnd('/') + "/" + prefix + rest
            else -> origin + "/" + rest
        }
    } else {
        value
    }
    return normalizePageUrl(raw, baseUrl)
}

// ---------------------------------------------------------------------------
// Layer 2 — Legacy decoders (reversed base64 lists & inline QuickJS)
// ---------------------------------------------------------------------------

private fun decodeLegacyBase64Lists(document: Document): ReaderExtraction? {
    val scripts = document.select("script[type=text/plain], script[type=text/template]")
    for (script in scripts) {
        val list = script.data().trim()
        if (list.isEmpty()) continue
        val json = list.reversed().decodeBase64()?.string(Charsets.ISO_8859_1) ?: continue
        val data = parseJsonOrNull(json) as? JsonObject ?: continue
        val (strings, numbers) = data.values.filterIsInstance<JsonPrimitive>().partition { it.isString }
        val keys = strings.map { it.content }.filter { it.isNotEmpty() }
        val counts = numbers.mapNotNull { it.intOrNull }
        val arrays = data.values.filterIsInstance<JsonArray>().mapNotNull { array ->
            array.map { entry ->
                (entry as? JsonPrimitive)?.contentOrNull?.decodeBase64()?.toByteArray()?.reversedArray()
                    ?: return@mapNotNull null
            }
        }
        for (entries in arrays) {
            if (entries.isEmpty() || entries.any { it.size < SCHEME.length }) continue
            for (key in keys) {
                for (period in 1..MAX_PERIOD) {
                    for (shift in 0..255) {
                        val mask = ((entries[0][0].toInt() + shift) and 0xFF) xor key[0].code xor SCHEME[0].code
                        if (entries.any { decodeLegacyListEntry(it, SCHEME.length, key, period, shift, mask) != SCHEME }) continue
                        val urls = entries.map { decodeLegacyListEntry(it, it.size, key, period, shift, mask) }
                        val normalized = urls.map { normalizePageUrl(it) }
                        for (count in counts) {
                            if (count !in 0..urls.size) continue
                            val (shown, pages) = urls.take(count) to urls.drop(count)
                            if (pages.isNotEmpty() && pages.all { IMAGE_PATH in it } && shown.none { IMAGE_PATH in it }) {
                                val valid = normalized.drop(count).filterNotNull().distinct()
                                if (valid.isNotEmpty()) return ReaderExtraction(urls = valid, format = "legacy-list")
                            }
                        }
                    }
                }
            }
        }
    }
    return null
}

private fun decodeLegacyListEntry(bytes: ByteArray, length: Int, key: String, period: Int, shift: Int, mask: Int): String = ByteArray(length) { i ->
    (((bytes[i].toInt() + shift + (i % period)) and 0xFF) xor key[i % key.length].code xor mask).toByte()
}.decodeToString()

private fun jsStringLiteral(value: String): String = "\"" + value
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("\n", "\\n")
    .replace("\r", "\\r")
    .replace("\t", "\\t")
    .replace("\u2028", "\\u2028")
    .replace("\u2029", "\\u2029")
    .replace("<", "\\u003c") + "\""

private const val SCHEME = "https://"
private const val MAX_PERIOD = 32

/** Reads the previous inline reader format (base64 `atob` values plus a QuickJS orchestration function). */
private class LegacyReader private constructor(private val script: String, private val orchestration: MatchResult) {
    val siteKey: String = SITE_KEY.find(script)?.groupValues?.get(1)?.decodeAtob() ?: throw IOException(READER_CHANGED)

    val imageHeaders: Map<String, String> = IMAGE_HEADER.findAll(script)
        .associate { it.groupValues[1].decodeAtob() to it.groupValues[2] }
        .ifEmpty { throw IOException(READER_CHANGED) }

    fun pageUrls(origin: String): List<String> {
        val (data, function, part1, part2, keyPrefix, id, iv, keyField) = orchestration.destructured
        val literals = LITERAL.findAll(script).associate { it.groupValues[1] to it.groupValues[2] }
        fun literal(name: String) = literals[name] ?: throw IOException(READER_CHANGED)
        val split = SPLIT.findAll(script).firstOrNull { it.groupValues[1] == data } ?: throw IOException(READER_CHANGED)
        val (_, list, count) = split.destructured
        val (marker, prefix) = MARKER.find(script)?.destructured ?: throw IOException(READER_CHANGED)
        val code = """
            var window = {};
            ${FUNCTION.findAll(script).joinToString("\n") { functionSource(it.range.first) }}
            var data = JSON.parse($function(${literal(part1)} + ${literal(part2)}, ${jsStringLiteral(keyPrefix)} + ${literal(id)}, ${literal(iv)}));
            var key = data[${jsStringLiteral(keyField)}];
            JSON.stringify(data[$list].slice(data[$count]).map(function (entry) {
                var url = $function(entry, key, ${literal(iv)});
                return url.charAt(0) === ${jsStringLiteral(marker)} ? ${jsStringLiteral(origin + prefix.decodeAtob())} + url.slice(1) : url;
            }));
        """.trimIndent()
        val result = try {
            QuickJs.create().use { it.evaluate(code) }
        } catch (e: Throwable) {
            throw IOException(READER_CHANGED, e)
        }
        val urls = (result as? String)?.let { parseStringArray(it) } ?: throw IOException(READER_CHANGED)
        if (urls.isEmpty() || urls.any { IMAGE_PATH !in it }) throw IOException(READER_CHANGED)
        return urls
    }

    private fun functionSource(start: Int): String {
        var depth = 0
        for (i in script.indexOf('{', start) until script.length) {
            when (script[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return script.substring(start, i + 1)
            }
        }
        throw IOException(READER_CHANGED)
    }

    companion object {
        fun find(document: Document): LegacyReader? = document.select("script:not([src])").firstNotNullOfOrNull { element ->
            val script = element.data()
            ORCHESTRATION.find(script)?.let { match -> LegacyReader(script, match) }
        }

        private fun String.decodeAtob(): String = decodeBase64()?.utf8() ?: throw IOException(READER_CHANGED)

        private fun parseStringArray(value: String): List<String>? = runCatching {
            (Json.parseToJsonElement(value) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.content }
        }.getOrNull()

        private val FUNCTION = Regex("""\bfunction\s+[\w$]+\s*\(""")

        private val ORCHESTRATION = Regex(
            """(\w+)\s*=\s*JSON\.parse\(\s*(\w+)\(\s*(\w+)\s*\+\s*(\w+)\s*,\s*'([^']*)'\s*\+\s*(\w+)\s*,\s*(\w+)\s*\)\s*\)\s*;\s*var\s+\w+\s*=\s*\1\[\s*"([^"]+)"\s*\]""",
        )
        private val LITERAL = Regex("""var\s+(\w+)\s*=\s*("[^"\\]*"|\d+)\s*;""")
        private val SPLIT = Regex("""(\w+)\[\s*"([^"]+)"\s*\]\.slice\(\s*0\s*,\s*\1\[\s*"([^"]+)"\s*\]\s*\)""")
        private val MARKER = Regex("""\.charAt\(0\)\s*===\s*'(.)'\s*\)\s*\{\s*\w+\s*=\s*window\.location\.origin\s*\+\s*atob\('([^']+)'\)""")
        private val IMAGE_HEADER = Regex("""\w+\[atob\('([^']+)'\)\]\s*=\s*'([^']+)'""")
        private val SITE_KEY = Regex("""sitekey\s*:\s*atob\('([^']+)'\)""")
    }
}

// ---------------------------------------------------------------------------
// Layer 4 — Broad HTML / inline JSON fallback with strict decoy filtering
// ---------------------------------------------------------------------------

internal fun Element.coverImageUrl(): String? = extractImageUrl(this, baseUri().ifBlank { null })

internal fun extractHtmlPageUrls(document: Document): List<String> {
    val baseUri = document.location().ifBlank { null }
    val containers = listOf(".reading-content", "#readerarea", "#images", ".chapter-content", ".entry-content", "article")
    val containerImages = containers.flatMap { selector -> document.select("$selector img").toList() }
        .distinct()
    val images = containerImages.ifEmpty { document.select(".wp-manga-chapter-img, img.wp-manga-chapter-img").toList() }

    val urls = LinkedHashSet<String>()
    for (image in images) {
        extractImageUrl(image, baseUri)?.let { urls += it }
    }
    if (urls.isEmpty()) {
        val markup = document.select("script:not([src])").joinToString("\n") { it.data() }
        extractImageUrlsFromMarkup(markup, baseUri).forEach { urls += it }
    }
    return urls.toList()
}

private fun extractImageUrl(image: Element, baseUri: String?): String? {
    val base = image.baseUri().ifBlank { baseUri }
    val attributes = listOf(
        "data-src",
        "data-lazy-src",
        "data-original",
        "data-cfsrc",
        "data-full-url",
        "data-url",
        "data-srcset",
        "srcset",
        "src",
    )
    for (name in attributes) {
        val raw = image.attrOrNull(name)?.trim().orEmpty()
        if (raw.isEmpty()) continue
        val chosen = if (name.endsWith("srcset", ignoreCase = true)) largestSrcset(raw) else raw
        normalizePageUrl(chosen, base)?.let { return it }
    }
    for ((name, value) in image.attributes()) {
        if (!name.startsWith("data-", ignoreCase = true) || name in attributes) continue
        val raw = value.trim()
        if (raw.isEmpty() || raw.startsWith("data:", ignoreCase = true)) continue
        normalizePageUrl(raw, base)?.let { return it }
    }
    return null
}

private fun largestSrcset(srcset: String): String? = srcset.split(',')
    .mapNotNull { candidate ->
        val parts = candidate.trim().split(Regex("\\s+"))
        val url = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val score = parts.getOrNull(1)?.let { descriptor ->
            when {
                descriptor.endsWith("w", ignoreCase = true) -> descriptor.dropLast(1).toDoubleOrNull() ?: 0.0
                descriptor.endsWith("x", ignoreCase = true) -> (descriptor.dropLast(1).toDoubleOrNull() ?: 0.0) * 10000
                else -> 0.0
            }
        } ?: 0.0
        url to score
    }
    .maxByOrNull { it.second }
    ?.first

private fun extractImageUrlsFromMarkup(markup: String, baseUri: String?): List<String> {
    val normalizedMarkup = markup.replace("\\/", "/").replace("&amp;", "&")
    return Regex("""(?:https?:)?//[^\s"'<>\\]+?\.(?:jpe?g|png|webp|avif|gif|bmp)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        .findAll(normalizedMarkup)
        .map { it.value }
        .mapNotNull { normalizePageUrl(it, baseUri) }
        .filter { IMAGE_PATH in it }
        .distinct()
        .toList()
}

internal fun normalizePageUrl(raw: String?, baseUri: String? = null): String? {
    var value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    value = Parser.unescapeEntities(value, false)
    value = value.replace("\\/", "/")
    if (value.startsWith("//")) {
        value = "https:$value"
    } else if (value.startsWith("/")) {
        val base = baseUri?.toHttpUrlOrNull() ?: return null
        value = "${originOf(base.toString())}$value"
    } else if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) {
        if (value.startsWith("data:", true) || value.startsWith("blob:", true) || value.startsWith("javascript:", true)) return null
        val base = baseUri?.toHttpUrlOrNull() ?: return null
        value = base.resolve(value)?.toString() ?: return null
    }
    val url = value.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (isPlaceholderImage(url.toString())) return null
    val path = url.encodedPath.lowercase()
    val imageLike = IMAGE_PATH.lowercase() in path || IMAGE_EXTENSION.containsMatchIn(path)
    if (!imageLike) return null
    return url.toString()
}

private val IMAGE_EXTENSION = Regex("""\.(jpe?g|png|webp|avif|gif|bmp)$""")
private val TURNSTILE_SITEKEY = Regex("""^0x4[A-Za-z0-9_-]{12,}$""")
private val CUSTOM_HEADER_NAME = Regex("""^X-[A-Za-z0-9-]+$""", RegexOption.IGNORE_CASE)
private val PLACEHOLDER_PATH = Regex(
    """(?i)(^|/)(logo|favicon|avatar|sprite|placeholder|blank|spacer|loader|loading|pixel|transparent|warning_app|decoy|banner|temos[-_]?vagas|vagas|ads?|1x1)([^a-z0-9]|$)""",
)
private val PLACEHOLDER_HOSTS = listOf("http.cat", "doubleclick.net", "googletagmanager.com", "google-analytics.com")

internal fun isPlaceholderImage(url: String): Boolean {
    val lower = url.lowercase()
    if (PLACEHOLDER_HOSTS.any { it in lower }) return true
    if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) return true
    val path = lower.substringBefore('?').substringAfter("://").substringAfter('/', "")
    if (path.endsWith(".svg")) return true
    return PLACEHOLDER_PATH.containsMatchIn(path)
}

// ---------------------------------------------------------------------------
// Cloudflare / WAF / site restriction detection
// ---------------------------------------------------------------------------

internal fun Document.isCloudflareChallenge(): Boolean {
    if (isCloudflareWafBlock() || isPermanentBan() || isSiteRestricted()) return false
    val pageTitle = title().lowercase()
    if ("just a moment" in pageTitle || "um momento" in pageTitle || ("cloudflare" in pageTitle && "challenge" in pageTitle)) return true
    if (selectFirst("#challenge-form, #cf-wrapper, .cf-browser-verification") != null) return true
    return select("script").any { it.data().contains("_cf_chl_opt") }
}

internal fun Document.isCloudflareWafBlock(): Boolean {
    val pageTitle = title().lowercase()
    val bodyText = body().text().lowercase()
    return "attention required" in pageTitle ||
        "sorry, you have been blocked" in bodyText ||
        "you are unable to access" in bodyText
}

internal fun Document.isPermanentBan(): Boolean = isPermanentBanBody(body().text()) || isPermanentBanBody(outerHtml())

internal fun Document.isSiteRestricted(): Boolean {
    val bodyText = body().text()
    return "Acesso Restrito" in bodyText ||
        "Conexão barrada" in bodyText ||
        "PROTEÇÃO 3X YAOI" in outerHtml()
}

internal fun isCloudflareChallengeBody(body: String): Boolean {
    if (isCloudflareWafBlockBody(body) || isPermanentBanBody(body) || isSiteRestrictedBody(body)) return false
    val lower = body.lowercase()
    return ("_cf_chl_opt" in lower && ("just a moment" in lower || "um momento" in lower || "challenge-platform" in lower))
}

internal fun isCloudflareWafBlockBody(body: String): Boolean {
    val lower = body.lowercase()
    return "attention required! | cloudflare" in lower ||
        "sorry, you have been blocked" in lower ||
        "you are unable to access" in lower
}

internal fun isPermanentBanBody(body: String): Boolean {
    val lower = body.lowercase()
    return "acesso permanentemente banido" in lower ||
        "sistema antifraude" in lower ||
        "permanentemente na lista de bloqueio" in lower
}

internal fun isSiteRestrictedBody(body: String): Boolean = "Acesso Restrito" in body ||
    "Conexão barrada" in body ||
    "PROTEÇÃO 3X YAOI" in body

// ---------------------------------------------------------------------------
// Reader metadata serialization (backward-compatible with older fragments)
// ---------------------------------------------------------------------------

internal fun encodeReaderImages(images: ReaderImages): String = buildJsonObject {
    put("siteKey", images.siteKey)
    putJsonObject("headers") {
        images.headers.forEach { (name, value) -> put(name, value) }
    }
    putJsonObject("gate") {
        put("endpoint", images.gate.endpoint)
        put("tokenField", images.gate.tokenField)
        put("fallbackField", images.gate.fallbackField)
        put("sessionCookie", images.gate.sessionCookie)
    }
}.toString()

internal fun decodeReaderImages(fragment: String?): ReaderImages? {
    if (fragment.isNullOrBlank()) return null
    val data = parseJsonOrNull(fragment) as? JsonObject ?: return null
    val siteKey = (data["siteKey"] as? JsonPrimitive)?.content ?: ""
    val headers = (data["headers"] as? JsonObject)?.mapNotNull { (name, value) ->
        (value as? JsonPrimitive)?.takeIf { it.isString }?.let { name to it.content }
    }?.toMap().orEmpty()
    val gateObj = data["gate"] as? JsonObject
    val gate = if (gateObj != null) {
        GateConfig(
            endpoint = gateObj.string("endpoint") ?: GateConfig.DEFAULT_ENDPOINT,
            tokenField = gateObj.string("tokenField") ?: GateConfig.DEFAULT_TOKEN_FIELD,
            fallbackField = gateObj.string("fallbackField") ?: GateConfig.DEFAULT_FALLBACK_FIELD,
            sessionCookie = gateObj.string("sessionCookie") ?: GateConfig.DEFAULT_SESSION_COOKIE,
        )
    } else {
        GateConfig()
    }
    return ReaderImages(siteKey = siteKey, headers = headers, gate = gate)
}

// ---------------------------------------------------------------------------
// Low-level hex & XOR primitives
// ---------------------------------------------------------------------------

internal fun isHexString(value: String): Boolean = value.isNotEmpty() && value.length % 2 == 0 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

internal fun decodeReversedBase64(value: String): String? = value.decodeBase64()?.toByteArray()?.reversedArray()?.decodeToString()

internal fun decodeXorHex(hex: String, key: String, k: Int = 17, expectedLength: Int? = null): String? {
    if (key.isEmpty() || hex.length % 2 != 0) return null
    val length = expectedLength ?: (hex.length / 2)
    if (hex.length < length * 2) return null
    val output = ByteArray(length)
    for (i in 0 until length) {
        val byte = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        output[i] = (byte xor key[i % key.length].code xor ((i * k) and 0xFF)).toByte()
    }
    return output.decodeToString()
}

internal fun decodeChainedXorHex(
    hex: String,
    key: String,
    mul: Int,
    iv: Int,
    keyShift: Int = 0,
    pvXorIndex: Boolean = false,
): String? {
    if (key.isEmpty() || hex.isEmpty() || hex.length % 2 != 0) return null
    val length = hex.length / 2
    val output = ByteArray(length)
    var pv = iv and 0xFF
    val kl = key.length
    for (i in 0 until length) {
        val c = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        val kc = if (keyShift > 0) {
            key[i % kl].code xor key[(i + keyShift) % kl].code
        } else {
            key[i % kl].code
        }
        output[i] = (c xor kc xor ((i * mul) and 0xFF) xor pv).toByte()
        pv = if (pvXorIndex) {
            ((c xor (i and 0xFF)) + mul) and 0xFF
        } else {
            (c + mul) and 0xFF
        }
    }
    return output.decodeToString()
}
