package eu.kanade.tachiyomi.extension.pt.mangotoons

import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
class MangaListDto(
    private val pagina: Int,
    @SerialName("total_paginas") private val totalPaginas: Int,
    private val obras: List<MangaDto> = emptyList(),
) {
    fun toMangasPage(baseUrl: String) = MangasPage(
        obras.map { it.toSManga(baseUrl) },
        hasNextPage = obras.isNotEmpty() && pagina < totalPaginas,
    )
}

@Serializable
class MangaDto(
    private val id: Int,
    private val nome: String,
    private val descricao: String? = null,
    private val imagem: String? = null,
    private val status: String? = null,
    private val tags: List<String> = emptyList(),
    private val capitulos: List<ChapterDto> = emptyList(),
) {
    fun toSManga(baseUrl: String) = SManga.create().apply {
        title = nome
        url = "/obra/$id"
        thumbnailUrl = normalizeMediaUrl(imagem, baseUrl)
        description = descricao?.takeIf { it.isNotBlank() }
        genre = tags.joinToString().takeIf { it.isNotEmpty() }
        status = parseStatus(this@MangaDto.status)
    }

    fun chapterList() = capitulos
        .map { it.toSChapter(id) }
        .sortedByDescending { it.chapterNumber }
}

@Serializable
class ChapterDto(
    private val numero: String,
    @SerialName("published_at") private val publishedAt: String? = null,
) {
    fun toSChapter(mangaId: Int) = SChapter.create().apply {
        val parsed = parseChapterNumber(numero)
        val number = parsed?.toString()?.removeSuffix(".0") ?: numero.trim()
        name = "Capítulo $number"
        chapterNumber = parsed ?: -1f
        url = "/obra/$mangaId/capitulo/$number"
        dateUpload = Instant.tryParse(publishedAt)
    }
}

@Serializable
class ManifestDto(
    private val pages: List<PageDto> = emptyList(),
) {
    fun toPageList() = pages
        .sortedBy { it.index }
        .mapNotNull { page ->
            val resolved = normalizeMediaUrl(page.url, CDN_URL) ?: return@mapNotNull null
            Page(page.index, imageUrl = resolved)
        }
}

@Serializable
class PageDto(
    val index: Int,
    val url: String,
)

@Serializable
internal class LoginRequestDto(
    private val email: String,
    private val password: String,
)

@Serializable
internal class LoginResponseDto(
    val token: TokenDto? = null,
    @SerialName("mfa_required") val mfaRequired: Boolean = false,
    @SerialName("password_pending") val passwordPending: Boolean = false,
    val detail: String? = null,
)

@Serializable
internal class TokenDto(
    @SerialName("access_token") val accessToken: String? = null,
)

@Serializable
internal class ApiErrorDto(
    val detail: String? = null,
)

internal const val CDN_URL = "https://cdn.mangotoons.com"

private val CHAPTER_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")

internal fun parseChapterNumber(raw: String): Float? {
    val trimmed = raw.trim()
    trimmed.toFloatOrNull()?.let { return it }
    return CHAPTER_NUMBER_REGEX.find(trimmed)?.groupValues?.get(1)?.toFloatOrNull()
}

internal fun normalizeMediaUrl(raw: String?, baseOrigin: String): String? {
    val cleaned = raw?.trim()?.replace("\\/", "/") ?: return null
    if (cleaned.isEmpty() || cleaned.startsWith("data:", ignoreCase = true)) return null
    return when {
        cleaned.startsWith("https://", ignoreCase = true) ||
            cleaned.startsWith("http://", ignoreCase = true) -> cleaned
        cleaned.startsWith("//") -> "https:$cleaned"
        cleaned.startsWith("/") -> "${baseOrigin.trimEnd('/')}$cleaned"
        else -> "${baseOrigin.trimEnd('/')}/$cleaned"
    }
}

private fun parseStatus(status: String?) = when (status?.trim()?.lowercase()) {
    "em andamento", "lançando", "ativo" -> SManga.Status.ONGOING
    "concluído", "finalizado" -> SManga.Status.COMPLETED
    "hiato", "pausado" -> SManga.Status.ON_HIATUS
    "cancelado" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}
