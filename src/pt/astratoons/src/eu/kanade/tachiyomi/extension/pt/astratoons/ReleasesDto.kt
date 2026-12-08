package eu.kanade.tachiyomi.extension.pt.astratoons

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class ReleasesDto(
    val html: String,
    @SerialName("has_next") val hasNext: Boolean,
)
