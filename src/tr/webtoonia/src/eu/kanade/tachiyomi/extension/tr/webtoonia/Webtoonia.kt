package eu.kanade.tachiyomi.extension.tr.webtoonia

import eu.kanade.tachiyomi.multisrc.madara.Madara
import keiyoushi.annotation.Source
import keiyoushi.source.model.Page
import org.jsoup.nodes.Document

@Source
abstract class Webtoonia : Madara() {
    override val chapterMode = ChapterMode.MangaAjax

    override fun parsePages(document: Document): List<Page> {
        if (document.selectFirst(".login-required") != null) {
            throw Exception("Okumak için WebView üzerinden giriş yapın")
        }
        return super.parsePages(document)
    }
}
