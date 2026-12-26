package eu.kanade.tachiyomi.extension.pt.duoscans

import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistManga
import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaEntryDto
import keiyoushi.annotation.Source
import keiyoushi.source.model.SChapter
import org.jsoup.nodes.Document

@Source
abstract class DuoScans : ZeistManga() {

    // PopularPosts2 leaks chapter posts (e.g. "Ch 15"), so delegate Popular to the filtered series feed.
    override val supportsLatest = false

    override fun getChapterFeedUrl(doc: Document, mangaTitle: String): String = normalizeSeriesFeedUrl(
        super.getChapterFeedUrl(doc, mangaTitle),
        chapterCategory,
    )

    override suspend fun getChapterList(feedUrl: String, doc: Document?): List<SChapter> {
        val seriesFeedUrl = normalizeSeriesFeedUrl(feedUrl, chapterCategory)
        val allEntries = mutableListOf<ZeistMangaEntryDto>()

        // Blogger caps responses by byte size (~2 MB / 150 posts), so advance start-index until totalResults.
        do {
            val feed = fetchChapter(seriesFeedUrl, allEntries.size + 1, MAX_CHAPTER_RESULTS).feed
                ?: throw Exception("Failed to parse from chapter API")
            val entries = feed.entry.orEmpty()
            allEntries += entries
            val totalResults = feed.totalResults?.t?.toIntOrNull() ?: 0
        } while (entries.isNotEmpty() && allEntries.size < totalResults)

        return allEntries
            .filter { entry ->
                isDuoScansChapterEntry(entry.category.orEmpty().map { it.term }, chapterCategory)
            }
            .map { entry ->
                entry.toSChapter(
                    baseUrl,
                    parseDate(entry.getPublishedDate() ?: entry.getUpdatedDate()),
                )
            }
    }

    companion object {
        private const val MAX_CHAPTER_RESULTS = 150
        private val SERIES_CATEGORIES = setOf(
            "Series",
            "Manga",
            "Manhwa",
            "Manhua",
            "Doujinshi",
            "Web Novel (JP)",
            "Web Novel (KR)",
            "Web Novel (CN)",
        )

        internal fun normalizeSeriesFeedUrl(feedUrl: String, chapterCategory: String): String = feedUrl.replaceFirst("/-/$chapterCategory/", "/-/")

        internal fun isDuoScansChapterEntry(
            categories: List<String>,
            chapterCategory: String = "Chapter",
        ): Boolean {
            if (categories.any { it in SERIES_CATEGORIES }) return false
            return chapterCategory in categories || "Project" in categories
        }
    }
}
