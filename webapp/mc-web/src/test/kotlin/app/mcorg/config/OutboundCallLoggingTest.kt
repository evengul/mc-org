package app.mcorg.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory
import java.net.ConnectException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-637. Drives [OutboundHttp]'s real client configurations on a [MockEngine], and reads the
 * result back from logback — the root logger, so a line some other logger writes about the same
 * call (Ktor's own, at any level) is held to the same rules.
 */
class OutboundCallLoggingTest {
    private val secret = "SEEDED_SECRET_91c2"

    private lateinit var appender: ListAppender<ILoggingEvent>
    private val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    private var rootLevel: Level? = null

    @BeforeEach
    fun attach() {
        appender = ListAppender<ILoggingEvent>().also { it.start() }
        rootLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)
    }

    @AfterEach
    fun detach() {
        root.detachAppender(appender)
        root.level = rootLevel
    }

    private fun allText(): String = appender.list.joinToString("\n") { event ->
        buildString {
            append(event.formattedMessage)
            var t = event.throwableProxy
            while (t != null) {
                append('\n').append(t.className).append(": ").append(t.message)
                t = t.cause
            }
        }
    }

    private fun outboundLines(): List<String> =
        appender.list.map { it.formattedMessage }.filter { it.startsWith("outbound ") }

    private fun client(
        config: HttpClientConfig<MockEngineConfig>.() -> Unit,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = HttpClient(MockEngine) {
        engine { addHandler(handler) }
        config()
    }

    @Test
    fun `a call logs client, method, host, path, status, duration, attempt, bytes and call id`() = runBlocking {
        val api = client({ apiClientConfig() }) {
            respond("hello", HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "5"))
        }

        api.get("https://user.auth.xboxlive.com/user/authenticate")

        val line = outboundLines().single()
        assertTrue(line.startsWith("outbound client=api method=GET host=user.auth.xboxlive.com path=/user/authenticate status=200 ms="), line)
        assertTrue(line.endsWith(" attempt=1 call=- bytes=5"), line)
    }

    @Test
    fun `a response without Content-Length logs bytes as a dash`() = runBlocking {
        val api = client({ apiClientConfig() }) { respond("x", HttpStatusCode.OK) }

        api.get("https://api.minecraftservices.com/minecraft/profile")

        assertTrue(outboundLines().single().endsWith(" bytes=-"), outboundLines().single())
    }

    @Test
    fun `every retry attempt leaves its own line`() = runBlocking {
        var calls = 0
        val api = client({ apiClientConfig() }) {
            if (calls++ == 0) respond("", HttpStatusCode.ServiceUnavailable) else respond("ok", HttpStatusCode.OK)
        }

        api.get("https://xsts.auth.xboxlive.com/xsts/authorize")

        val lines = outboundLines()
        assertEquals(2, lines.size, lines.joinToString("\n"))
        assertTrue(" status=503 " in lines[0] && " attempt=1 " in lines[0], lines[0])
        assertTrue(" status=200 " in lines[1] && " attempt=2 " in lines[1], lines[1])
    }

    @Test
    fun `query string, headers and both bodies never reach the log`() = runBlocking {
        // Shaped like the Microsoft token exchange: the code and client secret travel in the body.
        val api = client({ apiClientConfig() }) {
            respond("""{"access_token":"$secret"}""", HttpStatusCode.OK)
        }

        api.post("https://login.live.com/oauth20_token.srf?code=$secret") {
            header(HttpHeaders.Authorization, "Bearer $secret")
            setBody("code=$secret&client_secret=$secret")
        }.bodyAsText()

        assertTrue(" path=/oauth20_token.srf " in outboundLines().single(), outboundLines().single())
        assertFalse(secret in allText(), allText())
    }

    @Test
    fun `a failure logs the exception class and not its message`() {
        val api = client({ apiClientConfig() }) { throw ConnectException("refused by $secret") }

        // A POST, so the retry leaves it alone and there is exactly one attempt.
        assertThrows<ConnectException> { runBlocking { api.post("https://login.live.com/oauth20_token.srf") } }

        val line = outboundLines().single()
        assertTrue(" error=ConnectException ms=" in line, line)
        assertFalse(secret in allText(), allText())
    }

    @Test
    fun `a request timeout still leaves a line`() {
        // The slowest calls are the ones this line exists for. HttpTimeout sits outside the Send
        // hook, so how its timeout reaches the hook decides whether they are logged at all.
        val slow = client({
            install(HttpTimeout) { requestTimeoutMillis = 100 }
            install(OutboundCallLogging) { client = API_CLIENT }
        }) {
            delay(5_000)
            respond("", HttpStatusCode.OK)
        }

        assertThrows<HttpRequestTimeoutException> { runBlocking { slow.get("https://user.auth.xboxlive.com/user/authenticate") } }

        val line = outboundLines().single()
        assertTrue(" error=HttpRequestTimeoutException " in line, line)
    }

    @Test
    fun `a webhook logs its delivery ids, never the callback path`() = runBlocking {
        val webhook = client({ webhookClientConfig() }) { respond("", HttpStatusCode.NoContent) }

        webhook.post("https://discord.example/api/webhooks/123/$secret") {
            attributes.put(OUTBOUND_DELIVERY_IDS, listOf(41L, 42L))
        }
        webhook.post("https://discord.example/api/webhooks/123/$secret")

        val (tagged, untagged) = outboundLines()
        assertTrue(tagged.startsWith("outbound client=webhook method=POST host=discord.example delivery=41 batch=2 status=204 "), tagged)
        assertTrue(" delivery=- batch=0 " in untagged, untagged)
        assertFalse("path=" in tagged || "path=" in untagged)
        assertFalse(secret in allText(), allText())
    }

    @Test
    fun `the textures client names itself`() = runBlocking {
        val textures = client({ texturesClientConfig() }) { respond("", HttpStatusCode.OK) }

        textures.get("https://textures.minecraft.net/texture/abc")

        assertTrue(outboundLines().single().startsWith("outbound client=textures method=GET host=textures.minecraft.net path=/texture/abc "))
    }
}
