package app.mcorg.presentation.templated.legal

import app.mcorg.presentation.handler.handleGetPrivacy
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.templated.dsl.NOT_OFFICIAL_MINECRAFT
import app.mcorg.presentation.templated.dsl.SeamOwner
import app.mcorg.presentation.templated.dsl.pageShell
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import kotlinx.html.p
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * MCO-660 and MCO-662: the Mojang line, who answers for Seam, and a privacy page someone who is
 * not signed in can read.
 */
class PrivacyPageTest {

    @Test
    fun `Every page carries the not-official line, the owner and the contact address`() {
        val html = pageShell { p { +"any page" } }

        assertContains(html, NOT_OFFICIAL_MINECRAFT)
        assertContains(html, SeamOwner.NAME)
        assertContains(html, "mailto:${SeamOwner.CONTACT_EMAIL}")
        assertContains(html, "href=\"/privacy\"")
    }

    @Test
    fun `The privacy page says Seam keeps the skin address and the head made from it`() {
        val body = privacyPage()
        assertContains(body, "web address of your active Minecraft skin")
        assertContains(body, "small picture of your skin's face")
    }

    /**
     * MCO-691 opened the catalog and shared designs to visitors, and the page went on saying the
     * opposite: shared designs "visible to everyone signed in", and nothing visible signed out.
     */
    @Test
    fun `The privacy page says shared designs are readable without signing in`() {
        val body = privacyPage()
        assertContains(body, "visible to everyone, signed in or not")
        assertFalse(body.contains("Nothing in Seam is visible to someone who is not signed in, apart from this page."))
    }

    /** MCO-774: a world share is a new audience, so the page has to name it. */
    @Test
    fun `The privacy page says a design shared with a world is visible to its members`() {
        assertContains(privacyPage(), "A design you share with a world is visible to that world's members.")
    }

    @Test
    fun `The privacy page names where the logs go and how long they are kept`() {
        val body = privacyPage()
        assertContains(body, "Axiom keeps the app's logs, in Frankfurt")
        assertContains(body, "They are kept for 30 days, then deleted.")
        assertContains(body, "at most 30 days later")
    }

    @Test
    fun `The privacy page says how long the sign-in cookie lasts`() {
        assertContains(privacyPage(), "It expires after 7 days without a visit, and at the latest 30 days after you signed in.")
    }

    @Test
    fun `The privacy page says how to report a file and what a report keeps`() {
        val body = privacyPage()
        assertContains(body, "id=\"uploads\"")
        assertContains(body, "Report this file")
        assertContains(body, "deleted as soon as the report is dealt with")
    }

    @Test
    fun `The privacy page is readable signed out`() = testApplication {
        val client = createClient { followRedirects = false }
        routing {
            install(AuthPlugin)
            get("/privacy") { call.handleGetPrivacy() }
        }

        val response = client.get("/privacy")

        assertEquals(HttpStatusCode.OK, response.status, "AuthPlugin must not bounce /privacy to sign-in")
        val body = response.bodyAsText()
        assertContains(body, "<h1 class=\"page-heading__title\">Privacy</h1>")
        assertContains(body, SeamOwner.CONTACT_EMAIL)
    }

    @Test
    fun `The privacy page has the app header, with a drawer only for a signed-in player`() {
        val signedOut = privacyPage()
        assertContains(signedOut, "app-header")
        assertFalse(signedOut.contains("landing-brand-bar"))
        assertFalse(signedOut.contains("<dialog class=\"nav-drawer\""))
        val signedIn = privacyPage(app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile())
        assertContains(signedIn, "<dialog class=\"nav-drawer\"")
    }

    @Test
    fun `The privacy page can be found by search, the app cannot`() {
        assertFalse(privacyPage().contains("noindex"), "someone searching for Seam's privacy policy should find it")
        assertContains(pageShell { p { +"any page" } }, "noindex")
    }

    @Test
    fun `Only the exact path is exempt from sign-in`() = testApplication {
        val client = createClient { followRedirects = false }
        routing {
            install(AuthPlugin)
            get("/privacy/anything") { call.handleGetPrivacy() }
        }

        assertEquals(HttpStatusCode.Found, client.get("/privacy/anything").status)
    }
}
