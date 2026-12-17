package eu.kanade.tachiyomi.extension.pt.ascenderscan

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.time.Instant

private const val URL_PREFIX = "/obra/"
private const val CHAPTER_SEGMENT = "capitulo"
private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200D\\uFEFF]")

internal fun buildMangaUrl(slug: String): String = "$URL_PREFIX$slug"

internal fun buildChapterUrl(slug: String, numero: Double): String = "${buildMangaUrl(slug)}/$CHAPTER_SEGMENT/${formatNumero(numero)}"

internal fun formatNumero(numero: Double): String = if (numero.isFinite() && numero == numero.toLong().toDouble()) numero.toLong().toString() else numero.toString()

internal fun parseStringList(element: JsonElement?): List<String> {
    if (element == null || element is JsonNull) return emptyList()
    if (element is JsonArray) {
        return element.mapNotNull { item ->
            val primitive = item as? JsonPrimitive ?: return@mapNotNull null
            if (primitive is JsonNull) return@mapNotNull null
            primitive.content.trim().takeIf(String::isNotEmpty)
        }
    }
    if (element is JsonPrimitive) {
        val raw = element.contentOrNull?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
        return when {
            parsed is JsonArray -> parseStringList(parsed)
            parsed is JsonPrimitive && parsed !is JsonNull && parsed.content != raw -> parseStringList(parsed)
            else -> raw.split(',').map(String::trim).filter(String::isNotEmpty)
        }
    }
    return emptyList()
}

internal fun cleanSynopsis(value: String?): String? = value?.replace(INVISIBLE_CHARS, "")?.trim()?.takeIf(String::isNotEmpty)

internal fun mapStatus(andamento: String?): SManga.Status = when (andamento?.trim()?.lowercase()) {
    "em_andamento", "andamento", "ongoing" -> SManga.Status.ONGOING
    "finalizado", "completo", "completed" -> SManga.Status.COMPLETED
    "hiato", "em_hiato", "on_hiatus", "hiatus" -> SManga.Status.ON_HIATUS
    "cancelado", "cancelled", "canceled" -> SManga.Status.CANCELLED
    "licenciado", "licensed" -> SManga.Status.LICENSED
    "publicando", "publishing_finished" -> SManga.Status.PUBLISHING_FINISHED
    else -> SManga.Status.UNKNOWN
}

@Serializable
class MangaListResponse(
    val result: MangaListResult? = null,
)

@Serializable
class MangaListResult(
    val data: List<MangaDto> = emptyList(),
)

@Serializable
class MangaDetailResponse(
    val result: MangaDetailResult? = null,
)

@Serializable
class MangaDetailResult(
    val data: MangaDto? = null,
)

@Serializable
class MangaDto(
    val id: Int,
    val title: String,
    val slug: String,
    val synopsis: String? = null,
    val genres: JsonElement? = null,
    val coverUrl: String? = null,
    val originalAuthor: String? = null,
    val authorName: String? = null,
    val tipo: String? = null,
    val andamento: String? = null,
    val status: String? = null,
    val locked: Boolean = false,
    val isAdult: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String? = null,
) {
    fun isSupportedType(): Boolean = tipo?.trim()?.lowercase() != "novel"

    fun toSManga(initialized: Boolean = false): SManga {
        val author = originalAuthor?.trim()?.takeIf(String::isNotEmpty)
            ?: authorName?.trim()?.takeIf(String::isNotEmpty)
        return SManga(
            url = buildMangaUrl(slug),
            title = title.trim(),
            thumbnailUrl = coverUrl?.trim()?.takeIf(String::isNotEmpty),
            author = author,
            artist = originalAuthor?.trim()?.takeIf(String::isNotEmpty),
            status = mapStatus(andamento),
            description = cleanSynopsis(synopsis),
            genres = parseStringList(genres),
            memo = buildJsonObject {
                put("id", id)
                put("slug", slug)
            },
            initialized = initialized,
        )
    }
}

@Serializable
class ChaptersResponse(
    val result: ChaptersResult? = null,
)

@Serializable
class ChaptersResult(
    val data: List<ChapterDto> = emptyList(),
)

@Serializable
class ChapterDetailResponse(
    val result: ChapterDetailResult? = null,
)

@Serializable
class ChapterDetailResult(
    val data: ChapterDto? = null,
)

@Serializable
class ChapterDto(
    val id: Int,
    val obraId: Int? = null,
    val numero: Double,
    val title: String? = null,
    val status: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val paginas: JsonElement? = null,
    val conteudo: String? = null,
) {
    fun isAvailable(): Boolean = status.isNullOrBlank() || status.trim().lowercase() in AVAILABLE_CHAPTER_STATUSES

    fun toSChapter(slug: String): SChapter {
        val number = formatNumero(numero)
        val name = buildString {
            append("Capítulo ").append(number)
            title?.trim()?.takeIf(String::isNotEmpty)?.let { append(" - ").append(it) }
        }
        return SChapter(
            url = buildChapterUrl(slug, numero),
            name = name,
            chapterNumber = numero.toFloat(),
            dateUpload = Instant.tryParse(createdAt),
            memo = buildJsonObject {
                put("slug", slug)
                put("numero", number)
            },
        )
    }

    fun pageUrls(): List<String> = parseStringList(paginas)

    private companion object {
        val AVAILABLE_CHAPTER_STATUSES = setOf("aprovado", "aguardando", "publicado")
    }
}

internal fun buildObrasListInput(
    sort: String,
    page: Int,
    query: String = "",
    genre: String = "",
    limit: Int = PAGE_LIMIT,
): JsonObject = buildJsonObject {
    put("sort", sort)
    put("limit", limit)
    put("page", page)
    put("includeAdult", false)
    if (query.isNotBlank()) put("search", query.trim())
    if (genre.isNotBlank()) put("genre", genre)
}

internal fun buildChapterListInput(obraId: Int): JsonObject = buildJsonObject {
    put("obraId", obraId)
}

internal fun buildChapterDetailInput(slug: String, numero: Double): JsonObject = buildJsonObject {
    put("slug", slug)
    put("numero", if (numero == numero.toLong().toDouble()) numero.toLong() else numero)
}

internal fun slugFromMangaUrl(url: String?): String? {
    val path = url?.substringBefore('?')?.substringBefore('#')?.trim().orEmpty()
    val segments = path.split('/').filter(String::isNotBlank)
    val index = segments.indexOf("obra")
    return if (index >= 0) segments.getOrNull(index + 1) else null
}

internal fun slugFromChapterUrl(url: String?): String? = slugFromMangaUrl(url)

internal fun numeroFromChapterUrl(url: String?): Double? {
    val path = url?.substringBefore('?')?.substringBefore('#').orEmpty()
    val segments = path.split('/').filter(String::isNotBlank)
    val index = segments.indexOf(CHAPTER_SEGMENT)
    return if (index >= 0) segments.getOrNull(index + 1)?.toDoubleOrNull() else null
}

internal fun mangaIdFromMemo(memo: JsonObject): Int? = runCatching { memo["id"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() }.getOrNull()

internal fun slugFromMemo(memo: JsonObject): String? = runCatching { memo["slug"]?.jsonPrimitive?.contentOrNull }.getOrNull()

internal fun buildTrpcUrl(baseUrl: String, procedure: String, input: JsonObject): HttpUrl = "$baseUrl/trpc/$procedure".toHttpUrl().newBuilder()
    .addQueryParameter("input", input.toString())
    .build()

internal const val PAGE_LIMIT = 24
