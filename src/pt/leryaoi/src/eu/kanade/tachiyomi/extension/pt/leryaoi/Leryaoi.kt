package eu.kanade.tachiyomi.extension.pt.leryaoi

import eu.kanade.tachiyomi.multisrc.madara.MadaraNoAjax
import eu.kanade.tachiyomi.network.HttpException
import keiyoushi.annotation.Source
import keiyoushi.network.rateLimit
import keiyoushi.source.model.MangasPage
import okhttp3.OkHttpClient
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class Leryaoi : MadaraNoAjax() {

    override val mangaSubString = "bl"
    override val genreDirectory = "genero"

    // admin-ajax.php (madara_load_more) returns 403; chapter lists are complete inline on each work page.
    override val chapterMode = ChapterMode.MangaPage

    // Skip RSS/HEAD post-id lookups on search so htmlSearch uses clean /bl/<slug>/ URLs and preserves pagination.
    override val supportsPostId = false
    override val sendViewCount = false

    // Default div.genres is empty on this theme; genres are exposed in header/footer links pointing to /genero/.
    override val filterGenresSelector = "header, footer"

    override val mangaDetailsSelectorStatus = "div.post-status .summary-heading:contains(Status) + .summary-content"
    override val chapterDateFormat = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("pt-BR"))

    override suspend fun archivePage(page: Int, order: String, path: String, query: String): MangasPage = try {
        super.archivePage(page, order, path, query)
    } catch (e: HttpException) {
        // WordPress taxonomy archives with ?s= may render a next-page link that returns 404 past the filtered page count.
        if (e.code == 404 && page > 1) MangasPage(emptyList(), false) else throw e
    }

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2) {
        it.host == "leryaoi.net" && !it.encodedPath.startsWith("/wp-content/uploads/")
    }
}
