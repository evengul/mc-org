package app.mcorg.config

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.ConnectException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-425. [apiClientConfig]'s retry policy on a [MockEngine] — the real configuration, not a copy.
 * [ApiRetryIT] drives the same policy through [DefaultApiProvider] on a real socket.
 */
class OutboundRetryPolicyTest {

    private fun api(handler: suspend (attempt: Int) -> Unit = {}, status: (attempt: Int) -> HttpStatusCode): Pair<HttpClient, () -> Int> {
        var attempts = 0
        val client = HttpClient(MockEngine) {
            engine {
                addHandler {
                    val attempt = ++attempts
                    handler(attempt)
                    respond("", status(attempt))
                }
            }
            apiClientConfig()
        }
        return client to { attempts }
    }

    @Test
    fun `a 429 is not retried`() = runBlocking {
        // The rate limiter's to act on (ApiProvider), not the retry's: retrying sent two more
        // requests into a throttle and hid the intermediate 429s from the limiter.
        val (client, attempts) = api { HttpStatusCode.TooManyRequests }

        val response: HttpResponse = client.get("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")

        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        assertEquals(1, attempts())
    }

    @Test
    fun `a 503 is still retried`() = runBlocking {
        val (client, attempts) = api { if (it == 1) HttpStatusCode.ServiceUnavailable else HttpStatusCode.OK }

        val response = client.get("https://xsts.auth.xboxlive.com/xsts/authorize")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(2, attempts())
    }

    @Test
    fun `a GET whose connection fails is retried`() = runBlocking {
        val (client, attempts) = api(handler = { if (it == 1) throw ConnectException("refused") }) { HttpStatusCode.OK }

        val response = client.get("https://api.minecraftservices.com/minecraft/profile")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(2, attempts())
    }

    @Test
    fun `a retry-safe POST with a body whose connection fails is retried`() = runBlocking {
        // The exception predicate reads method and RETRY_SAFE off the builder. It used to call
        // request.build() to get them, which is the path this pins with a body attached.
        val (client, attempts) = api(handler = { if (it == 1) throw ConnectException("refused") }) { HttpStatusCode.OK }

        val response = client.post("https://user.auth.xboxlive.com/user/authenticate") {
            attributes.put(RETRY_SAFE, true)
            setBody("""{"Properties":{}}""")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(2, attempts())
    }

    @Test
    fun `a POST whose connection fails is not retried`() {
        val (client, attempts) = api(handler = { throw ConnectException("refused") }) { HttpStatusCode.OK }

        assertThrows<ConnectException> {
            runBlocking { client.post("https://login.live.com/oauth20_token.srf") { setBody("code=x") } }
        }
        assertEquals(1, attempts())
    }

    @Test
    fun `the request timeout is one budget for every attempt and the backoff between them`() {
        // Pins the HttpTimeout-before-HttpRequestRetry install order. The first attempt fails fast
        // and the retry backs off ~2s; with the timeout outside the retry loop, the 300ms budget
        // runs out during that backoff. Swap the install order and the timeout is per attempt:
        // the backoff runs unbounded and the second attempt succeeds.
        val (client, attempts) = api(handler = { if (it == 1) throw ConnectException("refused") }) { HttpStatusCode.OK }

        val startedAt = System.nanoTime()
        assertThrows<HttpRequestTimeoutException> {
            runBlocking {
                client.get("https://user.auth.xboxlive.com/user/authenticate") { timeout { requestTimeoutMillis = 300 } }
            }
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertEquals(1, attempts())
        assertTrue(elapsedMs < 1_500, "took ${elapsedMs}ms; the request timeout must bound the backoff too")
    }

    @Test
    fun `a request timeout is not retried`() {
        val (client, attempts) = api(handler = { delay(5_000) }) { HttpStatusCode.OK }

        assertThrows<HttpRequestTimeoutException> {
            runBlocking {
                client.get("https://user.auth.xboxlive.com/user/authenticate") { timeout { requestTimeoutMillis = 200 } }
            }
        }
        assertEquals(1, attempts())
    }
}
