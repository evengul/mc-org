package app.mcorg.config

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import io.ktor.http.ContentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * MCO-354 — bounded retry on outbound HTTP.
 *
 * Nothing was retried before this: the sign-in chain is five sequential calls across four
 * providers, and any one of them returning 502 ended the flow at `?error=external_api_error`.
 *
 * The delicate part is scope, not mechanism. Retrying everything would replay the Microsoft token
 * exchange, which spends a single-use authorization `code` — turning a recoverable blip into a
 * guaranteed failure. These tests pin both halves: that transient failures are retried, and that
 * the things which must not be retried are not.
 */
@WireMockTest
class ApiRetryIT {

    @Serializable
    data class Payload(val value: String)

    private lateinit var wireMock: WireMock
    private lateinit var baseUrl: String

    @BeforeEach
    fun setup(info: WireMockRuntimeInfo) {
        wireMock = info.wireMock
        baseUrl = info.httpBaseUrl
    }

    /** The real provider against a real socket — the retry lives on the shared client, so a fake would prove nothing. */
    private fun provider() = DefaultApiProvider(TestApiConfig(baseUrl))

    private val okBody = """{"value":"ok"}"""

    @Test
    fun `a GET that returns 503 then 200 succeeds`() {
        wireMock.register(
            WireMock.get("/flaky").inScenario("flaky")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(WireMock.aResponse().withStatus(503))
                .willSetStateTo("recovered")
        )
        wireMock.register(
            WireMock.get("/flaky").inScenario("flaky")
                .whenScenarioStateIs("recovered")
                .willReturn(WireMock.aResponse().withStatus(200).withBody(okBody))
        )

        val result = runBlocking {
            provider().get<Unit, Payload>("$baseUrl/flaky").process(Unit)
        }

        val success = assertIs<Result.Success<Payload>>(result)
        assertEquals("ok", success.value.value)
        wireMock.verifyThat(2, WireMock.getRequestedFor(WireMock.urlEqualTo("/flaky")))
    }

    @Test
    fun `a GET that returns 400 is not retried`() {
        // Every 4xx means "this request is wrong", and it will be exactly as wrong next time.
        wireMock.register(WireMock.get("/bad").willReturn(WireMock.aResponse().withStatus(400)))

        val result = runBlocking {
            provider().get<Unit, Payload>("$baseUrl/bad").process(Unit)
        }

        assertIs<Result.Failure<AppFailure.ApiError>>(result)
        wireMock.verifyThat(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/bad")))
    }

    @Test
    fun `a POST is not retried by default`() {
        // The property that protects the Microsoft token exchange. If this ever flips to retrying
        // by default, that call starts replaying a spent authorization code.
        wireMock.register(WireMock.post("/exchange").willReturn(WireMock.aResponse().withStatus(503)))

        val result = runBlocking {
            provider().post<Unit, Payload>("$baseUrl/exchange").process(Unit)
        }

        assertIs<Result.Failure<AppFailure.ApiError>>(result)
        wireMock.verifyThat(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/exchange")))
    }

    @Test
    fun `a POST marked retrySafe is retried`() {
        // What the Xbox, XSTS and Minecraft token calls opt into: they re-present a token already
        // held rather than spending anything.
        wireMock.register(
            WireMock.post("/handshake").inScenario("handshake")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(WireMock.aResponse().withStatus(502))
                .willSetStateTo("recovered")
        )
        wireMock.register(
            WireMock.post("/handshake").inScenario("handshake")
                .whenScenarioStateIs("recovered")
                .willReturn(WireMock.aResponse().withStatus(200).withBody(okBody))
        )

        val result = runBlocking {
            provider().post<Unit, Payload>("$baseUrl/handshake", retrySafe = true).process(Unit)
        }

        assertIs<Result.Success<Payload>>(result)
        wireMock.verifyThat(2, WireMock.postRequestedFor(WireMock.urlEqualTo("/handshake")))
    }

    /*
     * MCO-425. A 429 is not retried. On a config that opts in (piston-meta), it closes the
     * provider's gate for that host; on the others (the sign-in hosts) it is returned and nothing
     * else changes.
     *
     * The limiter is process-wide and keyed by ApiConfig.baseUrl, so these use a base URL of their
     * own: a gate one of them closes must not refuse the other tests' calls to the same WireMock.
     */
    private fun gatedProvider(key: String) =
        DefaultApiProvider(TestApiConfig("$baseUrl/gate-$key", gatesOnTooManyRequests = true))

    @Test
    fun `a 429 on a host that does not gate is returned once, and does not refuse the next caller`() {
        // The sign-in hosts: one player's throttle must not become every player's failed sign-in.
        wireMock.register(
            WireMock.get("/per-account").willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "900"))
        )
        val provider = DefaultApiProvider(TestApiConfig("$baseUrl/no-gate"))

        val first = runBlocking { provider.get<Unit, Payload>("$baseUrl/per-account").process(Unit) }
        val second = runBlocking { provider.get<Unit, Payload>("$baseUrl/per-account").process(Unit) }

        assertEquals(429, assertIs<AppFailure.ApiError.HttpError>(assertIs<Result.Failure<AppFailure.ApiError>>(first).error).statusCode)
        assertEquals(429, assertIs<AppFailure.ApiError.HttpError>(assertIs<Result.Failure<AppFailure.ApiError>>(second).error).statusCode)
        // Two calls, two requests: neither was retried, and the second was not refused locally.
        wireMock.verifyThat(2, WireMock.getRequestedFor(WireMock.urlEqualTo("/per-account")))
    }

    @Test
    fun `a 429 is sent once, and the next call is refused locally until Retry-After has passed`() {
        wireMock.register(
            WireMock.get("/throttled").willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "30"))
        )
        val provider = gatedProvider("retry-after")

        val first = runBlocking { provider.get<Unit, Payload>("$baseUrl/throttled").process(Unit) }
        val second = runBlocking { provider.get<Unit, Payload>("$baseUrl/throttled").process(Unit) }

        val error = assertIs<Result.Failure<AppFailure.ApiError>>(first).error
        assertEquals(429, assertIs<AppFailure.ApiError.HttpError>(error).statusCode)
        assertEquals(AppFailure.ApiError.RateLimitExceeded, assertIs<Result.Failure<AppFailure.ApiError>>(second).error)
        // One request in total: the 429 was not retried, and the second call never left the process.
        wireMock.verifyThat(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/throttled")))
    }

    @Test
    fun `a 429 without Retry-After still closes the gate`() {
        // None of the upstreams sends X-Ratelimit-*, so a bare 429 is the only signal there is.
        wireMock.register(WireMock.get("/bare-429").willReturn(WireMock.aResponse().withStatus(429)))
        val provider = gatedProvider("bare")

        runBlocking { provider.get<Unit, Payload>("$baseUrl/bare-429").process(Unit) }
        val second = runBlocking { provider.get<Unit, Payload>("$baseUrl/bare-429").process(Unit) }

        assertEquals(AppFailure.ApiError.RateLimitExceeded, assertIs<Result.Failure<AppFailure.ApiError>>(second).error)
        wireMock.verifyThat(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/bare-429")))
    }

    @Test
    fun `a 429 with Retry-After 0 lets the next call through`() {
        wireMock.register(
            WireMock.get("/brief").inScenario("brief")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(WireMock.aResponse().withStatus(429).withHeader("Retry-After", "0"))
                .willSetStateTo("open")
        )
        wireMock.register(
            WireMock.get("/brief").inScenario("brief")
                .whenScenarioStateIs("open")
                .willReturn(WireMock.aResponse().withStatus(200).withBody(okBody))
        )
        val provider = gatedProvider("zero")

        runBlocking { provider.get<Unit, Payload>("$baseUrl/brief").process(Unit) }
        // No sleep: "retry now" closes nothing. (The same-clock-tick case this guards against
        // cannot be produced over a socket; deleting the guard does not fail this test.)
        val second = runBlocking { provider.get<Unit, Payload>("$baseUrl/brief").process(Unit) }

        assertIs<Result.Success<Payload>>(second)
        wireMock.verifyThat(2, WireMock.getRequestedFor(WireMock.urlEqualTo("/brief")))
    }

    @Test
    fun `retries are bounded and the whole thing stays inside the request timeout`() {
        // An upstream that is down rather than flaky must not multiply into a long wait: three
        // attempts total, and the backoff has to fit inside the existing 30s budget.
        wireMock.register(WireMock.get("/down").willReturn(WireMock.aResponse().withStatus(503)))

        val startedAt = System.nanoTime()
        val result = runBlocking {
            provider().get<Unit, Payload>("$baseUrl/down").process(Unit)
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertIs<Result.Failure<AppFailure.ApiError>>(result)
        wireMock.verifyThat(3, WireMock.getRequestedFor(WireMock.urlEqualTo("/down")))
        assertTrue(elapsedMs < 30_000, "an all-failing upstream took ${elapsedMs}ms; must stay bounded")
    }
}
