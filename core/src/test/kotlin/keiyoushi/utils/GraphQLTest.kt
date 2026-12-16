package keiyoushi.utils

import keiyoushi.network.call
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.IOException

class GraphQLTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun setUp() {
            // jsonInstance = Injekt.get(); the app's configuration.
            Injekt.addSingleton(
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                },
            )
        }
    }

    @Test
    fun interceptorErrorReachesSuspendCaller() {
        val client = OkHttpClient.Builder()
            // The app's UncaughtExceptionInterceptor: wraps anything that isn't an IOException
            .addInterceptor { chain ->
                try {
                    chain.proceed(chain.request())
                } catch (e: IOException) {
                    throw e
                } catch (e: Exception) {
                    throw IOException(e)
                }
            }
            .addInterceptor(GraphQLErrorInterceptor())
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"errors":[{"message":"RequiredPurchase"}]}""".toResponseBody(JSON_MEDIA_TYPE))
                    .build()
            }
            .build()
        val request = Request.Builder().url("https://example.com/graphql").build()

        val e = assertThrows(GraphQLException::class.java) {
            runBlocking { client.call(request) }
        }
        assertEquals("RequiredPurchase", e.message)
        // The caller's stack rides along; coroutine debug mode may copy the exception and keep the original as its cause
        val suppressed = generateSequence<Throwable>(e) { it.cause }.flatMap { it.suppressed.asSequence() }
        assertTrue(suppressed.any { s -> s.stackTrace.any { it.className.startsWith(GraphQLTest::class.java.name) } })
    }
}
