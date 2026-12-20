package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import com.sun.net.httpserver.HttpServer
import keiyoushi.source.model.Page
import keiyoushi.source.model.SManga
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ReaderMutationTest {

    private fun fixture(name: String): String = File("test/fixtures/$name").readText()

    private fun encryptVault4(text: String, key: String, iv: Int, f: IntArray): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size * 2)
        var pv = iv and 0xFF
        for (i in bytes.indices) {
            val plain = bytes[i].toInt() and 0xFF
            val ks = (key[((i * f[0]) + f[3]) % key.length].code + (i * f[1]) + (pv * f[2])) and 0xFF
            val c = (plain xor ks xor pv) and 0xFF
            pv = (c + i + f[3]) and 0xFF
            out.append("%02x".format(c))
        }
        return out.toString()
    }

    private fun encryptVault5Rot(text: String, key: String, iv: Int, f: IntArray, rotL: Int = 3, rotR: Int = 5): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size * 2)
        var pv = iv and 0xFF
        for (i in bytes.indices) {
            val plain = bytes[i].toInt() and 0xFF
            val ks = ((key[((i * f[0]) + f[3]) % key.length].code xor ((pv * f[2]) and 0xFF)) + (i * f[1]) + f[4]) and 0xFF
            val rot = ((ks shl rotL) or (ks ushr rotR)) and 0xFF
            val c = (plain xor rot xor pv) and 0xFF
            pv = ((c xor ks) + i + f[3]) and 0xFF
            out.append("%02x".format(c))
        }
        return out.toString()
    }

    private fun encryptXorHex(text: String, key: String, k: Int): String = text.toByteArray(Charsets.UTF_8).mapIndexed { i, b ->
        "%02x".format((b.toInt() and 0xFF) xor key[i % key.length].code xor ((i * k) and 0xFF))
    }.joinToString("")

    private fun encryptChainedXorHex(text: String, key: String, mul: Int, iv: Int): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size * 2)
        var pv = iv and 0xFF
        for (i in bytes.indices) {
            val plain = bytes[i].toInt() and 0xFF
            val c = (plain xor key[i % key.length].code xor ((i * mul) and 0xFF) xor pv) and 0xFF
            pv = (c + mul) and 0xFF
            out.append("%02x".format(c))
        }
        return out.toString()
    }

    private fun xorHexString(text: String, key: Int): String = text.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format((it.toInt() and 0xFF) xor key) }

    // -----------------------------------------------------------------------
    // 1. Live 2026-12-20 fixtures (the exact rotation that broke 1.6.83!)
    // -----------------------------------------------------------------------

    @Test fun parsesLive20261220LibraryFixture() {
        val doc = Jsoup.parse(fixture("library-20261220.html"), "https://3xyaoi.com/biblioteca/")
        val config = decodeLibraryConfig(doc)
        assertNotNull(config)
        config!!
        assertEquals("m_dfcb56db", config.tokenName)
        assertEquals("m_bd24e333", config.tokenValue)
        assertEquals("m_263171b9", config.checksumName)
        assertEquals(87, config.pageFactor)
        assertEquals(59, config.searchFactor)
        assertEquals(21, config.statusFactor)
        assertEquals(35, config.genreFactor)
        assertEquals(7099, config.checksumBase)
        assertEquals("m_7d8b7962", config.cookieName)
        assertEquals("m_72372135", config.cookieValue)
        assertEquals("xyaoi_library_filter", config.ajaxAction)
        assertEquals("/wp-admin/admin-ajax.php", config.ajaxEndpoint)
        assertEquals(7099 + 2 * 87, config.checksum(2, "", "", ""))
    }

    @Test fun parsesLive20261220SeriesFixture() {
        val doc = Jsoup.parse(fixture("series-20261220.html"), "https://3xyaoi.com/bl/ballerino/")
        val chapters = parseChapters(doc)
        assertEquals(1, chapters.size)
        val ch = chapters.first()
        assertEquals("capitulo-16", ch.url)
        assertEquals("Capítulo 16", ch.name)
        assertEquals(16f, ch.chapterNumber)
        assertEquals(listOf("XXX YAOI"), ch.scanlators)
        assertTrue(ch.dateUpload > 0L)
    }

    @Test fun parsesLive20261220VaultReaderFixture() {
        val doc = Jsoup.parse(fixture("reader-20261220.html"), "https://3xyaoi.com/bl/ballerino/capitulo-16/")
        val extraction = decodeReaderPages(doc, "https://3xyaoi.com")
        assertNotNull(extraction)
        extraction!!
        assertEquals("vault-structural", extraction.format)
        assertEquals(11, extraction.urls.size)
        assertEquals("0x4AAAAAAGPJBDLMpl2XEwG_", extraction.siteKey)
        assertEquals(mapOf("X-XY-R" to "rc359bf86fc"), extraction.headers)
        assertEquals("/xy-gate", extraction.gate.endpoint)
        assertEquals("ts", extraction.gate.tokenField)
        assertEquals("cf_fb", extraction.gate.fallbackField)
        assertEquals("xy_gate_exp_v2", extraction.gate.sessionCookie)
        assertTrue(extraction.urls.all { IMAGE_PATH in it })
        assertTrue(extraction.urls.none { "warning_app" in it || "decoy" in it || "http.cat" in it })
        assertTrue(extraction.urls.first().endsWith("/01.jpg"))
        assertTrue(extraction.urls.last().endsWith("/11.jpg"))
    }

    // -----------------------------------------------------------------------
    // 2. Mutation tests — prove resilience against 1-line & full rotations
    // -----------------------------------------------------------------------

    @Test fun survivesFullVaultIdentifierRenameAndAttrPrefixChange() {
        val orig = fixture("reader-vault.html")
        val mutated = orig
            .replace("_f4", "_a9")
            .replace("_f5", "_z1")
            .replace("_f6", "_k3")
            .replace("_f7", "_c7")
            .replace("_f8", "_mk")
            .replace("_f9", "_pf")
            .replace("_dat", "_blob")
            .replace("_id", "_rid")
            .replace("_dk1", "_v1")
            .replace("_dk2", "_v2")
            .replace("_dk3", "_v3")
            .replace("_cap", "_cp")
            .replace("data-p_", "data-xyz_")
            .replace("p_dc54cbd7", "q_99887766")
        val doc = Jsoup.parse(mutated, "https://3xyaoi.com/bl/love-me-like-you-owe-me/capitulo-1/")
        val extraction = decodeReaderPages(doc, "https://3xyaoi.com")
        assertNotNull(extraction)
        assertEquals(37, extraction!!.urls.size)
        assertEquals(mapOf("X-XY-R" to "rc359bf86fc"), extraction.headers)
        assertEquals("0x4AAAAAAGPJBDLMpl2XEwG_", extraction.siteKey)
    }

    @Test fun survivesRotatedCapValueHeaderNameGateRouteAndJsonReordering() {
        val coeffs = intArrayOf(5, 29, 8, 13, 47)
        val iv = 31
        val pageKey = "dyn_key_9f8e7d6c5b4a3210"
        val outerKey = listOf("rval99", "61234", "11", "tval88", "obj_123", "uval77").joinToString("#")
        val p1 = encryptVault5Rot("@3manga_x/1/01.webp", pageKey, iv, coeffs)
        val p2 = encryptVault5Rot("@3manga_x/1/02.webp", pageKey, iv, coeffs)
        val decoy = encryptVault5Rot("@3manga_decoy/warning_app.jpg", pageKey, iv, coeffs)
        // Reordered keys + extra decoy fields + custom header + custom marker
        val payloadJson = """{
            "extra_unused": 42,
            "decoy_list": ["$decoy"],
            "hdr_val": "tok_ab_99",
            "hdr_name": "X-AB-TOKEN",
            "cdn_prefix": "/wp-content/uploads/WP-manga/data/",
            "pages_real": ["$p1", "$p2"],
            "marker_sym": "@3",
            "inner_k": "$pageKey",
            "tk": "0x4AAAAAACUSTOMSITEKEY1234"
        }""".trimIndent()
        val outerHex = encryptVault5Rot(payloadJson, outerKey, iv, coeffs)
        val half = outerHex.length / 2
        val partA = outerHex.substring(0, half)
        val partB = outerHex.substring(half)
        val sxKey = 73
        val encGate = xorHexString("/v2/unlock-reader", sxKey)
        val encCookie = xorHexString("xy_session_exp_v9", sxKey)
        val encJson = xorHexString("JSON", sxKey)
        val encParse = xorHexString("parse", sxKey)

        val html = """
            <!DOCTYPE html><html><body>
            <style>.kbox{position:relative;z-index:61234!important;}</style>
            <div id="obj_123_ts" data-q_111="tval88"></div>
            <div id="obj_123_ui" class="kbox" data-q_222="uval77"></div>
            <div id="obj_123_r" data-q_333="rval99"></div>
            <script>
            (function(){
              var _hx = function(h){var s='';for(var i=0;i<h.length;i+=2)s+=String.fromCharCode(parseInt(h.substr(i,2),16)^$sxKey);return s;};
              var _base = "obj_123";
              var _e1 = document.getElementById(_base + '_ts');
              var _e2 = document.getElementById(_base + '_ui');
              var _e3 = document.getElementById(_base + '_r');
              var _a1 = "data-q_111", _a2 = "data-q_222", _a3 = "data-q_333";
              var _v1 = _e1 ? (_e1.getAttribute(_a1) || '') : '';
              var _v2 = _e2 ? (_e2.getAttribute(_a2) || '') : '';
              var _v3 = _e3 ? (_e3.getAttribute(_a3) || '') : '';
              var _zi = String(window.getComputedStyle(_e2).zIndex || '0');
              var _cp = (true) ? '11' : '0';
              var _mk = [_v3, _zi, _cp, _v1, _base, _v2].join('#');
              var _iv = $iv;
              var _cf = [5, 29, 8, 13, 47];
              var _dec = function(hx, ky, iv){
                var pv = iv & 255;
                var ks = ((ky.charCodeAt(((0 * _cf[0]) + _cf[3]) % kl) ^ ((pv * _cf[2]) & 255)) + (0 * _cf[1]) + _cf[4]) & 255;
                var rot = ((ks << 3) | (ks >>> 5)) & 255;
                pv = ((c ^ ks) + i + _cf[3]) & 255;
                return parseInt(hx.substr(0,2),16);
              };
              var _chunks = ["$partB", "$partA"];
              var _joined = _chunks[1] + _chunks[0];
              var _obj = window[_hx('$encJson')][_hx('$encParse')](_dec(_joined, _mk, _iv));
              var _pk = _obj["inner_k"] || '';
              var _h = {};
              _h[_obj["hdr_name"]] = _obj["hdr_val"];
              _f0(_hx('$encCookie'));
              fetch(_hx('$encGate'), { method: 'POST', body: JSON.stringify({ cf_token: tok }) });
              fetch(_hx('$encGate'), { method: 'POST', body: JSON.stringify({ fallback_cf: 1 }) });
              render(_obj["pages_real"], true);
            })();
            </script>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://3xyaoi.com/bl/test/cap-1/")
        val extraction = decodeReaderPages(doc, "https://3xyaoi.com")
        assertNotNull(extraction)
        extraction!!
        assertEquals(2, extraction.urls.size)
        assertEquals(
            listOf(
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_x/1/01.webp",
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_x/1/02.webp",
            ),
            extraction.urls,
        )
        assertEquals(mapOf("X-AB-TOKEN" to "tok_ab_99"), extraction.headers)
        assertEquals("0x4AAAAAACUSTOMSITEKEY1234", extraction.siteKey)
        assertEquals("/v2/unlock-reader", extraction.gate.endpoint)
        assertEquals("cf_token", extraction.gate.tokenField)
        assertEquals("fallback_cf", extraction.gate.fallbackField)
        assertEquals("xy_session_exp_v9", extraction.gate.sessionCookie)
    }

    @Test fun survivesChapterAndLibraryXorStepAndPrefixMutations() {
        // Chapter mutation: new attribute prefix + non-default XOR step 29
        val chapKey = "z_random_key_99"
        val chapJson = """["999","capitulo-77","Capítulo 77"]"""
        val chapHex = encryptXorHex(chapJson, chapKey, 29)
        val serHtml = """
            <div class="xyaoi-chapters-wrapper" data-z_wrap="$chapKey">
              <ul><li data-z_row="$chapHex"><a href="#cap" class="xyaoi-chapter-row"><header><span>Capítulo 77</span></header></a></li></ul>
            </div>
        """.trimIndent()
        val chapters = parseChapters(Jsoup.parse(serHtml, "https://3xyaoi.com/bl/nova-obra/"))
        assertEquals(1, chapters.size)
        assertEquals("capitulo-77", chapters[0].url)
        assertEquals(77f, chapters[0].chapterNumber)

        // Chapter mutation: chained XOR-CBC with brand new (mul=73, iv=119)
        val cbcChapHex = encryptChainedXorHex("https://3xyaoi.com/bl/nova-obra/capitulo-88/", chapKey, 73, 119)
        val cbcSerHtml = """
            <div class="xyaoi-chapters-wrapper" data-q_k="$chapKey">
              <ul><li><a href="#cap" data-q_u="$cbcChapHex" class="xyaoi-chapter-row"><header><span>Capítulo 88</span></header></a></li></ul>
            </div>
            <script>var qMul = 73; var qIv = 119;</script>
        """.trimIndent()
        val cbcChapters = parseChapters(Jsoup.parse(cbcSerHtml, "https://3xyaoi.com/bl/nova-obra/"))
        assertEquals(1, cbcChapters.size)
        assertEquals("capitulo-88", cbcChapters[0].url)

        // Library mutation: new prefix + XOR step 31 + custom AJAX action/endpoint
        val libKey = "lib_key_xyz"
        val libArr = """["tokN","tokV","sumN",11,12,13,14,100,"ckN","ckV"]"""
        val libHex = encryptXorHex(libArr, libKey, 31)
        val libHtml = """
            <div class="xyaoi-filter-box" data-xy-z_k="$libKey"></div>
            <div id="xyaoi-cards-container" data-xy-z_p="$libHex"></div>
            <script>
              formData.append('action', ['new','lib','api'].join('_'));
              fetch('https://3xyaoi.com/wp-json/custom/ajax', { method: 'POST', body: formData });
            </script>
        """.trimIndent()
        val libCfg = decodeLibraryConfig(Jsoup.parse(libHtml, "https://3xyaoi.com/biblioteca/"))
        assertNotNull(libCfg)
        assertEquals("tokN", libCfg!!.tokenName)
        assertEquals(11, libCfg.pageFactor)
        assertEquals("new_lib_api", libCfg.ajaxAction)
        assertEquals("/wp-json/custom/ajax", libCfg.ajaxEndpoint)
    }

    @Test fun pipelineTriggersLayer3WebViewFallbackWhenVaultAlgorithmChanges() = runBlocking {
        // Incompatible future vault script (neither Layer 1a nor 1b can decode it)
        val doc = Jsoup.parse(
            """
            <div class="reading-content">
              <input type="hidden" id="wp-manga-current-chap" value="capitulo-99" />
              <script>var futureCipher = function(x) { return unknownCryptoV99(x); }; JSON.parse(futureCipher("aabbcc"));</script>
            </div>
            """.trimIndent(),
            "https://3xyaoi.com/bl/obra/capitulo-99/",
        )
        val layer3Called = AtomicBoolean(false)
        val pipeline = PageExtractionPipeline(
            baseUrl = "https://3xyaoi.com",
            jsEvaluator = JsEvaluator { null },
            webViewFallback = { url ->
                layer3Called.set(true)
                ReaderExtraction(
                    urls = listOf("$url/01.webp", "https://3xyaoi.com/wp-content/uploads/WP-manga/data/x/02.webp"),
                    siteKey = "0x4AAAAAALAYER3KEY000001",
                    headers = mapOf("X-FUTURE-HDR" to "dynval"),
                    format = "webview-runtime",
                    gate = GateConfig("/v3-gate", "token", "fb", "xy_v3_exp"),
                )
            },
        )
        val result = pipeline.extract(doc, "https://3xyaoi.com/bl/obra/capitulo-99")
        assertTrue(layer3Called.get())
        assertEquals("webview-runtime", result.format)
        assertEquals(2, result.urls.size)
        assertEquals(mapOf("X-FUTURE-HDR" to "dynval"), result.headers)
        assertEquals("/v3-gate", result.gate.endpoint)
        assertTrue(result.diagnostics.any { it.startsWith("vault-structural:miss") })
        assertTrue(result.diagnostics.any { it.startsWith("webview-runtime:ok(2)") })
    }

    @Test fun quickJsLayerCapturesPagesWhenEvaluatorReturnsJson() {
        val doc = Jsoup.parse(
            """
            <div class="reading-content">
              <div id="k" data-k="abc"></div>
              <script>var x = document.getElementById('k').getAttribute('data-k');</script>
            </div>
            """.trimIndent(),
            "https://3xyaoi.com/bl/obra/cap-1/",
        )
        val mockJs = JsEvaluator {
            """
            {
              "parsed": [],
              "fetches": [
                {"url":"https://3xyaoi.com/wp-content/uploads/WP-manga/data/m/01.jpg","method":"GET","headers":{"X-QJS":"ok123"}},
                {"url":"/alt-gate","method":"POST","body":"{\"cf_tok\":\"__PROBE_TS__\"}"}
              ],
              "siteKey": "0x4AAAAAQJSKEY1234567890",
              "imgSrcs": []
            }
            """.trimIndent()
        }
        val extraction = decodeReaderPages(doc, "https://3xyaoi.com", mockJs)
        assertNotNull(extraction)
        assertEquals("vault-quickjs", extraction!!.format)
        assertEquals(listOf("https://3xyaoi.com/wp-content/uploads/WP-manga/data/m/01.jpg"), extraction.urls)
        assertEquals(mapOf("X-QJS" to "ok123"), extraction.headers)
        assertEquals("/alt-gate", extraction.gate.endpoint)
        assertEquals("cf_tok", extraction.gate.tokenField)
    }

    @Test fun rejectsDecoysAndPreventsNavigationLinksFromTriggeringChapterError() {
        assertTrue(isPlaceholderImage("https://3xyaoi.com/wp-content/uploads/warning_app.jpg"))
        assertTrue(isPlaceholderImage("https://3xyaoi.com/wp-content/uploads/decoy/1.jpg"))
        assertTrue(isPlaceholderImage("https://http.cat/429.jpg"))
        assertTrue(isPlaceholderImage("https://3xyaoi.com/assets/icon.svg"))
        assertTrue(isPlaceholderImage("https://3xyaoi.com/uploads/1x1.png"))
        assertTrue(isPlaceholderImage("data:image/png;base64,AAA"))
        assertTrue(isPlaceholderImage("blob:https://3xyaoi.com/123"))

        val navOnlyHtml = """
            <!DOCTYPE html><html><body>
            <nav><ul><li><a href="https://3xyaoi.com/biblioteca/">Biblioteca</a></li><li><a href="https://3xyaoi.com/contato/">Contato</a></li></ul></nav>
            </body></html>
        """.trimIndent()
        val chapters = parseChapters(Jsoup.parse(navOnlyHtml, "https://3xyaoi.com/bl/ballerino/"))
        assertTrue(chapters.isEmpty())
    }

    @Test fun handlesOldWebViewAndSanitizesUserAgentCorrectly() {
        val rawWvUa = "Mozilla/5.0 (Linux; Android 13; motorola edge 20 Build/T1RGS33; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36"
        val clean = sanitizeBrowserUserAgent(rawWvUa)
        assertNotNull(clean)
        assertFalse(clean!!.contains("; wv"))
        assertFalse(clean.contains("Version/4.0"))
        assertTrue(clean.contains("Chrome/120.0.0.0"))

        val wafState = ClearanceProbeState(title = "Attention Required!", wafBlocked = true)
        val oldWvMsg = classifyClearanceBlock(wafState, originMatchedHeaderSupported = false)
        assertEquals(WEBVIEW_UPDATE_REQUIRED, oldWvMsg)
        assertTrue(oldWvMsg!!.contains("Android System WebView"))
        assertFalse(oldWvMsg.contains("atualize a extensão", ignoreCase = true))

        val modernWafMsg = classifyClearanceBlock(wafState, originMatchedHeaderSupported = true)
        assertEquals(CLOUDFLARE_WAF_BLOCKED, modernWafMsg)
        assertNull(classifyClearanceBlock(ClearanceProbeState(challenge = true), originMatchedHeaderSupported = true))
    }

    @Test fun stubPngIsValid16x16AndLargerThanDecoyThreshold() {
        val png = WebViewReaderFallback.STUB_PNG_16X16
        assertTrue("PNG stub must be >256 bytes, was ${png.size}", png.size > 256)
        // PNG magic bytes: 89 50 4E 47 0D 0A 1A 0A
        assertEquals(0x89.toByte(), png[0])
        assertEquals('P'.code.toByte(), png[1])
        assertEquals('N'.code.toByte(), png[2])
        assertEquals('G'.code.toByte(), png[3])
    }

    @Test fun runtimeCacheRespectsTtlAndStripsFragment() {
        val clock = AtomicLong(1_000L)
        val cache = ChapterRuntimeCache(ttlMs = 5_000L) { clock.get() }
        val meta = ReaderImages("sk", mapOf("X-A" to "1"), GateConfig("/g", "t", "f", "c"))
        cache.put("https://3xyaoi.com/bl/a/cap-1/#frag", meta)
        assertEquals(meta.headers, cache.get("https://3xyaoi.com/bl/a/cap-1/")?.headers)
        assertEquals("/g", cache.getFallbackGate()?.endpoint)
        clock.set(7_000L)
        assertNull(cache.get("https://3xyaoi.com/bl/a/cap-1/"))
        assertNull(cache.getFallbackGate())
    }

    // -----------------------------------------------------------------------
    // 3. Final hardening tests (Block 3)
    // -----------------------------------------------------------------------

    @Test fun rejectsInverterOrdemAndUiLabelsInSeriesFixtureAndFallbacks() {
        val doc = Jsoup.parse(fixture("series-20261220.html"), "https://3xyaoi.com/bl/ballerino/")
        val chapters = parseChapters(doc)
        assertEquals(1, chapters.size)
        assertEquals("Capítulo 16", chapters[0].name)
        assertEquals(16f, chapters[0].chapterNumber)
        assertFalse(chapters[0].name.contains("Inverter Ordem", ignoreCase = true))

        // Tier-2 / Tier-3 fallback must also drop UI control labels
        val fallbackHtml = """
            <div class="xyaoi-chapters-wrapper">
              <a href="https://3xyaoi.com/bl/test/capitulo-5/">Inverter Ordem</a>
              <a href="https://3xyaoi.com/bl/test/capitulo-5/">Ordem Crescente</a>
              <a href="https://3xyaoi.com/bl/test/capitulo-1/">Ler Primeiro</a>
              <a href="https://3xyaoi.com/bl/test/capitulo-5/">Filtrar</a>
              <ul>
                <li><a href="https://3xyaoi.com/bl/test/capitulo-5/">Capítulo 5</a></li>
                <li><a href="https://3xyaoi.com/bl/test/capitulo-4/">Capítulo 4</a></li>
              </ul>
            </div>
        """.trimIndent()
        val parsed = parseChapters(Jsoup.parse(fallbackHtml, "https://3xyaoi.com/bl/test/"))
        assertEquals(listOf("Capítulo 5", "Capítulo 4"), parsed.map { it.name })
        assertEquals(listOf(5f, 4f), parsed.map { it.chapterNumber })
    }

    @Test fun survivesSixChunkPermutationSixCoeffsRightRotationAndCssCustomProp() {
        val f = intArrayOf(5, 31, 7, 11, 43, 19)
        val iv = 27
        fun enc6(text: String, key: String): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = StringBuilder(bytes.size * 2)
            var pv = iv and 0xFF
            for (i in bytes.indices) {
                val plain = bytes[i].toInt() and 0xFF
                val ks = (((key[((i * f[0]) + f[3]) % key.length].code xor ((pv * f[2]) and 0xFF)) + (i * f[1]) + f[4]) + f[5]) and 0xFF
                val kOut = ((ks ushr 2) or (ks shl 6)) and 0xFF
                val c = (plain xor kOut xor pv) and 0xFF
                pv = ((c xor ks) + i + f[3]) and 0xFF
                out.append("%02x".format(c))
            }
            return out.toString()
        }
        val pageKey = "pk_six_coeff_key_12345"
        val outerKey = listOf("rv6", "777", "13", "tv6", "id6", "uv6").joinToString("|")
        val p1 = enc6("@6manga_6/01.jpg", pageKey)
        val p2 = enc6("@6manga_6/02.jpg", pageKey)
        val json = """{"k":"$pageKey","m":"@6","pf":"/wp-content/uploads/WP-manga/data/","p":["$p1","$p2"],"sk":"0x4AAAAASIXCOEFFKEY12345","hn":"X-SIX","hv":"v6"}"""
        val outerHex = enc6(json, outerKey)
        val step = outerHex.length / 6
        val realChunks = (0 until 6).map { i -> if (i == 5) outerHex.substring(i * step) else outerHex.substring(i * step, (i + 1) * step) }
        // Permute [0,1,2,3,4,5] into [4,1,5,0,3,2]
        val order = listOf(4, 1, 5, 0, 3, 2)
        val stored = arrayOfNulls<String>(6)
        order.forEachIndexed { storedIdx, realIdx -> stored[storedIdx] = realChunks[realIdx] }
        val invExpr = (0 until 6).joinToString(" + ") { realIdx -> "arr[${order.indexOf(realIdx)}]" }
        val storedLiteral = stored.joinToString(",") { "\"$it\"" }

        val html = """
            <html><body>
            <style>.tokbox{--xy-tok:777;}</style>
            <div id="id6_ts" data-a="tv6"></div>
            <div id="id6_ui" class="tokbox" data-b="uv6"></div>
            <div id="id6_r" data-c="rv6"></div>
            <script>
            var base = "id6";
            var e1 = document.getElementById(base + '_ts');
            var e2 = document.getElementById(base + '_ui');
            var e3 = document.getElementById(base + '_r');
            var v1 = e1 ? (e1.getAttribute("data-a") || '') : '';
            var v2 = e2 ? (e2.getAttribute("data-b") || '') : '';
            var v3 = e3 ? (e3.getAttribute("data-c") || '') : '';
            var cpProp = window.getComputedStyle(e2).getPropertyValue('--xy-tok');
            var cap = true ? '13' : '0';
            var key = [v3, cpProp, cap, v1, base, v2].join('|');
            var iv = $iv;
            var cf = [5, 31, 7, 11, 43, 19];
            var dec = function(hx, ky, iv){
              var pv = iv & 255;
              var ks = (((ky.charCodeAt(((0 * cf[0]) + cf[3]) % kl) ^ ((pv * cf[2]) & 255)) + (0 * cf[1]) + cf[4]) + cf[5]) & 255;
              var rot = ((ks >>> 2) | (ks << 6)) & 255;
              pv = ((c ^ ks) + i + cf[3]) & 255;
              return parseInt(hx.substr(0,2),16);
            };
            var arr = [$storedLiteral];
            var full = $invExpr;
            var data = JSON.parse(dec(full, key, iv));
            var h = {}; h[data["hn"]] = data["hv"];
            </script>
            </body></html>
        """.trimIndent()
        val extraction = decodeReaderPages(Jsoup.parse(html, "https://3xyaoi.com/bl/x/cap-1/"), "https://3xyaoi.com")
        assertNotNull(extraction)
        assertEquals(2, extraction!!.urls.size)
        assertEquals(mapOf("X-SIX" to "v6"), extraction.headers)
        assertEquals("0x4AAAAASIXCOEFFKEY12345", extraction.siteKey)
    }

    @Test fun fetchesSameOriginExternalScriptAndRejectsCrossOrigin() = runBlocking {
        val doc = Jsoup.parse(
            """
            <html><body>
            <div class="reading-content">
              <input type="hidden" id="wp-manga-current-chap" value="capitulo-1" />
              <script src="https://evil.cdn.example/reader-token.js"></script>
              <script src="https://3xyaoi.com/wp-content/themes/x/reader-vault.js"></script>
              <script src="https://3xyaoi.com/wp-includes/js/jquery.min.js"></script>
            </div>
            </body></html>
            """.trimIndent(),
            "https://3xyaoi.com/bl/obra/capitulo-1/",
        )
        val candidates = extractExternalScriptCandidates(doc, "https://3xyaoi.com")
        assertEquals(listOf("https://3xyaoi.com/wp-content/themes/x/reader-vault.js"), candidates)

        val fetchedUrls = mutableListOf<String>()
        val extFixture = Jsoup.parse(fixture("reader-vault.html")).select("script:not([src])").last()!!.data()
        val docWithVaultDom = Jsoup.parse(fixture("reader-vault.html"), "https://3xyaoi.com/bl/love-me-like-you-owe-me/capitulo-1/").apply {
            select("script:not([src])").last()!!.remove()
            body().append("""<script src="https://3xyaoi.com/wp-content/themes/x/reader-vault.js"></script>""")
        }
        val pipeline = PageExtractionPipeline(
            baseUrl = "https://3xyaoi.com",
            jsEvaluator = JsEvaluator { null },
            fetchExternalScript = { url ->
                fetchedUrls += url
                extFixture
            },
        )
        val result = pipeline.extract(docWithVaultDom, "https://3xyaoi.com/bl/love-me-like-you-owe-me/capitulo-1/")
        assertEquals(listOf("https://3xyaoi.com/wp-content/themes/x/reader-vault.js"), fetchedUrls)
        assertEquals("vault-external", result.format)
        assertEquals(37, result.urls.size)
    }

    @Test fun imageRecoverySelfHealsOnRotatedHeaderAndRespectsCooldown() {
        val validPng = WebViewReaderFallback.STUB_PNG_32X32
        val requestsSeen = AtomicInteger(0)
        val healCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/img.png") { exchange ->
            requestsSeen.incrementAndGet()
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
        val base = "http://127.0.0.1:${server.address.port}"
        val chapterUrl = "$base/bl/obra/cap-1/"
        val clock = AtomicLong(10_000L)
        val cache = ChapterRuntimeCache(ttlMs = 60_000L) { clock.get() }
        cache.put(chapterUrl, ReaderImages("sk", mapOf("X-XY-R" to "OLD_TOKEN"), GateConfig()))

        val interceptor = ImageRecoveryInterceptor(
            baseUrl = { base },
            cache = cache,
            refreshClearance = {},
            renewGate = { _, _ -> },
            healViaWebView = {
                healCalls.incrementAndGet()
                ReaderExtraction(
                    urls = listOf("$base/img.png"),
                    siteKey = "sk",
                    headers = mapOf("X-XY-R" to "NEW_TOKEN"),
                    format = "webview-runtime",
                )
            },
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        try {
            val req = Request.Builder()
                .url("$base/img.png")
                .header("Accept", "image/*")
                .header("X-XY-R", "OLD_TOKEN")
                .tag(XXXYaoi.ReaderChapter::class.java, XXXYaoi.ReaderChapter(chapterUrl, "sk", GateConfig()))
                .build()
            client.newCall(req).execute().use { res ->
                assertEquals(200, res.code)
                assertTrue(validPng.contentEquals(res.body.bytes()))
            }
            assertEquals(1, healCalls.get())
            assertEquals("NEW_TOKEN", cache.get(chapterUrl)?.headers?.get("X-XY-R"))
            // Second attempt within cooldown should not trigger another WebView heal
            assertFalse(cache.tryAcquireWebViewHeal(chapterUrl, cooldownMs = 60_000L))
            // After cooldown expires, heal is allowed again
            clock.set(80_000L)
            assertTrue(cache.tryAcquireWebViewHeal(chapterUrl, cooldownMs = 60_000L))
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun validatesMagicBytesForGenericOctetStreamResponses() {
        val jpeg = ByteArray(64).apply { this[0] = 0xFF.toByte(); this[1] = 0xD8.toByte(); this[2] = 0xFF.toByte() }
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1) + ByteArray(52)
        val avif = ByteArray(4) + "ftypavif".toByteArray(Charsets.US_ASCII) + ByteArray(52)
        val htmlBytes = "<html>blocked</html>".toByteArray()
        assertTrue(hasValidImageMagicBytes(jpeg))
        assertTrue(hasValidImageMagicBytes(WebViewReaderFallback.STUB_PNG_32X32))
        assertTrue(hasValidImageMagicBytes(webp))
        assertTrue(hasValidImageMagicBytes(avif))
        assertFalse(hasValidImageMagicBytes(htmlBytes))
        assertFalse(hasValidImageMagicBytes(ByteArray(8)))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok-webp") { ex ->
            ex.responseHeaders.set("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, webp.size.toLong())
            ex.responseBody.use { it.write(webp) }
        }
        server.createContext("/bad-html") { ex ->
            ex.responseHeaders.set("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, htmlBytes.size.toLong())
            ex.responseBody.use { it.write(htmlBytes) }
        }
        server.start()
        val client = OkHttpClient.Builder().addInterceptor(ImageContentInterceptor()).build()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            client.newCall(buildImageRequest(Page(0, "$base/bl/a/c1/", "$base/ok-webp"), "UA")).execute().use { res ->
                assertEquals(200, res.code)
            }
            assertThrows(IOException::class.java) {
                client.newCall(buildImageRequest(Page(0, "$base/bl/a/c1/", "$base/bad-html"), "UA")).execute().close()
            }
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun preventsPaginationLoopAcrossPopularLatestAndSearch() {
        val page1 = listOf(SManga(url = "/bl/a/", title = "A"), SManga(url = "/bl/b/", title = "B"))
        // Server ignores page param and returns exact same page 1 cards -> stop pagination immediately
        val dup = resolvePaginationFallback(page = 2, firstPageCards = page1, fallbackCards = page1, totalPages = 55)
        assertNotNull(dup)
        assertTrue(dup!!.mangas.isEmpty())
        assertFalse(dup.hasNextPage)

        // Genuine page 2 cards -> keep normal pagination
        val page2 = listOf(SManga(url = "/bl/c/", title = "C"))
        assertNull(resolvePaginationFallback(page = 2, firstPageCards = page1, fallbackCards = page2, totalPages = 5))

        // Dynamic pagination param extraction
        assertEquals("pagina", extractPaginationParam(Jsoup.parse("""<script>url.searchParams.set('pagina', String(p));</script>""")))
        assertEquals("paged", extractPaginationParam(Jsoup.parse("""<a href="https://3xyaoi.com/biblioteca/?paged=2">2</a>""")))
        assertEquals("pg", extractPaginationParam(Jsoup.parse("""<div>plain</div>""")))
    }

    @Test fun stubPng32x32ExceedsAllAntiDecoyThresholds() {
        val png = WebViewReaderFallback.STUB_PNG_32X32
        assertTrue("32x32 PNG stub must be >4KB, was ${png.size}", png.size > 4096)
        assertTrue(hasValidImageMagicBytes(png))
    }

    @Test fun quickJsHarnessProvidesBrowserGlobalsAndFlatMicrotaskQueue() {
        val doc = Jsoup.parse(fixture("reader-20261220.html"), "https://3xyaoi.com/bl/ballerino/capitulo-16/")
        val rawScript = doc.select("script:not([src]):not([type=application/ld+json])").map { it.data() }.maxBy { it.length }
        val harness = buildVaultQuickJsHarness(doc, rawScript, "https://3xyaoi.com", "https://3xyaoi.com")
        assertTrue(harness.contains("window.addEventListener"))
        assertTrue(harness.contains("function FormData()"))
        assertTrue(harness.contains("function Blob("))
        assertTrue(harness.contains("function fetch(url, opts)"))
        assertTrue(harness.contains("function setInterval(fn)"))
        assertTrue(harness.contains("function __Thenable(executor)"))
        assertTrue(harness.contains("while (__q.length > 0"))
    }

    @Test fun decodeVaultReaderQuickJsExtractsUrlsHeadersSiteKeyAndGateIgnoringPhpAndCss() {
        val doc = Jsoup.parse(fixture("reader-20261220.html"), "https://3xyaoi.com/bl/ballerino/capitulo-16/")
        val rawScript = doc.select("script:not([src]):not([type=application/ld+json])").map { it.data() }.maxBy { it.length }
        val simulatedOutput = """
            {
              "parsed": [],
              "fetches": [
                {"url": "https://cdn.jsdelivr.net/npm/normalize.min.css", "method": "GET", "headers": {}, "body": ""},
                {"url": "/xy-gate", "method": "POST", "headers": {"Content-Type": "application/json"}, "body": "{\"ts\":\"__PROBE_TS__\"}"},
                {"url": "https://3xyaoi.com/wp-content/themes/madara-child-tp/xy-hit.php", "method": "POST", "headers": {}, "body": ""},
                {"url": "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_abc/ch16/01.jpg", "method": "GET", "headers": {"X-XY-R": "rc359bf86fc"}, "body": ""},
                {"url": "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_abc/ch16/02.jpg", "method": "GET", "headers": {"X-XY-R": "rc359bf86fc"}, "body": ""}
              ],
              "siteKey": "0x4AAAAAAGPJBDLMpl2XEwG_",
              "imgSrcs": ["blob:stub", "blob:stub"]
            }
        """.trimIndent()
        val extraction = decodeVaultReaderQuickJs(
            document = doc,
            rawScript = rawScript,
            origin = "https://3xyaoi.com",
            baseUrl = "https://3xyaoi.com",
            jsEvaluator = JsEvaluator { simulatedOutput },
        )
        assertNotNull(extraction)
        assertEquals("vault-quickjs", extraction!!.format)
        assertEquals(
            listOf(
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_abc/ch16/01.jpg",
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/manga_abc/ch16/02.jpg",
            ),
            extraction.urls,
        )
        assertEquals(mapOf("X-XY-R" to "rc359bf86fc"), extraction.headers)
        assertEquals("0x4AAAAAAGPJBDLMpl2XEwG_", extraction.siteKey)
        assertEquals("/xy-gate", extraction.gate.endpoint)
        assertEquals("ts", extraction.gate.tokenField)
    }
}
