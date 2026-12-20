package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import app.cash.quickjs.QuickJs
import keiyoushi.utils.attrOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException

internal const val READER_CHANGED = "Não foi possível ler as páginas do capítulo, atualize a extensão"
internal const val LIBRARY_CHANGED = "Não foi possível ler a biblioteca do site, atualize a extensão"
internal const val CHAPTER_UNAVAILABLE = "Capítulo indisponível ou não encontrado no site"
internal const val VIDEO_CHAPTER = "Este capítulo usa um player de vídeo e não possui páginas de imagem"
internal const val CLOUDFLARE_BLOCKED = "Bloqueado pelo Cloudflare; abra a fonte no WebView para concluir a verificação"
internal const val PAGES_NOT_LOADED = "As páginas do capítulo não carregaram, tente novamente"
internal const val IMAGE_PATH = "/WP-manga/data/"

internal class ReaderExtraction(
    val urls: List<String>,
    val siteKey: String = "",
    val headers: Map<String, String> = emptyMap(),
    val format: String = "",
)

internal fun parseJsonOrNull(value: String): kotlinx.serialization.json.JsonElement? = runCatching { Json.parseToJsonElement(value.trim()) }.getOrNull()

private fun JsonObject.string(field: String): String? = (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private fun JsonObject.int(field: String): Int? = (this[field] as? JsonPrimitive)?.intOrNull

internal fun decodeLibraryConfig(document: Document): LibraryConfig? {
    val attributes = document.getAllElements().flatMap { element ->
        element.attributes().map { it.key to it.value }
    }

    attributes.firstNotNullOfOrNull { (_, value) ->
        value.takeIf { it.startsWith("v3~") }?.let(::decodeLegacyLibraryConfig)
    }?.let { return it }

    val dataAttributes = attributes.filter { (name, value) ->
        name.startsWith("data-", ignoreCase = true) && value.length >= 6
    }
    val encoded = dataAttributes.filter { (_, value) -> isHex(value) && value.length >= 32 }
    val keys = dataAttributes.map { it.second }.distinct().filter { !isHex(it) && it.length in 6..128 }

    for ((_, value) in encoded) {
        for (key in keys) {
            val decoded = decodeXorHex(value, key, 17) ?: continue
            val json = parseJsonOrNull(decoded) as? JsonArray ?: continue
            val primitives = json.mapNotNull { it as? JsonPrimitive }
            if (primitives.size < 10) continue
            val strings = primitives.slice(0..2).takeIf { slice -> slice.all { it.isString } } ?: continue
            val numbers = primitives.slice(3..7).mapNotNull { it.intOrNull }.takeIf { it.size == 5 } ?: continue
            val last = primitives.slice(8..9).takeIf { slice -> slice.all { it.isString } } ?: continue
            if (strings.any { it.content.isBlank() } || last.any { it.content.isBlank() }) continue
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
            )
        }
    }
    return null
}

private fun decodeLegacyLibraryConfig(value: String): LibraryConfig? {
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
    )
}

internal fun decodeReaderPages(document: Document, baseUrl: String): ReaderExtraction? {
    val origin = baseUrl.toHttpUrlOrNull()?.let { url ->
        val port = if (url.port == okhttp3.HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
        "${url.scheme}://${url.host}$port"
    } ?: baseUrl.trimEnd('/')

    val scripts = document.select("script:not([src])").map { it.data() }.filter { it.isNotBlank() }

    scripts.firstNotNullOfOrNull { script ->
        runCatching { decodeVaultReader(document, script, origin, baseUrl) }.getOrNull()
    }?.let { return it }

    LegacyReader.find(document)?.let { reader ->
        runCatching {
            ReaderExtraction(
                urls = reader.pageUrls(origin),
                siteKey = reader.siteKey,
                headers = reader.imageHeaders,
                format = "legacy-inline",
            )
        }.getOrNull()
    }?.let { return it }

    decodeLegacyBase64Lists(document)?.let { return it }

    extractHtmlPageUrls(document).takeIf { it.isNotEmpty() }?.let {
        return ReaderExtraction(urls = it, format = "html")
    }
    return null
}

/** Decodes the reader's vault payload (`_dat`) and its encrypted page list from the inline script. */
private fun decodeVaultReader(document: Document, script: String, origin: String, baseUrl: String): ReaderExtraction? {
    if (!script.contains("JSON.parse(") || !script.contains("_f4(")) return null

    val id = Regex("var\\s+_id\\s*=\\s*\"([^\"]+)\"").find(script)?.groupValues?.get(1) ?: return null
    val f5 = Regex("var\\s+_f5\\s*=\\s*\\[([\\s\\S]*?)]\\s*;").find(script)?.groupValues?.get(1) ?: return null
    val hex = Regex("\"([0-9a-fA-F]+)\"").findAll(f5).map { it.groupValues[1] }.joinToString("")
    if (hex.isEmpty() || hex.length % 2 != 0) return null

    val f7 = Regex("var\\s+_f7\\s*=\\s*\\[\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*]")
        .find(script)?.destructured?.let { (a, b, c, d) -> intArrayOf(a.toInt(), b.toInt(), c.toInt(), d.toInt()) }
        ?: intArrayOf(3, 35, 10, 29)
    val iv = Regex("var\\s+p_[0-9a-fA-F]+\\s*=\\s*(\\d+)\\s*;").find(script)?.groupValues?.get(1)?.toIntOrNull() ?: 21

    val dk1 = elementDataValue(document, "${id}_ts")
    val dk2 = elementDataValue(document, "${id}_ui")
    val dk3 = elementDataValue(document, "${id}_r")
    val separator = Regex("var\\s+_f6\\s*=\\s*\\[[^]]*]\\s*\\.join\\(([^)]*)\\)")
        .find(script)?.groupValues?.get(1)?.let(::stringLiteralOrNull) ?: ":"
    val keyExpression = Regex("var\\s+_f6\\s*=\\s*\\[([^]]*)]\\s*\\.join")
        .find(script)?.groupValues?.get(1)

    fun buildKey(cap: String): String = if (keyExpression != null) {
        keyExpression.split(',').joinToString(separator) { token ->
            when (token.trim()) {
                "_dk1" -> dk1
                "_dk2" -> dk2
                "_dk3" -> dk3
                "_cap" -> cap
                "_id" -> id
                else -> token.trim().trim('"', '\'')
            }
        }
    } else {
        listOf(dk2, cap, dk1, id, dk3).joinToString(separator)
    }

    val data = listOf("7", "0").firstNotNullOfOrNull { cap ->
        val text = decryptVault(hex, buildKey(cap), iv, f7) ?: return@firstNotNullOfOrNull null
        parseJsonOrNull(text) as? JsonObject
    } ?: return null

    val keyField = Regex("var\\s+_key\\s*=\\s*_dat\\[\"([^\"]+)\"]").find(script)?.groupValues?.get(1)
    val pagesField = Regex("var\\s+_a\\d+\\s*=\\s*_dat\\[\"([^\"]+)\"]\\s*\\|\\|\\s*\\[\\]").find(script)
        ?.groupValues?.get(1)
    val markerField = Regex("var\\s+_f8\\s*=\\s*_dat\\[\"([^\"]+)\"]\\s*\\|\\|\\s*'([^']*)'").find(script)
    val prefixField = Regex("var\\s+_f9\\s*=\\s*_dat\\[\"([^\"]+)\"]\\s*\\|\\|\\s*'([^']*)'").find(script)
    val markerFromRegex = markerField?.groupValues?.get(2)
    val prefixFromRegex = prefixField?.groupValues?.get(2)
    val marker = markerField?.let { data.string(it.groupValues[1]) } ?: markerFromRegex ?: "@"
    val prefix = prefixField?.let { data.string(it.groupValues[1]) } ?: prefixFromRegex.orEmpty()

    val headerMatch = Regex("\\w+\\[_dat\\[\"([^\"]+)\"]]\\s*=\\s*_dat\\[\"([^\"]+)\"]").find(script)
    val headers = headerMatch?.let { match ->
        val name = data.string(match.groupValues[1])
        val value = data.string(match.groupValues[2])
        if (!name.isNullOrBlank() && !value.isNullOrBlank() &&
            '\n' !in name && '\r' !in name && '\n' !in value && '\r' !in value
        ) {
            mapOf(name to value)
        } else {
            emptyMap()
        }
    }.orEmpty()

    val siteKey = Regex("sitekey\\s*:\\s*_dat\\[\"([^\"]+)\"]").find(script)
        ?.let { data.string(it.groupValues[1]) }
        ?: data.values.filterIsInstance<JsonPrimitive>().mapNotNull { it.contentUsage() }
            .firstOrNull { it.startsWith("0x4AAAA") }.orEmpty()

    val keyCandidates = buildList {
        keyField?.let { data.string(it) }?.let(::add)
        data.values.filterIsInstance<JsonPrimitive>()
            .mapNotNull { it.contentUsage() }
            .filter { it.contains("protect") || it.length in 16..96 }
            .forEach { if (it !in this) add(it) }
    }

    val arrayFields = buildList {
        pagesField?.let(::add)
        data.keys.filter { key -> key != pagesField && data[key] is JsonArray }
            .sortedByDescending { (data[it] as JsonArray).size }
            .forEach(::add)
    }

    for (key in keyCandidates) {
        for (field in arrayFields) {
            val array = data[field] as? JsonArray ?: continue
            val entries = array.mapNotNull { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content }
            if (entries.isEmpty()) continue
            val decrypted = entries.map { decryptVault(it, key, iv, f7) ?: return@map null }
            if (decrypted.any { it == null }) continue
            val urls = decrypted.filterNotNull().mapNotNull { value ->
                resolveVaultPage(value, marker, prefix, origin, baseUrl)
            }.distinct()
            if (urls.isEmpty()) continue
            val accepted = urls.size >= maxOf(1, entries.size - 1) || field == pagesField
            if (accepted) {
                return ReaderExtraction(
                    urls = urls,
                    siteKey = siteKey,
                    headers = headers,
                    format = "vault",
                )
            }
        }
    }
    return null
}

private fun JsonPrimitive.contentUsage(): String? = if (isString) content else null

private fun elementDataValue(document: Document, id: String): String {
    val element = document.getElementById(id) ?: return ""
    return element.attributes().firstOrNull { (name, value) ->
        name.startsWith("data-") && value.isNotBlank() && '\n' !in value && '\r' !in value
    }?.value.orEmpty()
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

private fun decryptVault(hex: String, key: String, iv: Int, f7: IntArray): String? {
    if (key.isEmpty() || hex.length % 2 != 0) return null
    val f0 = f7[0]
    val f1 = f7[1]
    val f2 = f7[2]
    val f3 = f7[3]
    val n = hex.length / 2
    val output = ByteArray(n)
    var pv = iv and 0xFF
    for (i in 0 until n) {
        val c = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        val ks = (key[((i * f0) + f3) % key.length].code + (i * f1) + (pv * f2)) and 0xFF
        output[i] = ((c xor ks xor pv) and 0xFF).toByte()
        pv = (c + i + f3) and 0xFF
    }
    return output.decodeToString()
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

private fun jsStringLiteral(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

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
            """(\w+)\s*=\s*JSON\.parse\(\s*(\w+)\(\s*(\w+)\s*\+\s*(\w+)\s*,\s*'([^']*)'\s*\+\s*(\w+)\s*,\s*(\w+)\s*\)\s*\)\s*;\s*var\s+\w+\s*=\s*\1\[\s*"([^"]+)"\s*]""",
        )
        private val LITERAL = Regex("""var\s+(\w+)\s*=\s*("[^"\\]*"|\d+)\s*;""")
        private val SPLIT = Regex("""(\w+)\[\s*"([^"]+)"\s*]\.slice\(\s*0\s*,\s*\1\[\s*"([^"]+)"\s*]\s*\)""")
        private val MARKER = Regex("""\.charAt\(0\)\s*===\s*'(.)'\s*\)\s*\{\s*\w+\s*=\s*window\.location\.origin\s*\+\s*atob\('([^']+)'\)""")
        private val IMAGE_HEADER = Regex("""\w+\[atob\('([^']+)'\)]\s*=\s*'([^']+)'""")
        private val SITE_KEY = Regex("""sitekey\s*:\s*atob\('([^']+)'\)""")
    }
}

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
        value = "${base.scheme}://${base.host}${if (base.port == okhttp3.HttpUrl.defaultPort(base.scheme)) "" else ":${base.port}"}$value"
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
private val PLACEHOLDER_PATH = Regex(
    """(?i)(^|/)(logo|favicon|avatar|sprite|placeholder|blank|spacer|loader|loading|pixel|transparent|warning_app|decoy)([^a-z]|$)""",
)
private val PLACEHOLDER_HOSTS = listOf("http.cat", "doubleclick.net", "googletagmanager.com", "google-analytics.com")

internal fun isPlaceholderImage(url: String): Boolean {
    val lower = url.lowercase()
    if (PLACEHOLDER_HOSTS.any { it in lower }) return true
    if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) return true
    val path = lower.substringBefore('?').substringAfter("://").substringAfter('/', "")
    return PLACEHOLDER_PATH.containsMatchIn(path)
}

internal fun Document.isCloudflareChallenge(): Boolean {
    val pageTitle = title().lowercase()
    if ("just a moment" in pageTitle || "attention required" in pageTitle || ("cloudflare" in pageTitle && "challenge" in pageTitle)) return true
    if (selectFirst("#challenge-form, #cf-wrapper, .cf-browser-verification") != null) return true
    return select("script").any { it.data().contains("_cf_chl_opt") }
}

internal fun isCloudflareChallengeBody(body: String): Boolean {
    val lower = body.lowercase()
    return ("_cf_chl_opt" in lower && ("just a moment" in lower || "challenge-platform" in lower)) ||
        "attention required! | cloudflare" in lower
}

internal fun encodeReaderImages(images: ReaderImages): String = buildJsonObject {
    put("siteKey", images.siteKey)
    putJsonObject("headers") {
        images.headers.forEach { (name, value) -> put(name, value) }
    }
}.toString()

internal fun decodeReaderImages(fragment: String?): ReaderImages? {
    if (fragment.isNullOrBlank()) return null
    val data = parseJsonOrNull(fragment) as? JsonObject ?: return null
    val siteKey = (data["siteKey"] as? JsonPrimitive)?.content ?: ""
    val headers = (data["headers"] as? JsonObject)?.mapNotNull { (name, value) ->
        (value as? JsonPrimitive)?.takeIf { it.isString }?.let { name to it.content }
    }?.toMap().orEmpty()
    return ReaderImages(siteKey = siteKey, headers = headers)
}

private fun isHex(value: String): Boolean = isHexString(value)

internal fun isHexString(value: String): Boolean = value.isNotEmpty() && value.length % 2 == 0 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

internal fun decodeReversedBase64(value: String): String? = value.decodeBase64()?.toByteArray()?.reversedArray()?.decodeToString()

internal fun decodeXorHex(hex: String, key: String, k: Int = 17, expectedLength: Int? = null): String? {
    if (key.isEmpty() || hex.length % 2 != 0) return null
    val length = expectedLength ?: (hex.length / 2)
    require(hex.length >= length * 2)
    val output = ByteArray(length)
    for (i in 0 until length) {
        val byte = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        output[i] = (byte xor key[i % key.length].code xor ((i * k) and 0xFF)).toByte()
    }
    return output.decodeToString()
}
