package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import com.sun.net.httpserver.HttpServer
import keiyoushi.source.model.Page
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AntiBlockHardeningTest {

    private val permanentBanHtml = """
        <main>
          <em>SISTEMA ANTIFRAUDE — 3X YAOI</em>
          <h1>ACESSO PERMANENTEMENTE BANIDO.</h1>
          <ul><li><b>Penalidade:</b> Conexão residencial incluída permanentemente na lista de bloqueio.</li></ul>
        </main>
    """.trimIndent()

    private val wafBlockHtml = """
        <html><head><title>Attention Required! | Cloudflare</title></head>
        <body><h1>Sorry, you have been blocked</h1><p>You are unable to access 3xyaoi.com</p></body></html>
    """.trimIndent()

    @Test fun detectsPermanentBanAndNeverTreatsHardBlocksAsRetryableChallenge() {
        assertTrue(isPermanentBanBody(permanentBanHtml))
        assertFalse(isCloudflareChallengeBody(permanentBanHtml))
        val banDoc = Jsoup.parse(permanentBanHtml, "https://3xyaoi.com/")
        assertTrue(banDoc.isPermanentBan())
        assertFalse(banDoc.isCloudflareChallenge())

        assertTrue(isCloudflareWafBlockBody(wafBlockHtml))
        assertFalse(isCloudflareChallengeBody(wafBlockHtml))
        assertFalse(Jsoup.parse(wafBlockHtml).isCloudflareChallenge())

        assertTrue(isSiteRestrictedBody("<html><body>PROTEÇÃO 3X YAOI - Acesso Restrito</body></html>"))
        assertFalse(Jsoup.parse("<html><body>Acesso Restrito</body></html>").isCloudflareChallenge())

        // Permanent ban takes precedence even on WebView < 142
        assertEquals(
            SITE_PERMANENT_BAN,
            classifyClearanceBlock(ClearanceProbeState(permanentBan = true), originMatchedHeaderSupported = false),
        )
        assertEquals(
            WEBVIEW_UPDATE_REQUIRED,
            classifyClearanceBlock(ClearanceProbeState(wafBlocked = true), originMatchedHeaderSupported = false),
        )
        assertEquals(
            CLOUDFLARE_WAF_BLOCKED,
            classifyClearanceBlock(ClearanceProbeState(wafBlocked = true), originMatchedHeaderSupported = true),
        )

        // Only solvable Cloudflare challenge/timeout errors are retryable
        assertTrue(isRetryableCloudflareError(IOException(CLOUDFLARE_BLOCKED)))
        assertTrue(isRetryableCloudflareError(IOException("wrapped", IOException(CLOUDFLARE_BLOCKED))))
        assertFalse(isRetryableCloudflareError(IOException(SITE_PERMANENT_BAN)))
        assertFalse(isRetryableCloudflareError(IOException(CLOUDFLARE_WAF_BLOCKED)))
        assertFalse(isRetryableCloudflareError(IOException(SITE_RESTRICTED)))
        assertFalse(isRetryableCloudflareError(IOException(RATE_LIMITED)))
        assertFalse(isRetryableCloudflareError(IOException(WEBVIEW_UPDATE_REQUIRED)))
    }

    @Test fun enforcesCleanBrowserHeadersAndNoGlobalOriginMatchedXrw() {
        val req = buildImageRequest(
            Page(0, "https://3xyaoi.com/bl/work/cap-1/", "https://3xyaoi.com/WP-manga/data/1.webp"),
            "Mozilla/5.0 (Linux; Android 13; K) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
        )
        assertNull(req.header("X-Requested-With"))

        assertEquals(
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            sanitizeBrowserUserAgent(
                "Mozilla/5.0 (Linux; Android 13; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36",
            ),
        )

        fun codeOnly(path: String): String = File(path).readLines()
            .filterNot { line -> line.trimStart().let { it.startsWith("*") || it.startsWith("//") || it.startsWith("/*") } }
            .joinToString("\n")
        val clearanceCode = codeOnly("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi/CloudflareClearance.kt")
        val fallbackCode = codeOnly("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi/WebViewReaderFallback.kt")
        assertFalse("CloudflareClearance must not poison global WebView profile", clearanceCode.contains("setOriginMatchedHeader("))
        assertFalse("WebViewReaderFallback must not poison global WebView profile", fallbackCode.contains("setOriginMatchedHeader("))
    }

    @Test fun circuitBreakerStopsTwentyConcurrentRequestsOnPermanentBanWithZeroRetries() {
        runHardBlockBurstTest(permanentBanHtml, SITE_PERMANENT_BAN)
    }

    @Test fun circuitBreakerStopsTwentyConcurrentRequestsOnWafAttentionRequiredWithZeroRetries() {
        runHardBlockBurstTest(wafBlockHtml, CLOUDFLARE_WAF_BLOCKED)
    }

    private fun runHardBlockBurstTest(responseBody: String, expectedMessage: String) {
        val serverHits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/img.png") { exchange ->
            serverHits.incrementAndGet()
            val bytes = responseBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "text/html; charset=UTF-8")
            exchange.sendResponseHeaders(403, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val gateCalls = AtomicInteger(0)
        val healCalls = AtomicInteger(0)
        val cfCalls = AtomicInteger(0)
        val breaker = OriginCircuitBreaker()
        val cache = ChapterRuntimeCache()
        val base = "http://127.0.0.1:${server.address.port}"
        val chapterUrl = "$base/bl/obra/cap-1/"
        val interceptor = ImageRecoveryInterceptor(
            baseUrl = { base },
            cache = cache,
            refreshClearance = { cfCalls.incrementAndGet() },
            renewGate = { _, _ -> gateCalls.incrementAndGet() },
            healViaWebView = {
                healCalls.incrementAndGet()
                null
            },
            circuitBreaker = breaker,
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val pool = Executors.newFixedThreadPool(20)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(20)
        val errors = CopyOnWriteArrayList<String>()

        try {
            repeat(20) {
                pool.submit {
                    try {
                        startGate.await()
                        val req = Request.Builder()
                            .url("$base/img.png")
                            .header("Accept", "image/*")
                            .tag(XXXYaoi.ReaderChapter::class.java, XXXYaoi.ReaderChapter(chapterUrl, "sk", GateConfig()))
                            .build()
                        client.newCall(req).execute().close()
                        errors += "UNEXPECTED_200"
                    } catch (e: IOException) {
                        errors += e.message.orEmpty()
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
            assertEquals(20, errors.size)
            assertTrue("All failures must carry $expectedMessage: $errors", errors.all { it == expectedMessage })
            assertEquals(0, gateCalls.get())
            assertEquals(0, healCalls.get())
            assertEquals(0, cfCalls.get())
            assertTrue(breaker.isOpen())
            // Verify subsequent requests make ZERO network hits once breaker is open
            val hitsAfterBurst = serverHits.get()
            var blockedImmediately = false
            try {
                client.newCall(
                    Request.Builder()
                        .url("$base/img.png")
                        .header("Accept", "image/*")
                        .tag(XXXYaoi.ReaderChapter::class.java, XXXYaoi.ReaderChapter(chapterUrl, "sk", GateConfig()))
                        .build(),
                ).execute().close()
            } catch (e: IOException) {
                blockedImmediately = e.message == expectedMessage
            }
            assertTrue(blockedImmediately)
            assertEquals(hitsAfterBurst, serverHits.get())
        } finally {
            pool.shutdownNow()
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun singleFlightRecoversTwentyConcurrentImage403sWithOneHealAndAllSucceed() {
        val validPng = WebViewReaderFallback.STUB_PNG_32X32
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/img/") { exchange ->
            val tok = exchange.requestHeaders.getFirst("X-XY-R")
            if (tok == "NEW_TOKEN") {
                exchange.responseHeaders.set("Content-Type", "image/png")
                exchange.sendResponseHeaders(200, validPng.size.toLong())
                exchange.responseBody.use { it.write(validPng) }
            } else {
                val msg = "forbidden".toByteArray()
                exchange.sendResponseHeaders(403, msg.size.toLong())
                exchange.responseBody.use { it.write(msg) }
            }
        }
        server.start()

        val healCalls = AtomicInteger(0)
        val gateCalls = AtomicInteger(0)
        val cfCalls = AtomicInteger(0)
        val breaker = OriginCircuitBreaker()
        val cache = ChapterRuntimeCache()
        val base = "http://127.0.0.1:${server.address.port}"
        val chapterUrl = "$base/bl/obra/cap-1/"
        cache.put(chapterUrl, ReaderImages("sk", mapOf("X-XY-R" to "OLD_TOKEN"), GateConfig()))

        val interceptor = ImageRecoveryInterceptor(
            baseUrl = { base },
            cache = cache,
            refreshClearance = { cfCalls.incrementAndGet() },
            renewGate = { _, _ -> gateCalls.incrementAndGet() },
            healViaWebView = {
                Thread.sleep(60)
                healCalls.incrementAndGet()
                ReaderExtraction(
                    urls = listOf("$base/img/0.png"),
                    siteKey = "sk",
                    headers = mapOf("X-XY-R" to "NEW_TOKEN"),
                    format = "webview-runtime",
                )
            },
            circuitBreaker = breaker,
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val pool = Executors.newFixedThreadPool(20)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(20)
        val successCount = AtomicInteger(0)

        try {
            repeat(20) { idx ->
                pool.submit {
                    try {
                        startGate.await()
                        val req = Request.Builder()
                            .url("$base/img/$idx.png")
                            .header("Accept", "image/*")
                            .header("X-XY-R", "OLD_TOKEN")
                            .tag(XXXYaoi.ReaderChapter::class.java, XXXYaoi.ReaderChapter(chapterUrl, "sk", GateConfig()))
                            .build()
                        client.newCall(req).execute().use { res ->
                            if (res.code == 200 && validPng.contentEquals(res.body.bytes())) {
                                successCount.incrementAndGet()
                            }
                        }
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(15, TimeUnit.SECONDS))
            assertEquals(20, successCount.get())
            assertEquals(1, healCalls.get())
            assertTrue(gateCalls.get() <= 1)
            assertEquals(0, cfCalls.get())
        } finally {
            pool.shutdownNow()
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun rateLimitLongRetryAfterTripsCircuitBreakerAndSkipsImageRecovery() {
        val hits = AtomicInteger(0)
        val slept = CopyOnWriteArrayList<Long>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/limited.png") { exchange ->
            hits.incrementAndGet()
            val body = "too many requests".toByteArray()
            exchange.responseHeaders.set("Retry-After", "30")
            exchange.sendResponseHeaders(429, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val breaker = OriginCircuitBreaker()
        val healCalls = AtomicInteger(0)
        val gateCalls = AtomicInteger(0)
        val cfCalls = AtomicInteger(0)
        val base = "http://127.0.0.1:${server.address.port}"
        val client = OkHttpClient.Builder()
            .addInterceptor(TransientRetryInterceptor(maxRetries = 2, circuitBreaker = breaker) { slept += it })
            .addInterceptor(
                ImageRecoveryInterceptor(
                    baseUrl = { base },
                    cache = ChapterRuntimeCache(),
                    refreshClearance = { cfCalls.incrementAndGet() },
                    renewGate = { _, _ -> gateCalls.incrementAndGet() },
                    healViaWebView = {
                        healCalls.incrementAndGet()
                        null
                    },
                    circuitBreaker = breaker,
                ),
            )
            .build()
        try {
            var message = ""
            try {
                client.newCall(
                    Request.Builder()
                        .url("$base/limited.png")
                        .header("Accept", "image/*")
                        .tag(XXXYaoi.ReaderChapter::class.java, XXXYaoi.ReaderChapter("$base/bl/a/c1/", "sk", GateConfig()))
                        .build(),
                ).execute().close()
            } catch (e: IOException) {
                message = e.message.orEmpty()
            }
            assertEquals(RATE_LIMITED, message)
            assertEquals(1, hits.get())
            assertTrue(slept.isEmpty())
            assertTrue(breaker.isOpen())
            assertEquals(0, healCalls.get())
            assertEquals(0, gateCalls.get())
            assertEquals(0, cfCalls.get())
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun webViewHealEnforcesGlobalOriginCooldownAcrossDifferentChapters() {
        val clock = AtomicLong(100_000L)
        val cache = ChapterRuntimeCache(clock = { clock.get() })
        assertTrue(cache.tryAcquireWebViewHeal("https://3xyaoi.com/bl/obra-1/cap-1/", cooldownMs = 60_000L, originCooldownMs = 30_000L))
        // Different chapter within global origin cooldown -> blocked
        clock.set(110_000L)
        assertFalse(cache.tryAcquireWebViewHeal("https://3xyaoi.com/bl/obra-2/cap-1/", cooldownMs = 60_000L, originCooldownMs = 30_000L))
        // After global cooldown expires, different chapter is allowed while same chapter is still blocked
        clock.set(135_000L)
        assertFalse(cache.tryAcquireWebViewHeal("https://3xyaoi.com/bl/obra-1/cap-1/", cooldownMs = 60_000L, originCooldownMs = 30_000L))
        assertTrue(cache.tryAcquireWebViewHeal("https://3xyaoi.com/bl/obra-2/cap-1/", cooldownMs = 60_000L, originCooldownMs = 30_000L))
    }

    @Test fun webViewFallbackAlwaysTripsBreakerOnHardBlocksAndCleanProxyStripsImageContentInterceptor() {
        val clock = AtomicLong(1_000L)
        val breaker = OriginCircuitBreaker(clock = { clock.get() })
        val wafErr = breaker.tripWafBlock()
        assertEquals(CLOUDFLARE_WAF_BLOCKED, wafErr.message)
        assertTrue(breaker.isOpen())
        // Permanent ban supersedes shorter WAF cooldown and never downgrades
        val banErr = breaker.tripPermanentBan()
        assertEquals(SITE_PERMANENT_BAN, banErr.message)
        val after = breaker.tripWafBlock()
        assertEquals(SITE_PERMANENT_BAN, after.message)

        val fallbackCode = File("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi/WebViewReaderFallback.kt").readText()
        val tripWafCount = Regex("""circuitBreaker\.tripWafBlock\(\)""").findAll(fallbackCode).count()
        val tripRestrictedCount = Regex("""circuitBreaker\.tripSiteRestricted\(\)""").findAll(fallbackCode).count()
        val headerSupportedCount = Regex("""val headerSupported = originMatchedHeaderSupported""").findAll(fallbackCode).count()
        assertEquals(2, tripWafCount)
        assertEquals(2, tripRestrictedCount)
        assertEquals(2, headerSupportedCount)

        val mainCode = File("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi/XXXYaoi.kt").readText()
        assertTrue(mainCode.contains("it is ImageContentInterceptor"))
    }

    @Test fun decodes20261221ChainedXorWithShiftAndPvXorIndexAndRejectsRecruitmentBanner() {
        val key = "kTestKey2026abc!"
        val mul = 47
        val iv = 82
        val shift = 5
        val plain = "https://3xyaoi.com/bl/ballerino/cap-16/"
        val bytes = plain.toByteArray(Charsets.UTF_8)
        var pv = iv and 0xFF
        val hex = buildString {
            for (i in bytes.indices) {
                val kc = key[i % key.length].code xor key[(i + shift) % key.length].code
                val c = ((bytes[i].toInt() and 0xFF) xor kc xor ((i * mul) and 0xFF) xor pv) and 0xFF
                pv = ((c xor (i and 0xFF)) + mul) and 0xFF
                append(c.toString(16).padStart(2, '0'))
            }
        }
        assertEquals(plain, decodeChainedXorHex(hex, key, mul, iv, keyShift = shift, pvXorIndex = true))

        val html = """
            <html><body>
              <div data-g_key="$key"></div>
              <div class="xyaoi-chapters-wrapper">
                <ul>
                  <li>
                    <a class="xyaoi-chapter-row" href="#cap" data-g_u="$hex">
                      <header><span>Capítulo 16</span></header>
                    </a>
                  </li>
                </ul>
              </div>
              <script>
                (function() {
                  if (typeof HTMLCanvasElement === 'undefined') return;
                  var uAttr = 'data-g_u';
                  var kAttr = 'data-g_key';
                  var wrapEl = document.querySelector('[' + kAttr + ']');
                  var ky = wrapEl ? (wrapEl.getAttribute(kAttr) || '') : '';
                  var cMul = 47;
                  var cIv = 82;
                  var decHex = function(hx) {
                    var n = hx.length >> 1, u = new Uint8Array(n), kl = ky.length, pv = cIv & 255;
                    for (var z = 0; z < n; z++) {
                      var c = parseInt(hx.substr(z << 1, 2), 16);
                      var kc = ky.charCodeAt(z % kl) ^ ky.charCodeAt((z + 5) % kl);
                      u[z] = (c ^ kc ^ ((z * cMul) & 255) ^ pv) & 255;
                      pv = ((c ^ (z & 255)) + cMul) & 255;
                    }
                    return new TextDecoder('utf-8').decode(u);
                  };
                  var links = document.querySelectorAll('a[' + uAttr + ']');
                  for (var i = 0; i < links.length; i++) {
                    links[i].href = decHex(links[i].getAttribute(uAttr));
                  }
                })();
              </script>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://3xyaoi.com/bl/ballerino/")
        val chapters = parseChapters(doc)
        assertEquals(1, chapters.size)
        assertEquals("cap-16", chapters[0].url)
        assertEquals(16f, chapters[0].chapterNumber, 0.001f)

        // Banner / recruitment images must be filtered out
        assertTrue(isPlaceholderImage("https://3xyaoi.com/wp-content/uploads/2026/01/temos-vagas.png"))
        assertTrue(isPlaceholderImage("https://3xyaoi.com/wp-content/uploads/vagas/recrutamento.webp"))
        val readerHtml = """
            <html><body>
              <div class="reading-content">
                <img src="https://3xyaoi.com/wp-content/uploads/2026/01/temos-vagas.png" />
              </div>
            </body></html>
        """.trimIndent()
        assertTrue(extractHtmlPageUrls(Jsoup.parse(readerHtml, "https://3xyaoi.com/bl/ballerino/cap-16/")).isEmpty())
    }

    @Test fun decodes20261221LibraryConfigWithDomContentLoadedAndNoTempOrGlobalNoxMarkers() {
        val key = "libKey2026_abc!"
        val mul = 47
        val iv = 82
        val shift = 5
        val payload = """["tName","tVal","chk",3,5,7,11,13,"xy_c","xy_v"]"""
        val bytes = payload.toByteArray(Charsets.UTF_8)
        var pv = iv and 0xFF
        val hex = buildString {
            for (i in bytes.indices) {
                val kc = key[i % key.length].code xor key[(i + shift) % key.length].code
                val c = ((bytes[i].toInt() and 0xFF) xor kc xor ((i * mul) and 0xFF) xor pv) and 0xFF
                pv = ((c xor (i and 0xFF)) + mul) and 0xFF
                append(c.toString(16).padStart(2, '0'))
            }
        }
        val doc = Jsoup.parse(
            """
            <html><body>
              <div data-xy-k="$key"></div>
              <div id="xyaoi-cards-container" data-xy-g_abc="$hex"></div>
              <script>
                document.addEventListener('DOMContentLoaded', function() {
                  if (typeof HTMLCanvasElement === 'undefined') return;
                  var cMul = 47;
                  var cIv = 82;
                  var ky = document.querySelector('[data-xy-k]').getAttribute('data-xy-k');
                  var decHex = function(hx) {
                    var n = hx.length >> 1, u = new Uint8Array(n), kl = ky.length, pv = cIv & 255;
                    for (var z = 0; z < n; z++) {
                      var c = parseInt(hx.substr(z << 1, 2), 16);
                      var kc = ky.charCodeAt(z % kl) ^ ky.charCodeAt((z + 5) % kl);
                      u[z] = (c ^ kc ^ ((z * cMul) & 255) ^ pv) & 255;
                      pv = ((c ^ (z & 255)) + cMul) & 255;
                    }
                    return new TextDecoder('utf-8').decode(u);
                  };
                  var cfg = JSON.parse(decHex(document.getElementById('xyaoi-cards-container').getAttribute('data-xy-g_abc')));
                  void cfg;
                });
              </script>
            </body></html>
            """.trimIndent(),
            "https://3xyaoi.com/biblioteca/",
        )
        val cfg = decodeLibraryConfig(doc)
        assertEquals("tName", cfg?.tokenName)
        assertEquals("tVal", cfg?.tokenValue)
        assertEquals("xy_c", cfg?.cookieName)
        assertEquals(3, cfg?.pageFactor)

        val srcDir = File("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi")
        val offending = srcDir.listFiles { f -> f.extension == "kt" }.orEmpty().filter { file ->
            val txt = file.readText()
            txt.contains("TEMP_DIAG") || txt.contains("__noxCap") || txt.contains("__noxHooked")
        }
        assertTrue("Unexpected diagnostic/global markers in: ${offending.map { it.name }}", offending.isEmpty())
    }

    @Test fun cleanProxyClientPreservesRateLimitAndTaggingInterceptorsWhileStrippingImagePipeline() {
        class TaggingInterceptor : okhttp3.Interceptor {
            override fun intercept(chain: okhttp3.Interceptor.Chain) = chain.proceed(chain.request())
        }

        class RateLimitInterceptor : okhttp3.Interceptor {
            override fun intercept(chain: okhttp3.Interceptor.Chain) = chain.proceed(chain.request())
        }
        val tagging = TaggingInterceptor()
        val rateLimiter = RateLimitInterceptor()
        val transient = TransientRetryInterceptor()
        val content = ImageContentInterceptor()
        val recovery = ImageRecoveryInterceptor(
            baseUrl = { "https://3xyaoi.com" },
            cache = ChapterRuntimeCache(),
            refreshClearance = {},
            renewGate = { _, _ -> },
            healViaWebView = { null },
        )
        val baseClient = OkHttpClient.Builder()
            .addInterceptor(transient)
            .addInterceptor(content)
            .addInterceptor(recovery)
            .addInterceptor(tagging)
            .addNetworkInterceptor(rateLimiter)
            .build()

        val clean = buildCleanProxyClient(baseClient, imageRecovery = recovery, transientRetry = transient)
        assertTrue(clean.interceptors.contains(tagging))
        assertTrue(clean.networkInterceptors.contains(rateLimiter))
        assertFalse(clean.interceptors.any { it is TransientRetryInterceptor })
        assertFalse(clean.interceptors.any { it is ImageContentInterceptor })
        assertFalse(clean.interceptors.any { it is ImageRecoveryInterceptor })

        val mainCode = File("src/eu/kanade/tachiyomi/extension/pt/xxxyaoi/XXXYaoi.kt").readText()
        assertFalse(
            "cleanProxyClient must not remove RateLimitInterceptor",
            mainCode.contains("it.javaClass.simpleName == \"RateLimitInterceptor\""),
        )
        assertFalse(
            "cleanProxyClient must not remove TaggingInterceptor",
            mainCode.contains("it.javaClass.simpleName == \"TaggingInterceptor\""),
        )
    }

    @Test fun libraryRetryStopsOnCloudflareAndHardBlocks() {
        assertTrue(shouldStopLibraryRetry(IOException(CLOUDFLARE_BLOCKED)))
        assertTrue(shouldStopLibraryRetry(IOException("wrapped", IOException(CLOUDFLARE_BLOCKED))))
        assertTrue(shouldStopLibraryRetry(IOException(SITE_PERMANENT_BAN)))
        assertTrue(shouldStopLibraryRetry(IOException(CLOUDFLARE_WAF_BLOCKED)))
        assertTrue(shouldStopLibraryRetry(IOException(SITE_RESTRICTED)))
        assertTrue(shouldStopLibraryRetry(IOException(RATE_LIMITED)))
        assertTrue(shouldStopLibraryRetry(IOException(WEBVIEW_UPDATE_REQUIRED)))
        assertFalse(shouldStopLibraryRetry(IOException("A biblioteca do site recusou o pedido, tente novamente")))
    }
}
