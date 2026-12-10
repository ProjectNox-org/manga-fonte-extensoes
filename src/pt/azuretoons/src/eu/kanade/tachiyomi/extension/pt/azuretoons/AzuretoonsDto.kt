package eu.kanade.tachiyomi.extension.pt.azuretoons

import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import org.jsoup.Jsoup
import kotlin.time.Instant

@Serializable
class AzuretoonsLoginRequestDto(
    val identifier: String,
    val password: String,
)

@Serializable
class AzuretoonsLoginResponseDto(
    @JsonNames("access_token", "token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600,
)

@Serializable
class AzuretoonsMangaDto(
    val title: String,
    val slug: String,
    val coverUrl: String? = null,
    val description: String? = null,
    val status: String? = null,
    val chapters: List<AzuretoonsChapterDto> = emptyList(),
    val viewCount: Int = 0,
)

@Serializable
class AzuretoonsChapterDto(
    val chapterNumber: Float = 0F,
    val title: String? = null,
    val createdAt: String? = null,
)

@Serializable
class AzuretoonsChapterDetailDto(
    val images: List<String> = emptyList(),
)

fun AzuretoonsMangaDto.toSManga(): SManga {
    val sManga = SManga.create().apply {
        title = this@toSManga.title
        thumbnailUrl = coverUrl?.takeIf { it.isNotBlank() } ?: ""
        url = "/obra/$slug"
    }
    description?.let { sManga.description = Jsoup.parseBodyFragment(it).text() }
    status?.let {
        sManga.status = when (it.lowercase()) {
            "em_lancamento", "em andamento", "ativo" -> SManga.Status.ONGOING
            "concluido", "concluído" -> SManga.Status.COMPLETED
            "hiato" -> SManga.Status.ON_HIATUS
            "cancelado" -> SManga.Status.CANCELLED
            else -> SManga.Status.UNKNOWN
        }
    }
    return sManga
}

fun AzuretoonsChapterDto.toSChapter(slug: String): SChapter = SChapter.create().apply {
    name = title?.takeIf { it.isNotBlank() } ?: "Capítulo ${chapterNumber.toString().removeSuffix(".0")}"
    this.chapterNumber = chapterNumber
    url = "/obra/$slug/capitulo/$chapterNumber"
    dateUpload = Instant.tryParse(createdAt)
}

fun AzuretoonsChapterDetailDto.toPageList(): List<Page> = images
    .mapIndexed { idx, imageUrl ->
        Page(idx, imageUrl = imageUrl)
    }
