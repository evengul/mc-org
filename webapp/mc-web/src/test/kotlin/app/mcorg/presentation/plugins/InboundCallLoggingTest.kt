package app.mcorg.presentation.plugins

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import app.mcorg.config.apiClientConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.header
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-637. The inbound line every request leaves, read back from logback rather than from the
 * format function, so a second line some other logger writes about the same call is caught too.
 */
class InboundCallLoggingTest {
    private val secret = "SEEDED_SECRET_7f3a"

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

    private fun allText(): String = appender.list.joinToString("\n") { it.formattedMessage }

    private fun inboundLines(): List<String> =
        appender.list.map { it.formattedMessage }.filter { it.startsWith("inbound ") }

    private val outbound = HttpClient(MockEngine) {
        engine { addHandler { respond("", HttpStatusCode.OK) } }
        apiClientConfig()
    }

    private fun withApp(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            configureMonitoring()
            routing {
                route("/worlds/{worldId}") {
                    get("/projects/{projectId}") { call.respondText("ok") }
                }
                route("/typed") {
                    header(HttpHeaders.Accept, "text/html") {
                        get("/page") { call.respondText("ok") }
                    }
                }
                post("/submit") { call.respondText(call.receiveText().length.toString()) }
                get("/signin") {
                    // The sign-in handlers reach Microsoft from a pipeline step on Dispatchers.IO.
                    withContext(Dispatchers.IO) { outbound.get("https://login.live.com/oauth20_token.srf") }
                    call.respondText("ok")
                }
                get("/judged/{verdict}") {
                    call.attributes.put(AUTH_VERDICT, AuthVerdict.valueOf(call.parameters["verdict"]!!))
                    call.respondText("ok")
                }
                get("/redirect") {
                    call.respondRedirect("https://login.example/authorize?state=$secret&client_id=x")
                }
            }
        }
        block()
    }

    @Test
    fun `a request logs method, path, route template, status, duration and call id`() = withApp {
        client.get("/worlds/7/projects/42") { header(HttpHeaders.XRequestId, "trace-abc") }

        val line = inboundLines().single()
        assertTrue(line.startsWith("inbound method=GET path=/worlds/7/projects/42 "), line)
        assertTrue(" route=/worlds/{worldId}/projects/{projectId} " in line, line)
        assertTrue(" status=200 " in line, line)
        assertTrue(Regex(" ms=\\d+ ").containsMatchIn(line), line)
        assertTrue(" call=trace-abc " in line, line)
        // AuthPlugin is not installed here, so nothing judged the session (MCO-828).
        assertTrue(" auth=- " in line, line)
        // What the request cost (MCO-635), last so the fields before it keep their places.
        assertTrue(Regex(" sql=\\d+ db_ms=\\d+ plans=\\d+ derive_ms=\\d+$").containsMatchIn(line), line)
    }

    @Test
    fun `an outbound call carries the call id of the request that caused it`() = withApp {
        client.get("/signin") { header(HttpHeaders.XRequestId, "signin-123") }

        val outboundLine = appender.list.map { it.formattedMessage }.single { it.startsWith("outbound ") }
        assertTrue(outboundLine.contains(" call=signin-123 "), outboundLine)
        assertTrue(" call=signin-123 " in inboundLines().single(), inboundLines().single())
    }

    @Test
    fun `a selector whose text holds a slash is dropped from the template`() = withApp {
        client.get("/typed/page") { header(HttpHeaders.Accept, "text/html") }

        assertTrue(" route=/typed/page " in inboundLines().single(), inboundLines().single())
    }

    @Test
    fun `an unmatched path logs route as a dash`() = withApp {
        client.get("/nowhere")

        val line = inboundLines().single()
        assertTrue(" route=- status=404 " in line, line)
    }

    @Test
    fun `query string, headers and body never reach the log`() = withApp {
        client.post("/submit?code=$secret") {
            header(HttpHeaders.Authorization, "Bearer $secret")
            header(HttpHeaders.Cookie, "mcorg_token=$secret")
            setBody("client_secret=$secret")
        }

        assertEquals(1, inboundLines().size, allText())
        assertTrue(" path=/submit " in inboundLines().single())
        assertFalse(secret in allText(), allText())
    }

    @Test
    fun `a redirect does not log its target`() = withApp {
        // Ktor's default format appended "-> <Location>", query string and all. The sign-in
        // redirect to Microsoft carries `state` there.
        client.config { followRedirects = false }.get("/redirect")

        assertTrue(" status=302 " in inboundLines().single())
        assertFalse(secret in allText(), allText())
        assertFalse("login.example" in allText(), allText())
    }

    @Test
    fun `a prefetch is tagged, and the header text is not logged`() = withApp {
        client.get("/worlds/1/projects/2") { header("Sec-Purpose", "prefetch;$secret") }
        client.get("/worlds/1/projects/3") { header("Purpose", "prefetch") }
        client.get("/worlds/1/projects/4")

        val (secPurpose, purpose, plain) = inboundLines()
        assertTrue(secPurpose.endsWith(" prefetch=1"), secPurpose)
        assertTrue(purpose.endsWith(" prefetch=1"), purpose)
        assertFalse("prefetch" in plain, plain)
        assertFalse(secret in allText(), allText())
    }

    @Test
    fun `each auth verdict is logged by its name`() = withApp {
        AuthVerdict.entries.forEach { client.get("/judged/${it.name}") }

        val logged = inboundLines().map { Regex(" auth=(\\S+) ").find(it)!!.groupValues[1] }
        assertEquals(listOf("none", "valid", "expired", "refused"), logged)
    }
}
