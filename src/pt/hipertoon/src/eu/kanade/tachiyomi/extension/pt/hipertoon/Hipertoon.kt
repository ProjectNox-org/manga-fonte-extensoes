package eu.kanade.tachiyomi.extension.pt.hipertoon

import eu.kanade.tachiyomi.multisrc.hiper.Hiper
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.SManga
import keiyoushi.utils.get
import keiyoushi.utils.parseAs
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl

@Source
abstract class Hipertoon : Hiper() {

    // O site não usa search.query para as abas iniciais: "Em Alta" vem de
    // recommendations.trending (janela diária) e "Recentes" de recommendations.latestChapters
    // (ordem por data de publicação do capítulo). search.query/sort=popular ordena por views
    // acumuladas e sort=recent mistura obras recém-adicionadas, o que causava a divergência.

    private val maxRating: String
        get() = preferences.getString(MAX_RATING_PREF, MAX_RATING_DEFAULT) ?: MAX_RATING_DEFAULT

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val items = feed<TrendingDto>(TRENDING, page, TRENDING_LIMIT) { put("period", "day") }
        return MangasPage(items.map { it.toSManga(mangaPath) }, items.size >= TRENDING_LIMIT)
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val items = feed<LatestDto>(LATEST, page, LATEST_LIMIT) { put("seriesType", "all") }
        return MangasPage(items.map { it.toSManga(mangaPath) }, items.size >= LATEST_LIMIT)
    }

    private suspend inline fun <reified T> feed(
        procedure: String,
        page: Int,
        limit: Int,
        noinline body: JsonObjectBuilder.() -> Unit,
    ): List<T> {
        val input = buildJsonObject {
            put(
                "json",
                buildJsonObject {
                    put("limit", limit)
                    put("page", page)
                    put("maxRating", maxRating)
                    body()
                },
            )
        }
        val url = "$baseUrl/api/trpc/$procedure".toHttpUrl().newBuilder()
            .addQueryParameter("input", input.toString())
            .build()
        return client.get(url, Fetch.XHR).parseAs<JsonElement>()["result"]["data"]["json"]!!.parseAs()
    }

    @Serializable
    private class TrendingDto(
        val id: Long,
        val slug: String,
        val title: String,
        val coverUrl: String? = null,
        val status: String? = null,
    ) {
        fun toSManga(mangaPath: String) = SManga.create().fill(id, slug, title, coverUrl, status, mangaPath)
    }

    @Serializable
    private class LatestDto(
        val seriesId: Long,
        val seriesSlug: String,
        val seriesTitle: String,
        val seriesCoverUrl: String? = null,
        val seriesStatus: String? = null,
    ) {
        fun toSManga(mangaPath: String) = SManga.create().fill(seriesId, seriesSlug, seriesTitle, seriesCoverUrl, seriesStatus, mangaPath)
    }

    companion object {
        private const val TRENDING = "recommendations.trending"
        private const val LATEST = "recommendations.latestChapters"
        private const val TRENDING_LIMIT = 20
        private const val LATEST_LIMIT = 40
        private const val MAX_RATING_PREF = "MAX_RATING"
        private const val MAX_RATING_DEFAULT = "pornographic"
    }
}

private fun SManga.fill(
    id: Long,
    slug: String,
    title: String,
    cover: String?,
    status: String?,
    mangaPath: String,
) = apply {
    this.title = title
    thumbnailUrl = cover
    this.status = when (status?.lowercase()) {
        "ongoing", "releasing" -> SManga.Status.ONGOING
        "hiatus" -> SManga.Status.ON_HIATUS
        "cancelled" -> SManga.Status.CANCELLED
        "completed" -> SManga.Status.COMPLETED
        else -> SManga.Status.UNKNOWN
    }
    url = "/$mangaPath/$slug"
    memo = buildJsonObject { put("mangaId", id) }
}
