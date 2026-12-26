package eu.kanade.tachiyomi.extension.all.miauscan

import org.junit.Assert.assertEquals
import org.junit.Test

class MiauScanTest {

    private val baseUrl = "https://leer.lectovela.com"

    @Test
    fun rewritesLegacyMiauScansHostsPreservingPathQueryAndFragment() {
        assertEquals(
            "https://leer.lectovela.com/wp-content/uploads/2023/03/00-24.png",
            MiauScan.rewriteLegacyImageUrl(
                "http://miauscans.com/wp-content/uploads/2023/03/00-24.png",
                baseUrl,
            ),
        )
        assertEquals(
            "https://leer.lectovela.com/wp-content/uploads/2023/03/01-246.jpg",
            MiauScan.rewriteLegacyImageUrl(
                "https://miauscans.com/wp-content/uploads/2023/03/01-246.jpg",
                baseUrl,
            ),
        )
        assertEquals(
            "https://leer.lectovela.com/wp-content/uploads/2023/03/02-156.jpg?v=1&lang=pt#p2",
            MiauScan.rewriteLegacyImageUrl(
                "http://www.miauscans.com/wp-content/uploads/2023/03/02-156.jpg?v=1&lang=pt#p2",
                baseUrl,
            ),
        )
        assertEquals(
            "https://leer.lectovela.com/wp-content/uploads/2023/03/00-24.png",
            MiauScan.rewriteLegacyImageUrl(
                "HTTP://WWW.MIAUSCANS.COM:8080/wp-content/uploads/2023/03/00-24.png",
                baseUrl,
            ),
        )
    }

    @Test
    fun leavesOtherHostsLookalikesAndNonUrlsUntouched() {
        val untouched = listOf(
            "https://leer.lectovela.com/wp-content/uploads/2024/07/01-21.jpg",
            "https://img3.1ikvisim.site/series/911794086489358338/1237687137793769473/01-Ca4FV4wf.webp",
            "http://miauscans.com.evil.com/wp-content/uploads/2023/03/00-24.png",
            "https://evil-miauscans.com/wp-content/uploads/2023/03/00-24.png",
            "https://sub.miauscans.com/wp-content/uploads/2023/03/00-24.png",
            "https://leer.lectovela.com/proxy?url=http://miauscans.com/wp-content/uploads/2023/03/00-24.png",
            "/wp-content/uploads/2023/03/00-24.png",
            "data:image/png;base64,AAAA",
            "",
        )

        for (url in untouched) {
            assertEquals(url, MiauScan.rewriteLegacyImageUrl(url, baseUrl))
        }
    }

    @Test
    fun preservesPortugueseFilterConstants() {
        assertEquals("307", MiauScan.PORTUGUESE_GENRE_ID)
        assertEquals("Title", "(Português) Title".replace(MiauScan.PORTUGUESE_SUFFIX, ""))
    }
}
