package eu.kanade.tachiyomi.extension.pt.projectnox

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
class NoxCapabilitiesDto(
    val ok: Boolean = false,
    @SerialName("api_version") val apiVersion: String = "v1",
    val features: NoxCapabilitiesFeaturesDto? = null,
    @SerialName("xp_policy") val xpPolicy: NoxXpPolicyDto? = null,
)

@Serializable
class NoxCapabilitiesFeaturesDto(
    @SerialName("catalog_modes") val catalogModes: List<String> = emptyList(),
    @SerialName("releases_timeline") val releasesTimeline: Boolean = true,
    @SerialName("dynamic_tags") val dynamicTags: Boolean = true,
    @SerialName("profile_cosmetics") val profileCosmetics: Boolean = true,
    val ranking: Boolean = true,
    val achievements: Boolean = true,
    @SerialName("progress_sync") val progressSync: Boolean = true,
    @SerialName("xp_for_mihon_extension") val xpForMihonExtension: Boolean = false,
)

@Serializable
class NoxXpPolicyDto(
    @SerialName("mihon_extension_eligible") val mihonExtensionEligible: Boolean = false,
    val reason: String = "",
)

@Serializable
class NoxDeviceAuthInitRequestDto(
    @SerialName("code_challenge") val codeChallenge: String,
    @SerialName("code_challenge_method") val codeChallengeMethod: String = "S256",
    @SerialName("device_name") val deviceName: String,
    @SerialName("client_kind") val clientKind: String = "mihon_extension",
    val scopes: List<String> = listOf("catalog:read", "profile:read", "progress:sync", "adult:check"),
)

@Serializable
class NoxDeviceAuthInitResponseDto(
    @SerialName("device_code") val deviceCode: String = "",
    @SerialName("user_code") val userCode: String = "",
    @SerialName("verification_uri") val verificationUri: String = "",
    @SerialName("verification_uri_complete") val verificationUriComplete: String = "",
    @SerialName("expires_in") val expiresIn: Int = 600,
    val interval: Int = 3,
    val error: String = "",
)

@Serializable
class NoxTokenExchangeRequestDto(
    @SerialName("grant_type") val grantType: String = "urn:ietf:params:oauth:grant-type:device_code",
    @SerialName("device_code") val deviceCode: String,
    @SerialName("code_verifier") val codeVerifier: String,
)

@Serializable
class NoxDirectLoginRequestDto(
    val identifier: String,
    val password: String,
    @SerialName("totp_code") val totpCode: String? = null,
    @SerialName("device_name") val deviceName: String,
    @SerialName("client_kind") val clientKind: String = "mihon_extension",
)

@Serializable
class NoxRecoverRequestDto(
    val identifier: String,
)

@Serializable
class NoxRecoverResponseDto(
    val ok: Boolean = false,
    val message: String = "",
    val error: String = "",
)

@Serializable
class NoxRefreshRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
class NoxTokenResponseDto(
    val ok: Boolean = false,
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 0L,
    @SerialName("expires_at") val expiresAt: String = "",
    val scopes: List<String> = emptyList(),
    @SerialName("requires_2fa") val requires2fa: Boolean = false,
    val error: String = "",
    val message: String = "",
)

@Serializable
class NoxMeResponseDto(
    val ok: Boolean = false,
    val user: NoxUserProfileDto? = null,
    val progression: NoxProgressionDto? = null,
    val ranking: NoxUserRankingDto? = null,
    val achievements: NoxUserAchievementsDto? = null,
    val stats: NoxUserStatsDto? = null,
    val preferences: NoxUserPreferencesDto? = null,
    val capabilities: NoxMeCapabilitiesDto? = null,
    val error: String = "",
)

@Serializable
class NoxImageCropDto(
    val x: Double = 50.0,
    val y: Double = 50.0,
    val zoom: Double = 1.0,
) {
    fun normalizedX(): Float = x.takeIf { it.isFinite() }?.toFloat()?.coerceIn(0f, 100f) ?: 50f
    fun normalizedY(): Float = y.takeIf { it.isFinite() }?.toFloat()?.coerceIn(0f, 100f) ?: 50f
    fun normalizedZoom(): Float = zoom.takeIf { it.isFinite() }?.toFloat()?.coerceIn(1f, 3f) ?: 1f
}

@Serializable
class NoxUserProfileDto(
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    val bio: String? = null,
    @SerialName("profile_url") val profileUrl: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_crop") val avatarCrop: NoxImageCropDto? = null,
    @SerialName("banner_url") val bannerUrl: String? = null,
    @SerialName("banner_crop") val bannerCrop: NoxImageCropDto? = null,
    @SerialName("banner_name") val bannerName: String? = null,
    @SerialName("avatar_frame") val avatarFrame: NoxAvatarFrameDto? = null,
    @SerialName("name_color") val nameColor: String? = null,
    @SerialName("equipped_title") val equippedTitle: String? = null,
    val badge: NoxBadgeDto? = null,
)

@Serializable
class NoxAvatarFrameDto(
    val id: String = "",
    val name: String? = null,
    val color: String? = null,
)

@Serializable
class NoxBadgeDto(
    val id: String = "",
    val icon: String = "",
    val title: String = "",
)

@Serializable
class NoxProgressionDto(
    val level: Int = 1,
    @SerialName("next_level") val nextLevel: Int = 2,
    val xp: Long = 0L,
    @SerialName("season_xp") val seasonXp: Long = 0L,
    @SerialName("lifetime_xp") val lifetimeXp: Long = 0L,
    @SerialName("progress_percent") val progressPercent: Int = 0,
    @SerialName("xp_needed_for_next") val xpNeededForNext: Long = 0L,
    @SerialName("current_title") val currentTitle: String = "",
    @SerialName("next_title") val nextTitle: String? = null,
)

@Serializable
class NoxUserRankingDto(
    val position: Int? = null,
    val season: NoxSeasonDto? = null,
)

@Serializable
class NoxSeasonDto(
    val id: String = "",
    val name: String = "",
    val number: Int = 1,
    @SerialName("ends_at") val endsAt: String? = null,
)

@Serializable
class NoxAchievementDto(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val rarity: String = "",
    @SerialName("xp_reward") val xpReward: Int = 0,
)

@Serializable
class NoxUserAchievementsDto(
    @SerialName("unlocked_count") val unlockedCount: Int = 0,
    @SerialName("total_active") val totalActive: Int = 0,
    val recent: List<NoxAchievementDto> = emptyList(),
)

@Serializable
class NoxUserStatsDto(
    @SerialName("chapters_read") val chaptersRead: Int = 0,
    @SerialName("works_read") val worksRead: Int = 0,
    val favorites: Int = 0,
)

@Serializable
class NoxUserPreferencesDto(
    @SerialName("age_status") val ageStatus: String = "UNKNOWN",
    @SerialName("adult_allowed") val adultAllowed: Boolean = false,
    @SerialName("blur_nsfw") val blurNsfw: Boolean = true,
)

@Serializable
class NoxMeCapabilitiesDto(
    @SerialName("xp_eligible") val xpEligible: Boolean = false,
    @SerialName("xp_reason") val xpReason: String = "",
    @SerialName("progress_sync") val progressSync: Boolean = true,
)

@Serializable
class NoxLegacyTokenProfileDto(
    val ok: Boolean = false,
    val authenticated: Boolean = false,
    val user: NoxLegacyUserDto? = null,
    @SerialName("age_status") val ageStatus: String = "UNKNOWN",
)

@Serializable
class NoxLegacyUserDto(
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String? = null,
    val xp: Long = 0L,
    @SerialName("season_xp") val seasonXp: Long = 0L,
    @SerialName("lifetime_xp") val lifetimeXp: Long = 0L,
    @SerialName("avatar_id") val avatarId: String? = null,
    @SerialName("banner_id") val bannerId: String? = null,
)

@Serializable
class NoxRankingResponseDto(
    val ok: Boolean = false,
    val season: NoxSeasonDto? = null,
    val page: Int = 1,
    @SerialName("total_pages") val totalPages: Int = 1,
    @SerialName("total_members") val totalMembers: Int = 0,
    val members: List<NoxRankingEntryDto> = emptyList(),
    val me: NoxRankingMeDto? = null,
)

@Serializable
class NoxRankingEntryDto(
    val rank: Int = 0,
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("season_xp") val seasonXp: Long = 0L,
    val level: Int = 1,
    val title: String = "",
    val badge: String = "",
)

@Serializable
class NoxRankingMeDto(
    val rank: Int = 0,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("season_xp") val seasonXp: Long = 0L,
    val level: Int = 1,
    val title: String = "",
    @SerialName("progress_percent") val progressPercent: Int = 0,
)

@Serializable
class NoxCatalogV1ResponseDto(
    val ok: Boolean = false,
    @SerialName("has_more") val hasMore: Boolean = false,
    val works: List<NoxWorkSummaryDto> = emptyList(),
    val error: String = "",
)

@Serializable
class NoxLegacyWorksResponseDto(
    val works: List<NoxWorkSummaryDto> = emptyList(),
    @SerialName("hasMore") val hasMore: Boolean = false,
    val total: Int = 0,
    val data: List<NoxWorkSummaryDto> = emptyList(),
)

@Serializable
class NoxReleasesV1ResponseDto(
    val ok: Boolean = false,
    val works: List<NoxWorkSummaryDto> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
    @SerialName("next_cursor_time") val nextCursorTime: String? = null,
    @SerialName("next_cursor_id") val nextCursorId: String? = null,
)

@Serializable
class NoxLegacyReleaseWorkDto(
    val workSlug: String = "",
    val workTitle: String = "",
    val coverId: String? = null,
    val kind: String? = null,
    val isAdult: Boolean = false,
    val latestPublishedAt: String? = null,
)

@Serializable
class NoxLegacyReleasesResponseDto(
    val releases: List<NoxLegacyReleaseWorkDto> = emptyList(),
    val hasMore: Boolean = false,
    val nextCursorTime: String? = null,
    val nextCursorId: String? = null,
)

@Serializable
class NoxWorkSummaryDto(
    val id: String = "",
    val title: String = "",
    @SerialName("alternative_titles") val alternativeTitles: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val slug: String = "",
    val kind: String? = null,
    val status: String? = null,
    val year: Int? = null,
    @SerialName("age_rating") val ageRating: Int? = null,
    @SerialName("content_rating") val contentRating: String? = null,
    @SerialName("is_adult") val isAdult: Boolean = false,
    val author: String? = null,
    val artist: String? = null,
    val synopsis: String? = null,
    val description: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("cover_id") val coverId: String? = null,
) {
    fun toSManga(baseUrl: String): SManga = SManga(
        url = "/obra/$slug",
        title = this@NoxWorkSummaryDto.title,
    ).apply {
        thumbnailUrl = resolveNoxCoverUrl(baseUrl, coverUrl, coverId, width = 325)
        author = this@NoxWorkSummaryDto.author?.takeIf { it.isNotBlank() }
        artist = this@NoxWorkSummaryDto.artist?.takeIf { it.isNotBlank() }
        status = mapWorkStatus(this@NoxWorkSummaryDto.status)
        description = buildWorkDescription(
            synopsis = synopsis ?: this@NoxWorkSummaryDto.description,
            aliases = alternativeTitles.ifEmpty { aliases },
            kind = kind,
            ageRating = ageRating,
            contentRating = this@NoxWorkSummaryDto.contentRating,
            isAdult = isAdult,
            scanNames = emptyList(),
        )
        genre = listOfNotNull(
            formatKindLabel(kind),
            if (isAdult || this@NoxWorkSummaryDto.contentRating.equals("ADULT_18", ignoreCase = true) || (ageRating ?: 0) >= 18) "+18" else null,
        ).distinct().joinToString(", ").ifBlank { null }
    }
}

@Serializable
class NoxWorkDetailResponseDto(
    val ok: Boolean = true,
    val id: String = "",
    val slug: String = "",
    val title: String = "",
    @SerialName("alternative_titles") val alternativeTitles: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val kind: String? = null,
    val status: String? = null,
    val year: Int? = null,
    @SerialName("age_rating") val ageRating: Int? = null,
    @SerialName("content_rating") val contentRating: String? = null,
    @SerialName("is_adult") val isAdult: Boolean = false,
    val synopsis: String? = null,
    val description: String? = null,
    val author: String? = null,
    val artist: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("cover_id") val coverId: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<NoxTagDto> = emptyList(),
    val chapters: List<NoxChapterDto> = emptyList(),
) {
    fun toSManga(baseUrl: String): SManga = SManga(
        url = "/obra/$slug",
        title = this@NoxWorkDetailResponseDto.title,
    ).apply {
        thumbnailUrl = resolveNoxCoverUrl(baseUrl, coverUrl, coverId, width = 650)
        author = this@NoxWorkDetailResponseDto.author?.takeIf { it.isNotBlank() }
        artist = this@NoxWorkDetailResponseDto.artist?.takeIf { it.isNotBlank() }
        status = mapWorkStatus(this@NoxWorkDetailResponseDto.status)

        val scanNames = chapters.flatMap { it.scanNames }.distinct()
        description = buildWorkDescription(
            synopsis = synopsis ?: this@NoxWorkDetailResponseDto.description,
            aliases = alternativeTitles.ifEmpty { aliases },
            kind = kind,
            ageRating = ageRating,
            contentRating = this@NoxWorkDetailResponseDto.contentRating,
            isAdult = isAdult,
            scanNames = scanNames,
        )

        val genreItems = mutableListOf<String>()
        formatKindLabel(kind)?.let { genreItems += it }
        if (isAdult || this@NoxWorkDetailResponseDto.contentRating.equals("ADULT_18", ignoreCase = true) || (ageRating ?: 0) >= 18) {
            genreItems += "+18"
        }
        tags.mapTo(genreItems) { it.name }
        genreItems.addAll(this@NoxWorkDetailResponseDto.genres)
        genre = genreItems.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifBlank { null }
    }
}

@Serializable
class NoxChapterDto(
    val id: String = "",
    val number: Double? = null,
    @SerialName("display_number") val displayNumber: String? = null,
    @SerialName("canonical_chapter_key") val canonicalChapterKey: String? = null,
    @SerialName("chapter_order_key") val chapterOrderKey: String? = null,
    @SerialName("chapter_kind") val chapterKind: String? = null,
    val edition: String? = null,
    val language: String? = null,
    val title: String? = null,
    @SerialName("scan_names") val scanNames: List<String> = emptyList(),
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
) {
    fun toSChapter(workSlug: String): SChapter = SChapter(
        url = "$id|$workSlug",
        name = buildChapterTitle(),
    ).apply {
        chapterNumber = number?.toFloat() ?: -1f
        dateUpload = Instant.tryParse(publishedAt ?: createdAt)
        scanlator = scanNames
            .map { it.trim() }
            .filter { it.isNotEmpty() && !IGNORED_EDITIONS.contains(it.lowercase()) }
            .distinct()
            .joinToString(", ")
            .ifBlank { null }
    }

    private fun buildChapterTitle(): String {
        val rawDisplay = displayNumber?.trim().orEmpty()
        val numDisplay = when {
            rawDisplay.isNotEmpty() && NUMERIC_REGEX.matches(rawDisplay) -> rawDisplay.replace(',', '.')
            number != null -> formatNumber(number)
            else -> ""
        }
        val baseLabel = when {
            chapterKind.equals("PROLOGUE", ignoreCase = true) ||
                rawDisplay.equals("prólogo", ignoreCase = true) ||
                rawDisplay.equals("prologo", ignoreCase = true) ||
                rawDisplay.equals("prologue", ignoreCase = true) -> "Prólogo"
            chapterKind.equals("EPILOGUE", ignoreCase = true) ||
                rawDisplay.equals("epílogo", ignoreCase = true) ||
                rawDisplay.equals("epilogo", ignoreCase = true) ||
                rawDisplay.equals("epilogue", ignoreCase = true) -> "Epílogo"
            numDisplay.isNotEmpty() -> "Capítulo $numDisplay"
            rawDisplay.isNotEmpty() -> normalizeExplicitDisplay(rawDisplay)
            else -> "Capítulo Especial"
        }

        val cleanedTitle = cleanSubtitle(title, baseLabel, numDisplay)
        val editionTag = edition?.trim()
            ?.takeIf { it.isNotEmpty() && !IGNORED_EDITIONS.contains(it.lowercase()) }
            ?.let { " [$it]" }
            .orEmpty()

        return if (cleanedTitle.isNotEmpty()) {
            "$baseLabel - $cleanedTitle$editionTag"
        } else {
            "$baseLabel$editionTag"
        }
    }

    private fun formatNumber(value: Double): String = if (value % 1.0 == 0.0) {
        value.toInt().toString()
    } else {
        value.toBigDecimal().stripTrailingZeros().toPlainString()
    }

    private fun normalizeExplicitDisplay(raw: String): String {
        val m = CHAPTER_PREFIX_REGEX.matchEntire(raw) ?: return raw
        val n = m.groupValues[1].replace(',', '.')
        return "Capítulo $n"
    }

    private fun cleanSubtitle(rawTitle: String?, baseLabel: String, numDisplay: String): String {
        var sub = rawTitle?.trim().orEmpty()
        if (sub.isEmpty()) return ""
        sub = TRAILING_DEFAULT_REGEX.replace(sub, "").trim()
        if (sub.isEmpty()) return ""
        if (sub.equals(baseLabel, ignoreCase = true)) return ""
        if (numDisplay.isNotEmpty() && sub.equals(numDisplay, ignoreCase = true)) return ""

        val prefixMatch = CHAPTER_PREFIX_REGEX.matchEntire(sub)
        if (prefixMatch != null) {
            val capturedNum = prefixMatch.groupValues[1].replace(',', '.')
            if (numDisplay.isEmpty() || numericEqual(capturedNum, numDisplay)) return ""
        }

        val dashSplit = TITLE_WITH_PREFIX_SPLIT_REGEX.matchEntire(sub)
        if (dashSplit != null) {
            val leftPart = dashSplit.groupValues[1].trim()
            val rightPart = dashSplit.groupValues[2].trim()
            if (leftPart.equals(baseLabel, ignoreCase = true) || CHAPTER_PREFIX_REGEX.matches(leftPart)) {
                return rightPart
            }
        }
        return sub
    }

    private fun numericEqual(a: String, b: String): Boolean {
        val da = a.toDoubleOrNull()
        val db = b.toDoubleOrNull()
        return if (da != null && db != null) da == db else a.equals(b, ignoreCase = true)
    }

    companion object {
        private val IGNORED_EDITIONS = setOf(
            "default",
            "normal",
            "standard",
            "padrao",
            "padrão",
            "principal",
            "regular",
        )
        private val NUMERIC_REGEX = Regex("^\\d+(?:[.,]\\d+)?$")
        private val CHAPTER_PREFIX_REGEX = Regex(
            "^(?:cap(?:[ií]tulo)?|ch(?:apter)?)\\.?\\s*0*(\\d+(?:[.,]\\d+)?)$",
            RegexOption.IGNORE_CASE,
        )
        private val TITLE_WITH_PREFIX_SPLIT_REGEX = Regex("^(.+?)\\s*[-:—]\\s*(.+)$")
        private val TRAILING_DEFAULT_REGEX = Regex(
            "\\s*(?:\\[|\\()(?:default|padrao|padrão)(?:\\]|\\))$",
            RegexOption.IGNORE_CASE,
        )
    }
}

@Serializable
class NoxChapterPagesResponseDto(
    @SerialName("chapter_id") val chapterId: String = "",
    val pages: List<NoxPageDto> = emptyList(),
)

@Serializable
class NoxPageDto(
    val index: Int = 0,
    val position: Int = 0,
    @SerialName("media_id") val mediaId: String = "",
    val url: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val mime: String? = null,
)

fun resolveNoxCoverUrl(baseUrl: String, url: String?, mediaId: String?, width: Int = 325): String? {
    val resolved = resolveNoxImageUrl(baseUrl, url, mediaId) ?: return null
    val hasVariant = resolved.contains("w=") || resolved.contains("poster=") || resolved.contains("size=")
    if (hasVariant || !resolved.contains("/media/")) return resolved
    val sep = if (resolved.contains("?")) "&" else "?"
    return "$resolved${sep}v=4&w=$width&poster=1"
}

fun resolveNoxImageUrl(baseUrl: String, url: String?, mediaId: String?): String? {
    val cleanBase = baseUrl.trimEnd('/')
    val candidate = url?.trim().takeIf { !it.isNullOrEmpty() }
        ?: mediaId?.trim()?.takeIf { it.isNotEmpty() }?.let { "/midia/$it" }
        ?: return null
    return when {
        candidate.startsWith("https://") || candidate.startsWith("http://") -> candidate
        candidate.startsWith("/") -> "$cleanBase$candidate"
        else -> "$cleanBase/$candidate"
    }
}

fun formatKindLabel(kind: String?): String? = when (kind?.uppercase()) {
    "MANGA" -> "Mangá"
    "MANHWA" -> "Manhwa"
    "MANHUA" -> "Manhua"
    "WEBTOON" -> "Webtoon"
    "ONE_SHOT" -> "One-shot"
    "DOUJINSHI" -> "Doujinshi"
    "COMIC" -> "Comic"
    "OTHER", "NOVEL" -> "Novel / Outro"
    else -> null
}

fun mapWorkStatus(status: String?): SManga.Status = when (status?.uppercase()) {
    "ONGOING", "EM_LANCAMENTO", "RELEASING" -> SManga.Status.ONGOING
    "COMPLETED", "CONCLUIDO", "FINISHED" -> SManga.Status.COMPLETED
    "HIATUS", "EM_HIATO" -> SManga.Status.ON_HIATUS
    "CANCELLED", "CANCELADO", "DROPPED" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}

private fun buildWorkDescription(
    synopsis: String?,
    aliases: List<String>,
    kind: String?,
    ageRating: Int?,
    contentRating: String?,
    isAdult: Boolean,
    scanNames: List<String>,
): String {
    val parts = mutableListOf<String>()
    val cleanSynopsis = synopsis?.trim().orEmpty()
    if (cleanSynopsis.isNotEmpty()) {
        parts += cleanSynopsis
    }
    val metaLines = mutableListOf<String>()
    formatKindLabel(kind)?.let { metaLines += "Tipo: $it" }
    val ratingText = when {
        ageRating != null && ageRating >= 18 -> "+18 (Conteúdo adulto)"
        ageRating != null && ageRating > 0 -> "$ageRating+"
        isAdult || contentRating.equals("ADULT_18", ignoreCase = true) -> "+18 (Conteúdo adulto)"
        contentRating.equals("SUGGESTIVE", ignoreCase = true) -> "16+ (Sugestivo)"
        else -> null
    }
    ratingText?.let { metaLines += "Classificação: $it" }
    val cleanAliases = aliases.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (cleanAliases.isNotEmpty()) {
        metaLines += "Títulos alternativos: ${cleanAliases.joinToString(", ")}"
    }
    if (scanNames.isNotEmpty()) {
        metaLines += "Scans: ${scanNames.joinToString(", ")}"
    }
    if (metaLines.isNotEmpty()) {
        parts += metaLines.joinToString("\n")
    }
    return parts.joinToString("\n\n")
}
