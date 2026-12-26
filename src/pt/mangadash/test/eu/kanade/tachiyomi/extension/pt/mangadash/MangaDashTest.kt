package eu.kanade.tachiyomi.extension.pt.mangadash

import keiyoushi.network.rateLimit
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaDashTest {

    private val baseUrl = "https://mangadash.net"
    private val json = Json { ignoreUnknownKeys = true }

    private class CloudflareInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
    }

    @Test
    fun testApiHeadersSetAcceptOnlyForJsonCalls() {
        val baseBuilder = Headers.Builder()
            .set("Referer", "$baseUrl/")
            .set("User-Agent", "TestAgent")

        assertNull(baseBuilder.build()["Accept"])

        val apiHeaders = buildApiHeaders(
            Headers.Builder()
                .set("Referer", "$baseUrl/")
                .set("Accept", "text/html"),
        )
        assertEquals(listOf(API_ACCEPT_HEADER), apiHeaders.values("Accept"))
        assertEquals("$baseUrl/", apiHeaders["Referer"])
    }

    @Test
    fun testBuildLoginClientKeepsCloudflareAndRateLimitRemovesLoginInterceptor() {
        val loginInterceptor = Interceptor { chain -> chain.proceed(chain.request()) }
        val cloudflareInterceptor = CloudflareInterceptor()
        val cookieJar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            override fun loadForRequest(url: HttpUrl): List<Cookie> = emptyList()
        }

        val baseClient = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .rateLimit(2)
            .addInterceptor(loginInterceptor)
            .addInterceptor(cloudflareInterceptor)
            .build()

        val loginClient = buildLoginClient(baseClient, loginInterceptor)

        assertFalse(loginClient.interceptors.contains(loginInterceptor))
        assertTrue(loginClient.interceptors.any { it.javaClass.simpleName == "CloudflareInterceptor" })
        assertTrue(loginClient.networkInterceptors.any { it.javaClass.simpleName == "RateLimitInterceptor" })
        assertSame(cookieJar, loginClient.cookieJar)
        assertNotSame(baseClient.dispatcher, loginClient.dispatcher)
    }

    @Test
    fun testLoginRequestsAvoidJsonAcceptAndForceFreshGet() {
        val loginUrl = "$baseUrl/auth/login"
        val baseHeaders = Headers.Builder()
            .set("Referer", "$baseUrl/")
            .build()

        val getRequest = buildLoginGetRequest(loginUrl, baseHeaders)
        assertEquals("GET", getRequest.method)
        assertEquals(loginUrl, getRequest.url.toString())
        assertNull(getRequest.header("Accept"))
        assertNull(getRequest.header("Origin"))
        assertTrue(getRequest.cacheControl.noCache)

        val formBody = FormBody.Builder()
            .add("csrf_token", "token123")
            .add("login", "user@example.com")
            .add("password", "secret")
            .build()
        val postRequest = buildLoginPostRequest(loginUrl, baseHeaders, formBody)
        assertEquals("POST", postRequest.method)
        assertEquals(loginUrl, postRequest.url.toString())
        assertNull(postRequest.header("Accept"))
        assertNull(postRequest.header("Origin"))
        assertSame(formBody, postRequest.body)
    }

    @Test
    fun testPdfRequestOmitsOriginAndJsonAccept() {
        val pdfUrl = "$baseUrl/static/pdfs/chapter%201.pdf"
        val chapterUrl = "$baseUrl/manga/1-obra/capitulo-1"
        val baseHeaders = Headers.Builder()
            .set("Referer", "$baseUrl/")
            .build()

        val pdfRequest = buildPdfRequest(pdfUrl, baseHeaders, chapterUrl)
        assertEquals("GET", pdfRequest.method)
        assertEquals(pdfUrl, pdfRequest.url.toString())
        assertNull(pdfRequest.header("Origin"))
        assertNull(pdfRequest.header("Accept"))
    }

    @Test
    fun testDtoParsingAndOfflineLoginClientExecution() {
        val listJson = """
            {"items":[{"id":42,"slug":"obra-teste","nome":"Obra Teste","capa":"../img/cover.jpg"}],"pagination":{"has_next":true}}
        """.trimIndent()
        val listDto = json.decodeFromString<MangaListDto>(listJson)
        assertTrue(listDto.hasNext)
        assertEquals(1, listDto.items.size)
        val manga = listDto.items[0].toSManga(baseUrl)
        assertEquals("/manga/42-obra-teste", manga.url)
        assertEquals("$baseUrl/static/img/cover.jpg", manga.thumbnailUrl)

        val chapterJson = """{"pdf_url":"/static/ch1.pdf","isUserLoggedIn":false}"""
        val chapterDto = json.decodeFromString<ChapterDataDto>(chapterJson)
        assertEquals("/static/ch1.pdf", chapterDto.resolvedPdfUrl)
        assertFalse(chapterDto.userLoggedIn)

        val loginInterceptor = Interceptor { error("loginInterceptor must not run on loginClient") }
        val baseClient = OkHttpClient.Builder()
            .addInterceptor(loginInterceptor)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""<input name="csrf_token" value="abc">""".toResponseBody())
                    .build()
            }
            .build()

        val loginClient = buildLoginClient(baseClient, loginInterceptor)
        val response = loginClient.newCall(buildLoginGetRequest("$baseUrl/auth/login", Headers.Builder().build())).execute()
        response.use {
            assertEquals(200, it.code)
        }
    }
}
