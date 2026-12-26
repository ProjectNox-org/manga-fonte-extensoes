package eu.kanade.tachiyomi.extension.pt.mrtenzus

import eu.kanade.tachiyomi.multisrc.madara.Madara
import eu.kanade.tachiyomi.multisrc.madara.MadaraBase.ChapterMode
import keiyoushi.annotation.Source
import keiyoushi.network.rateLimit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MRTenzus : Madara() {
    override val chapterMode = ChapterMode.MangaAjax
    override val chapterDateFormat = DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.ROOT)
    override val sendViewCount get() = false

    override fun OkHttpClient.Builder.configureClient() = rateLimit(1, 2.seconds, shouldLimit = ::shouldRateLimitMRTenzus)
}

internal fun shouldRateLimitMRTenzus(url: HttpUrl): Boolean = !url.encodedPath.startsWith("/wp-content/uploads/")
