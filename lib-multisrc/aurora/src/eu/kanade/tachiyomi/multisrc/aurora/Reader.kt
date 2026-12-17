package eu.kanade.tachiyomi.multisrc.aurora

import keiyoushi.utils.extractNextJs
import keiyoushi.utils.extractNextJsRsc
import keiyoushi.utils.parseAs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal enum class GateFlow { UNKNOWN, GATE_START, READER_UNLOCK }

internal data class GateHints(
    val flow: GateFlow = GateFlow.UNKNOWN,
    val siteKey: String? = null,
    val action: String? = null,
    val routes: AuroraRoutes = AuroraRoutes(),
)

internal class ReaderPayload(
    val urls: List<String>,
    val gated: Boolean,
    val format: String,
    val hints: GateHints = GateHints(),
)

private val gateSiteKeyRegex = Regex("""(?:data-sitekey|sitekey|siteKey)\s*[:=]\s*["'](0x[A-Za-z0-9_-]+)["']""")
private val gateActionRegex = Regex("""(?:data-action|action)\s*[:=]\s*["']([A-Za-z0-9_.-]{1,40})["']""")

internal fun detectGateHints(body: String): GateHints {
    val flow = when {
        "ReadingGateScreen" in body -> GateFlow.GATE_START
        "ReaderUnlockClient" in body -> GateFlow.READER_UNLOCK
        else -> GateFlow.UNKNOWN
    }
    val siteKey = gateSiteKeyRegex.find(body)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    val action = gateActionRegex.find(body)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    return GateHints(flow, siteKey, action, discoverRoutes(body))
}

internal fun actionCandidates(hints: GateHints, fallbackAction: String?): List<String?> {
    val preferred = hints.action ?: when (hints.flow) {
        GateFlow.GATE_START -> "gate"
        GateFlow.READER_UNLOCK -> null
        GateFlow.UNKNOWN -> fallbackAction
    }
    return listOf(preferred, "gate", null).distinct()
}

internal fun extractReader(body: String, contentType: String, chapterUrl: String): ReaderPayload {
    val format = if ("text/x-component" in contentType) "rsc" else "html"
    val pageKeys = listOf("pages", "images", "pageList")
    val predicate = { element: kotlinx.serialization.json.JsonElement ->
        element is JsonObject && pageKeys.any { key -> (element[key] as? JsonArray)?.isNotEmpty() == true }
    }
    val dto = try {
        when {
            format == "rsc" -> body.extractNextJsRsc<PagesDto>(predicate)
            "text/html" in contentType -> Jsoup.parse(body, chapterUrl).extractNextJs<PagesDto>(predicate)
            else -> null
        }
    } catch (_: SerializationException) {
        null
    }
    val hints = detectGateHints(body)
    return ReaderPayload(
        dto?.pages?.map { it.url }.orEmpty(),
        hints.flow != GateFlow.UNKNOWN,
        format,
        hints,
    )
}

private val unrelatedImage = Regex("^(?:placeholder|loading|logo)(?:[._-]|$)", RegexOption.IGNORE_CASE)

internal fun normalizePageUrl(raw: String, chapterUrl: String): String? {
    var value = raw.trim()
    if (value.startsWith('"') || '\\' in value) {
        value = try {
            (if (value.startsWith('"')) value else "\"$value\"").parseAs<String>()
        } catch (_: SerializationException) {
            return null
        }
    }
    value = Parser.unescapeEntities(value, false).trim()
    if (value.isEmpty() || value.startsWith("data:", true) || value.any { it.isISOControl() }) return null
    val url = chapterUrl.toHttpUrl().resolve(value) ?: return null
    if ("cover" in url.pathSegments || unrelatedImage.containsMatchIn(url.pathSegments.last())) return null
    return url.toString()
}

internal fun readerFailure(
    source: String,
    chapterUrl: String,
    status: Int,
    counts: Map<String, Int>,
    phases: String = "",
): Nothing {
    val safeUrl = chapterUrl.toHttpUrl().newBuilder().query(null).fragment(null).build()
    error(
        "Aurora reader: $source $safeUrl status=$status ${counts.entries.joinToString { "${it.key}=${it.value}" }}" +
            phases.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty(),
    )
}
