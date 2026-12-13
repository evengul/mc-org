package app.mcorg.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import io.ktor.http.HttpMethod
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * MCO-845: a design search sends what the player typed as a query string, and logging.md keeps
 * query strings out of every log. The provider's failure lines name the URL without it, and an
 * exception whose message would repeat it is logged by its type only.
 */
@WireMockTest
class ApiProviderQueryLoggingTest {
    private val secret = "SEEDED_QUERY_7f3a"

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

    @Test
    fun `a failed request logs its URL without the query`(info: WireMockRuntimeInfo) {
        info.wireMock.register(WireMock.get(WireMock.urlPathEqualTo("/search")).willReturn(WireMock.aResponse().withStatus(404).withBody("not found")))
        val provider = DefaultApiProvider(TestApiConfig(info.httpBaseUrl))

        runBlocking { provider.request<Unit>(HttpMethod.Get, "${info.httpBaseUrl}/search?q=$secret").process(Unit) }

        val text = allText()
        assertContains(text, "/search")
        assertFalse(text.contains(secret), text)
    }

    @Test
    fun `a request that throws logs neither its query nor the exception's message`() {
        // Nothing listens on port 1: the connection is refused.
        val provider = DefaultApiProvider(TestApiConfig("http://127.0.0.1:1"))

        runBlocking { provider.request<Unit>(HttpMethod.Get, "http://127.0.0.1:1/search?q=$secret").process(Unit) }

        val text = allText()
        assertContains(text, "API request failed")
        assertFalse(text.contains(secret), text)
    }
}
