package eu.kanade.tachiyomi.extension.pt.mediocretoons

import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.parseAs
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

private const val CDN_URL = "https://cdn.laranjatoons.com"

internal fun coverUrl(id: Int, image: String?) = image?.let { "$CDN_URL/obras/$id/$it" }

@Serializable
class LoginRequestDto(
    private val email: String,
    private val senha: String,
)

@Serializable
class LoginDto(
    val token: String?,
)

@Serializable
class ErrorDto(
    val message: String,
)

@Serializable
class MangaListDto(
    private val data: List<MangaDto>,
    private val pagination: PaginationDto,
) {
    fun toMangasPage() = MangasPage(data.map(MangaDto::toSManga), pagination.hasNextPage)

    @Serializable
    class PaginationDto(
        val hasNextPage: Boolean,
    )
}

@Serializable
class MangaDto(
    private val id: Int,
    private val nome: String,
    private val imagem: String?,
) {
    fun toSManga() = SManga("/obra/$id", nome).apply {
        thumbnailUrl = coverUrl(id, imagem)
    }
}

@Serializable
class MangaDetailsDto(
    @SerialName("obr_id") private val id: Int,
    @SerialName("obr_nome") private val nome: String,
    @SerialName("obr_imagem") private val imagem: String?,
    @SerialName("obr_descricao") private val descricao: String?,
    @SerialName("obr_status") private val status: String?,
    @SerialName("obr_titulos_alternativos") private val alternativeTitles: JsonElement?,
    private val tags: List<TagDto> = emptyList(),
    @SerialName("obr_ia") private val aiWork: Boolean = false,
    private val capitulos: List<ChapterDto>,
) {
    fun toSManga() = SManga("/obra/$id", nome).apply {
        thumbnailUrl = coverUrl(id, imagem)
        description = descriptionMarkdown()
        genres = tags.map { it.nome }
        this.status = when (this@MangaDetailsDto.status?.lowercase()) {
            "em_lancamento" -> SManga.Status.ONGOING
            "finalizado" -> SManga.Status.COMPLETED
            "hiato" -> SManga.Status.ON_HIATUS
            "cancelado" -> SManga.Status.CANCELLED
            else -> SManga.Status.UNKNOWN
        }
    }

    fun descriptionMarkdown() = MarkdownDescription.Builder()
        .description(descricao)
        .altTitles(parseAltTitles(alternativeTitles), "Nomes alternativos")
        .build()

    fun toChapterList() = capitulos.map { it.toSChapter(aiWork) }.sortedByDescending(SChapter::number)

    @Serializable
    class TagDto(
        @SerialName("tag_nome") val nome: String,
    )

    @Serializable
    class ChapterDto(
        @SerialName("cap_id") private val id: Int,
        @SerialName("cap_nome") private val nome: String,
        @SerialName("cap_ia") private val aiChapter: Boolean = false,
        @SerialName("cap_num") private val num: Double,
        @SerialName("cap_lancado_em") private val lancadoEm: String?,
        @SerialName("cap_criado_em") private val criadoEm: String?,
    ) {
        fun displayName(aiWork: Boolean) = if (aiWork || aiChapter) "$nome [IA]" else nome

        fun toSChapter(aiWork: Boolean) = SChapter("/capitulo/$id", displayName(aiWork)).apply {
            number = num
            dateUpload = Instant.tryParse(lancadoEm ?: criadoEm)
        }
    }
}

@Serializable
class ChapterDetailsDto(
    @SerialName("cap_tipo") private val tipo: String?,
    @SerialName("cap_conteudo_texto") private val texto: String?,
    @SerialName("cap_uuid") private val uuid: String?,
    @SerialName("cap_num") private val num: Double,
    @SerialName("obr_id") private val mangaId: Int,
) {
    fun textPages(): List<Page>? {
        if (!tipo.equals("markdown", ignoreCase = true)) return null
        if (texto.isNullOrBlank()) return emptyList()
        return listOf(Page(0, imageUrl = "text://$texto"))
    }

    val pageListUrl get() = uuid?.takeIf { it.isNotBlank() }?.let {
        "$CDN_URL/obras/$mangaId/capitulos/${num.toString().removeSuffix(".0")}/$it.json"
    }
}

@Serializable
class PageDto(
    val ordem: Int,
    @SerialName("url") private val path: String,
) {
    val imageUrl get() = path.trim().takeIf { it.isNotEmpty() }?.let {
        if (it.startsWith("https://") || it.startsWith("http://")) it else "$CDN_URL/${it.trimStart('/')}"
    }
}

fun List<PageDto>.toPageList() = sortedBy(PageDto::ordem).mapNotNull(PageDto::imageUrl).mapIndexed { index, url -> Page(index, imageUrl = url) }

// The site often sends the list serialized into a string, sometimes more than once, with "null" as a placeholder.
fun parseAltTitles(element: JsonElement?): List<String> = when (element) {
    is JsonArray -> element.flatMap(::parseAltTitles)
    is JsonPrimitive -> if (element.isString) unwrapTitle(element.content) else emptyList()
    else -> emptyList()
}

private fun unwrapTitle(text: String): List<String> {
    val title = text.trim()
    if (title.isEmpty() || title.equals("null", ignoreCase = true)) return emptyList()
    if (!title.startsWith('[')) return listOf(title)
    return try {
        parseAltTitles(title.parseAs<JsonElement>())
    } catch (_: SerializationException) {
        listOf(title)
    }
}
