package eu.kanade.tachiyomi.extension.pt.sakuramangas

import android.util.Base64
import keiyoushi.utils.InjectionEvent
import keiyoushi.utils.WebMessageReplyProxy
import keiyoushi.utils.WebViewScope
import keiyoushi.utils.parseAs
import keiyoushi.utils.ui.topActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.Call
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A chapter open in the site's reader, which hands over its pages one at a time. Closes after a while without use. */
internal class ReaderSession(scope: CoroutineScope, private val sitePages: SitePages, url: String) {

    private val reader = CompletableDeferred<Reader>()

    @Volatile
    private var wanted: Pair<Int, CompletableDeferred<String>>? = null

    private val pageMutex = Mutex()

    @Volatile
    private var lastUsed = TimeSource.Monotonic.markNow()

    private val run = scope.async { sitePages.open(url, SESSION_TIMEOUT) { listen() } }

    val isClosed get() = run.isCompleted

    fun close() = run.cancel()

    private fun WebViewScope<Unit>.listen() {
        val origins = setOf(sitePages.origin)
        var isAsking = false
        webMessageBridge(BRIDGE, origins, BRIDGE) { message, proxy ->
            val index = message.substringBefore(':').toIntOrNull()
            if (index != null) {
                wanted?.takeIf { it.first == index }?.second?.complete(message.substringAfter(':'))
                return@webMessageBridge
            }
            val state = message.parseAs<ReaderState>()
            state.error?.let { reject(IOException(it)) }
            state.pages?.let { reader.complete(Reader(proxy, it)) }
            state.isAsking?.let {
                isAsking = it
                if (!it) hideFromUser()
            }
        }
        addJavaScriptOnEvent(asset("reader.js"), InjectionEvent.DOCUMENT_END, BRIDGE, origins)
        poll {
            if (isAsking) {
                if (showToUser(QUESTION_AREA)) {
                    lastUsed = TimeSource.Monotonic.markNow()
                } else if (lastUsed.elapsedNow() > ANSWER_TIMEOUT || runCatching { topActivity() }.isSuccess) {
                    // It waits for the app to be in front, where only a user who has just dismissed it doesn't see it
                    reject(IOException(ANSWER_MANUALLY))
                }
            }
            if (lastUsed.elapsedNow() > IDLE_TIMEOUT) resolve(Unit)
        }
    }

    suspend fun pageCount(): Int = reader.await(null, SESSION_READY_TIMEOUT).pages

    suspend fun page(index: Int, call: Call): ByteArray {
        val lockTimeout = if (reader.isCompleted) PAGE_TIMEOUT else SESSION_READY_TIMEOUT
        return withCancellablePageLock(
            mutex = pageMutex,
            timeout = lockTimeout,
            pollInterval = LOCK_POLL_INTERVAL,
            isCanceled = call::isCanceled,
            checkClosed = ::ensureSessionOpen,
        ) {
            val reader = reader.await(call, SESSION_READY_TIMEOUT)
            val page = CompletableDeferred<String>()
            wanted = index to page
            try {
                reader.proxy.postMessage(index.toString())
                Base64.decode(page.await(call, PAGE_TIMEOUT), Base64.DEFAULT)
            } finally {
                if (wanted?.second === page) wanted = null
            }
        }
    }

    private suspend fun ensureSessionOpen() {
        if (run.isCompleted) {
            run.await()
            throw IOException("The reader was closed, open the chapter again")
        }
    }

    private suspend fun <T> Deferred<T>.await(call: Call?, timeout: Duration): T {
        val started = TimeSource.Monotonic.markNow()
        lastUsed = started
        while (withTimeoutOrNull(CHECK_INTERVAL) { join() } == null) {
            if (call?.isCanceled() == true) throw IOException("Canceled")
            ensureSessionOpen()
            if (started.elapsedNow() > timeout) throw IOException("The site's reader did not show the page")
        }
        return await()
    }

    private class Reader(val proxy: WebMessageReplyProxy, val pages: Int)

    @Serializable
    private class ReaderState(val pages: Int?, val error: String?, val isAsking: Boolean?)

    companion object {
        private const val BRIDGE = "sakuraReader"

        private const val QUESTION_AREA = "#rate-limit-challenge > div"

        private const val ANSWER_MANUALLY = "Abra o capítulo na WebView para passar pela verificação"

        private val SESSION_TIMEOUT = 2.hours

        private val IDLE_TIMEOUT = 5.minutes

        private val SESSION_READY_TIMEOUT = 2.minutes

        private val PAGE_TIMEOUT = 45.seconds

        private val ANSWER_TIMEOUT = 1.minutes

        private val CHECK_INTERVAL = 500.milliseconds

        private val LOCK_POLL_INTERVAL = 100.milliseconds
    }
}

internal suspend fun <T> withCancellablePageLock(
    mutex: Mutex,
    timeout: Duration,
    pollInterval: Duration = 100.milliseconds,
    isCanceled: () -> Boolean,
    checkClosed: suspend () -> Unit,
    block: suspend () -> T,
): T {
    val started = TimeSource.Monotonic.markNow()
    while (!mutex.tryLock()) {
        if (isCanceled()) throw IOException("Canceled")
        checkClosed()
        if (started.elapsedNow() > timeout) throw IOException("The site's reader is busy, try again")
        delay(pollInterval)
    }
    try {
        if (isCanceled()) throw IOException("Canceled")
        checkClosed()
        return block()
    } finally {
        mutex.unlock()
    }
}
