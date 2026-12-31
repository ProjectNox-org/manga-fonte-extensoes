package eu.kanade.tachiyomi.extension.pt.mightyscan

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant

@Serializable
data class ObraDto(
    val id: Long,
    val titulo: String,
    @SerialName("capa_url") val capaUrl: String? = null,
    val autor: String? = null,
    val artista: String? = null,
    val scan: String? = null,
    val classificacao: String? = null,
    val status: String? = null,
    val tipo: String? = null,
    val tags: List<String>? = null,
    val sinopse: String? = null,
    val nota: Double? = null,
    @SerialName("total_votos") val totalVotos: Long? = null,
    @SerialName("dia_lancamento") val diaLancamento: String? = null,
    @SerialName("ultimo_capitulo") val ultimoCapitulo: String? = null,
    val views: Long? = null,
    @SerialName("tipo_publicacao") val tipoPublicacao: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    fun toSManga(includeDetails: Boolean = false): SManga {
        val cleanTags = tags.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val genreList = buildList {
            tipo?.trim()?.takeIf { it.isNotEmpty() && !cleanTags.any { tag -> tag.equals(it, ignoreCase = true) } }?.let(::add)
            addAll(cleanTags)
        }
        val cleanAuthor = normalizeCredit(autor)
        val cleanArtist = normalizeCredit(artista)
        val desc = if (includeDetails) {
            buildDescription(this)
        } else {
            sinopse?.trim()?.takeIf { it.isNotEmpty() }
        }
        return SManga(
            url = "/obra/$id",
            title = titulo.trim(),
            thumbnailUrl = normalizeMediaUrl(capaUrl, DEFAULT_SITE_URL),
            author = cleanAuthor,
            artist = cleanArtist,
            status = parseStatus(status),
            contentRating = parseContentRating(classificacao),
            description = desc,
            genres = genreList,
            readingMode = SManga.ReadingMode.LongStrip,
        )
    }
}

@Serializable
data class TagsOnlyDto(
    val tags: List<String>? = null,
)

@Serializable
data class CapituloDto(
    val id: Long,
    @SerialName("obra_id") val obraId: Long? = null,
    val numero: String = "",
    val temporada: String? = null,
    val status: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val paginas: JsonElement? = null,
)

internal const val DEFAULT_SITE_URL = "https://mighty-scan.pages.dev"
internal const val SUPABASE_STORAGE_PAGINAS = "https://ejamsifdqfaajwysaore.supabase.co/storage/v1/object/public/paginas/"

private val CHAPTER_PREFIX_NUMBER = Regex("""^(?:cap[ií]tulo|cap\.?|ch\.?)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
private val LEADING_NUMBER = Regex("""^(\d+(?:[.,]\d+)?)""")
private val ANY_NUMBER = Regex("""(\d+(?:[.,]\d+)?)""")
private val SEASON_NUMBER = Regex("""(\d+)""")
private val SAFE_SEARCH_STRIP = Regex("""[(),*"'\\]""")
private val WHITESPACE = Regex("""\s+""")

internal fun normalizeCredit(value: String?): String? = value
    ?.trim()
    ?.takeIf { it.isNotEmpty() && it != "-" && !it.equals("n/a", ignoreCase = true) && !it.equals("desconhecido", ignoreCase = true) }

internal fun parseStatus(raw: String?): SManga.Status = when (raw?.trim()?.lowercase()) {
    "em andamento", "andamento", "ongoing", "lançando" -> SManga.Status.ONGOING
    "concluído", "concluido", "completo", "finalizado", "completed" -> SManga.Status.COMPLETED
    "hiatus", "hiato", "pausado", "em hiatus" -> SManga.Status.ON_HIATUS
    "cancelado", "cancelled", "dropped" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}

internal fun parseContentRating(raw: String?): SManga.ContentRating = when (raw?.trim()?.lowercase()) {
    "18+", "+18", "adulto", "adult" -> SManga.ContentRating.Adults
    "16+", "+16", "mature" -> SManga.ContentRating.Mature
    "-18", "13+", "12+", "teen" -> SManga.ContentRating.Teen
    "livre", "all", "everyone" -> SManga.ContentRating.Everyone
    else -> SManga.ContentRating.Adults
}

internal fun buildDescription(obra: ObraDto): String? = buildString {
    obra.sinopse?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it) }
    val extras = buildList {
        obra.nota?.takeIf { it > 0.0 }?.let { score ->
            val votes = obra.totalVotos?.takeIf { it > 0 }?.let { " ($it votos)" }.orEmpty()
            add("Nota: ${formatScore(score)} / 5.0$votes")
        }
        obra.scan?.trim()?.takeIf { it.isNotEmpty() && it != "-" }?.let { add("Scan: $it") }
        obra.classificacao?.trim()?.takeIf { it.isNotEmpty() }?.let { add("Classificação: $it") }
        obra.tipoPublicacao?.trim()?.takeIf { it.equals("hospedada", ignoreCase = true) }?.let { add("Publicação: Hospedada") }
        obra.diaLancamento?.trim()?.takeIf { it.isNotEmpty() && !it.equals("sem dia fixo", ignoreCase = true) }?.let { add("Lançamento: $it") }
    }
    if (extras.isNotEmpty()) {
        if (isNotEmpty()) append("\n\n")
        append(extras.joinToString("\n"))
    }
}.takeIf { it.isNotBlank() }

private fun formatScore(value: Double): String {
    val tenths = kotlin.math.round(value * 10.0).toInt()
    return "${tenths / 10}.${kotlin.math.abs(tenths % 10)}"
}

internal fun normalizeMediaUrl(raw: String?, baseUrl: String): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != "#" } ?: return null
    return when {
        clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true) -> clean
        clean.startsWith("//") -> "https:$clean"
        clean.startsWith("/") -> "${baseUrl.trimEnd('/')}$clean"
        else -> null
    }
}

internal fun normalizePageUrl(raw: String?): String? {
    val clean = raw?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != "#" && !it.startsWith("data:", ignoreCase = true) } ?: return null
    return when {
        clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true) -> clean
        clean.startsWith("//") -> "https:$clean"
        clean.contains("/") || clean.contains(".") -> {
            if (clean.startsWith(".") || clean.length < 3) null else "$SUPABASE_STORAGE_PAGINAS${clean.trimStart('/')}"
        }
        else -> null
    }
}

internal fun parsePagesList(element: JsonElement?, json: Json = Json { ignoreUnknownKeys = true }): List<String> {
    val array = when (element) {
        is JsonArray -> element
        is JsonPrimitive -> {
            val content = element.contentOrNull?.trim().orEmpty()
            if (content.startsWith("[")) {
                runCatching { json.parseToJsonElement(content) as? JsonArray }.getOrNull()
            } else {
                null
            }
        }
        else -> null
    } ?: return emptyList()

    return array.mapNotNull { item ->
        val str = (item as? JsonPrimitive)?.contentOrNull
        normalizePageUrl(str)
    }
}

internal fun parseChapterNumber(raw: String): Float? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val match = CHAPTER_PREFIX_NUMBER.find(text)
        ?: LEADING_NUMBER.find(text)
        ?: ANY_NUMBER.find(text)
        ?: return null
    return match.groupValues[1].replace(',', '.').toFloatOrNull()
}

internal fun parseSeasonNumber(raw: String?): Int {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return 1
    if (text.contains("side", ignoreCase = true) || text.contains("extra", ignoreCase = true)) {
        return 100 + (SEASON_NUMBER.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
    }
    return SEASON_NUMBER.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 1
}

internal fun formatChapterName(numero: String, temporada: String?, includeSeason: Boolean): String {
    val cleanNum = numero.trim().ifEmpty { "Capítulo" }
    val base = when {
        cleanNum.startsWith("cap", ignoreCase = true) -> cleanNum
        cleanNum.startsWith("prólogo", ignoreCase = true) || cleanNum.startsWith("prologo", ignoreCase = true) -> cleanNum
        cleanNum.startsWith("side", ignoreCase = true) || cleanNum.startsWith("extra", ignoreCase = true) || cleanNum.startsWith("especial", ignoreCase = true) -> cleanNum
        LEADING_NUMBER.containsMatchIn(cleanNum) -> "Cap. $cleanNum"
        else -> cleanNum
    }
    if (!includeSeason) return base
    val cleanSeason = temporada?.trim().orEmpty()
    val seasonLabel = when {
        cleanSeason.isEmpty() -> return base
        cleanSeason.equals("capítulos", ignoreCase = true) || cleanSeason.equals("capitulos", ignoreCase = true) -> return base
        cleanSeason.toIntOrNull() != null -> "T$cleanSeason"
        else -> cleanSeason
    }
    return "$seasonLabel • $base"
}

internal fun buildChapterList(rawChapters: List<CapituloDto>): List<SChapter> {
    if (rawChapters.isEmpty()) return emptyList()
    val distinctSeasons = rawChapters
        .mapNotNull { it.temporada?.trim()?.takeIf(String::isNotEmpty) }
        .filterNot { it.equals("capítulos", ignoreCase = true) || it.equals("capitulos", ignoreCase = true) }
        .map { parseSeasonNumber(it) }
        .distinct()
    val showSeason = distinctSeasons.size > 1

    return rawChapters
        .distinctBy { it.id }
        .sortedWith(
            compareByDescending<CapituloDto> { parseSeasonNumber(it.temporada) }
                .thenByDescending { parseChapterNumber(it.numero) ?: Float.NEGATIVE_INFINITY }
                .thenByDescending { it.id },
        )
        .map { cap ->
            SChapter(
                url = "/capitulo/${cap.id}",
                name = formatChapterName(cap.numero, cap.temporada, showSeason),
                number = parseChapterNumber(cap.numero)?.toString()?.toDouble() ?: Double.NaN,
                dateUpload = parseIsoDate(cap.createdAt),
            )
        }
}

internal fun parseIsoDate(raw: String?): Long {
    val clean = raw?.trim()?.takeIf(String::isNotEmpty) ?: return 0L
    return runCatching { Instant.parse(clean).toEpochMilli() }.getOrDefault(0L)
}

internal fun parseContentRangeTotal(contentRange: String?): Int? {
    val totalPart = contentRange?.substringAfter('/', "")?.trim() ?: return null
    if (totalPart.isEmpty() || totalPart == "*") return null
    return totalPart.toIntOrNull()
}

internal fun sanitizeSearchQuery(raw: String): String = raw
    .replace(SAFE_SEARCH_STRIP, " ")
    .replace(WHITESPACE, " ")
    .trim()

internal fun parseObraId(url: String): Long? {
    val trimmed = url.trim()
    Regex("""/obra/(\d+)""").find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
    return trimmed.toLongOrNull()
}

internal fun parseChapterId(url: String): Long? {
    val trimmed = url.trim()
    Regex("""/capitulo/(\d+)""").find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
    return trimmed.toLongOrNull()
}

internal fun escapePostgrestArrayValue(value: String): String = value
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
