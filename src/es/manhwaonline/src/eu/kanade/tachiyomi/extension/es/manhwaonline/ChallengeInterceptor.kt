package eu.kanade.tachiyomi.extension.es.manhwaonline

import keiyoushi.utils.TURNSTILE_AREA
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.runWebViewBlocking
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class ChallengeInterceptor(
    private val baseUrl: String,
    private val cookieJar: CookieJar,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val sentClearance = clearance(request.url)
        val response = chain.proceed(request)
        if (!response.isChallenge()) return response
        response.close()
        synchronized(this) {
            // Another request may have passed the check meanwhile
            if (clearance(request.url) == sentClearance) solve(chain, request, sentClearance)
        }
        val retry = chain.proceed(request)
        if (retry.isChallenge()) {
            retry.close()
            throw IOException(CHALLENGE_ERROR)
        }
        return retry
    }

    private fun Response.isChallenge() = header("cf-mitigated") == "challenge"

    private fun clearance(url: HttpUrl): String? = cookieJar.loadForRequest(url)
        .firstOrNull { it.name == "cf_clearance" }?.value

    private fun solve(chain: Interceptor.Chain, request: Request, oldClearance: String?) {
        try {
            runWebViewBlocking<Unit>(chain.call(), timeout = 60.seconds) {
                userAgent = request.header("User-Agent")!!

                fun passed() = clearance(request.url).let { it != null && it != oldClearance }

                onPageFinished {
                    evaluateJs("document.readyState === 'complete' && !window._cf_chl_opt") { unchallenged ->
                        if (unchallenged == "true" && !passed()) reject(IOException(CHALLENGE_ERROR))
                    }
                }

                var challengedAt: TimeMark? = null
                var shown = false
                poll {
                    if (passed()) return@poll resolve(Unit)
                    val since = challengedAt ?: return@poll evaluateJs("!!window._cf_chl_opt") { challenged ->
                        if (challenged == "true") challengedAt = TimeSource.Monotonic.markNow()
                    }
                    // Shown once: the whole page would show once the ticked checkbox is gone
                    if (!shown && since.elapsedNow() >= TAP_GRACE) {
                        if (showToUser(TURNSTILE_AREA)) shown = true else reject(IOException(CHALLENGE_ERROR))
                    }
                }

                // The chapter list is a POST, which a WebView can't load
                loadUrl(if (request.method == "GET") request.url.toString() else baseUrl)
            }
        } catch (e: WebViewTimeoutException) {
            throw IOException(CHALLENGE_ERROR, e)
        } catch (e: Exception) {
            throw e as? IOException ?: IOException(e.message, e)
        }
    }

    companion object {
        private val TAP_GRACE = 5.seconds
        private const val CHALLENGE_ERROR = "Abre un capítulo en WebView y marca la casilla de Cloudflare"
    }
}
