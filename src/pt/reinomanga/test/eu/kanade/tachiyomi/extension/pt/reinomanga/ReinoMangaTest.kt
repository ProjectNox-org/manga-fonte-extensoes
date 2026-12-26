package eu.kanade.tachiyomi.extension.pt.reinomanga

import keiyoushi.source.model.SManga
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReinoMangaTest {

    private val baseUrl = "https://reinomanga.com.br"
    private val mangaUrl = "/manga/o-lixo-da-familia-condal/"

    @Test
    fun parsesNewLayoutMangaDetails() {
        val html = """
            <html><body>
                <div class="ob-capa">
                    <img src="/media/mini/720/mangas/o-lixo-da-familia-condal/cover.jpg.webp">
                </div>
                <div class="ob-info">
                    <div class="ob-tags">
                        <span class="ob-tag ob-tag--rosa">Manhwa</span>
                        <span class="ob-tag ob-tag--verde">Em andamento</span>
                    </div>
                    <h1 class="ob-titulo">O Lixo Da Família Condal</h1>
                </div>
                <div data-abas>
                    <div id="painel-detalhes">
                        <h2 class="sr-only">Sinopse</h2>
                        <p class="ob-sinopse">Kim Roksu acorda como Cale Henituse.</p>
                        <div class="ob-generos">
                            <a href="/genero/acao/">Ação</a>
                            <a href="/genero/fantasia/">Fantasia</a>
                        </div>
                        <div class="ob-bloco">
                            <h2 class="ob-sub">Títulos alternativos</h2>
                            <p>Lout of Count's Family, TCF</p>
                        </div>
                    </div>
                </div>
                <aside class="ob-lado">
                    <div class="ob-caixa">
                        <dl class="ob-ficha">
                            <dt>Autor</dt><dd>Byeollarae, Ryeo-Han Yu</dd>
                            <dt>Artista</dt><dd>PAN4</dd>
                            <dt>Ano</dt><dd>2020</dd>
                            <dt>Tipo</dt><dd>Manhwa</dd>
                            <dt>Status</dt><dd>Em andamento</dd>
                        </dl>
                    </div>
                </aside>
            </body></html>
        """.trimIndent()

        val manga = Jsoup.parse(html, "$baseUrl$mangaUrl").toSManga(mangaUrl)

        assertEquals(mangaUrl, manga.url)
        assertEquals("O Lixo Da Família Condal", manga.title)
        assertEquals("$baseUrl/media/mini/720/mangas/o-lixo-da-familia-condal/cover.jpg.webp", manga.thumbnailUrl)
        assertEquals("Byeollarae, Ryeo-Han Yu", manga.author)
        assertEquals("PAN4", manga.artist)
        assertEquals("Ação, Fantasia", manga.genre)
        assertEquals(SManga.Status.ONGOING, manga.status)
        assertTrue(manga.description.orEmpty().contains("2020"))
        assertTrue(manga.description.orEmpty().contains("Manhwa"))
        assertTrue(manga.description.orEmpty().contains("Kim Roksu acorda como Cale Henituse."))
        assertTrue(manga.description.orEmpty().contains("Lout of Count's Family"))
    }

    @Test
    fun parsesLegacyLayoutMangaDetailsFallback() {
        val html = """
            <html><body>
                <aside>
                    <img src="/cover-legacy.webp">
                    <span class="bg-sakura-hot">Mangá</span>
                    <div class="flex-wrap"><span>Completo</span></div>
                </aside>
                <div data-abas>
                    <h1>Título Legado</h1>
                    <div id="painel-detalhes">
                        <dl>
                            <dt>Autor</dt><dd>Autor Legado</dd>
                            <dt>Artista</dt><dd>Artista Legado</dd>
                            <dt>Ano</dt><dd>2021</dd>
                        </dl>
                        <h2>Sinopse</h2>
                        <p>Sinopse legada.</p>
                    </div>
                </div>
            </body></html>
        """.trimIndent()

        val manga = Jsoup.parse(html, "$baseUrl/manga/legado/").toSManga("/manga/legado/")

        assertEquals("Título Legado", manga.title)
        assertEquals("$baseUrl/cover-legacy.webp", manga.thumbnailUrl)
        assertEquals("Autor Legado", manga.author)
        assertEquals("Artista Legado", manga.artist)
        assertEquals(SManga.Status.COMPLETED, manga.status)
        assertTrue(manga.description.orEmpty().contains("2021"))
        assertTrue(manga.description.orEmpty().contains("Mangá"))
        assertTrue(manga.description.orEmpty().contains("Sinopse legada."))
    }

    @Test
    fun parsesNewLayoutChaptersSkipsPlaceholderAndMergesExtra() {
        val mainHtml = """
            <html><body>
                <div class="cs-credito"><div class="cs-scan"><div class="cs-texto"><strong>Reino Scan</strong></div></div></div>
                <div id="painel-capitulos">
                    <ul>
                        <li class="cl-carregando" data-cl-pos="-1" data-cl-resto="$mangaUrl?so=capitulos">Carregando...</li>
                        <li data-cl-pos="139">
                            <a href="${mangaUrl}capitulo/capitulo-139/" class="cl">
                                <span class="cl-t">Capítulo 139</span>
                                <span class="cl-l">
                                    <time datetime="2026-11-18T10:45:43-03:00">1mes</time>
                                </span>
                            </a>
                        </li>
                        <li data-cl-pos="140">
                            <a href="${mangaUrl}capitulo/capitulo-140/" class="cl">
                                <span class="cl-t">Capítulo 140</span>
                                <span class="cl-l">
                                    <time datetime="2026-11-28T23:40:22-03:00">3sem</time>
                                </span>
                            </a>
                        </li>
                    </ul>
                </div>
            </body></html>
        """.trimIndent()
        val extraHtml = """
            <li>
                <a href="${mangaUrl}capitulo/capitulo-000/" class="cl">
                    <span class="cl-t">Capítulo 0</span>
                    <time datetime="2026-11-18T10:40:34-03:00">1mes</time>
                </a>
            </li>
            <li>
                <a href="${mangaUrl}capitulo/capitulo-139/" class="cl">
                    <span class="cl-t">Capítulo 139</span>
                </a>
            </li>
        """.trimIndent()

        val chapters = Jsoup.parse(mainHtml, "$baseUrl$mangaUrl")
            .toSChapters(Jsoup.parse(extraHtml, "$baseUrl$mangaUrl?so=capitulos"))

        assertEquals(
            listOf("Capítulo 140", "Capítulo 139", "Capítulo 0"),
            chapters.map { it.name },
        )
        assertEquals(
            listOf(
                "${mangaUrl}capitulo/capitulo-140/",
                "${mangaUrl}capitulo/capitulo-139/",
                "${mangaUrl}capitulo/capitulo-000/",
            ),
            chapters.map { it.url },
        )
        assertTrue(chapters.all { it.scanlator == "Reino Scan" })
        assertTrue(chapters[0].dateUpload > 0L)
    }

    @Test
    fun parsesLegacyLayoutChaptersFallback() {
        val html = """
            <html><body>
                <div id="painel-capitulos">
                    <ul>
                        <li>
                            <a href="/manga/legado/capitulo/1/">
                                <span class="truncate">Capítulo 1</span>
                                <time datetime="2026-01-01T00:00:00Z">hoje</time>
                            </a>
                        </li>
                        <li>
                            <a href="/manga/legado/capitulo/2/">
                                <span class="truncate">Capítulo 2</span>
                                <time datetime="2026-01-02T00:00:00Z">hoje</time>
                            </a>
                        </li>
                    </ul>
                </div>
            </body></html>
        """.trimIndent()

        val chapters = Jsoup.parse(html, "$baseUrl/manga/legado/").toSChapters()

        assertEquals(listOf("Capítulo 2", "Capítulo 1"), chapters.map { it.name })
    }
}
