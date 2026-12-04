package app.mcorg.presentation.templated.error

import app.mcorg.pipeline.failure.SignOutReason
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** MCO-719: every status page is the app's shell around one message, with no card. */
class ErrorPagesTest {

    private val user = TestDataFactory.createTestTokenProfile()

    private val pages: Map<String, (app.mcorg.domain.model.user.TokenProfile?) -> String> = mapOf(
        "404" to { u -> notFoundPage(u) },
        "403" to { u -> forbiddenPage("No.", u) },
        "500" to { u -> serverErrorPage("abc", u) },
        "413" to { u -> uploadTooLargePage(u) },
        "banned" to { u -> bannedPage(u) },
        "generic" to { u -> errorPageLayout("Bad request", "Nope.", user = u) },
    )

    @Test
    fun `every status page renders the app header and no card or brand bar`() {
        for ((name, render) in pages) {
            for (u in listOf(null, user)) {
                val html = render(u)
                assertContains(html, "<header class=\"app-header\"", message = name)
                assertFalse(html.contains("error-brand-bar"), name)
                assertFalse(html.contains("error-page__card"), name)
                assertContains(html, "page-heading__title", message = name)
            }
        }
    }

    @Test
    fun `a signed-in player gets the drawer and a signed-out visitor the mark only`() {
        for ((name, render) in pages) {
            assertContains(render(user), "<dialog class=\"nav-drawer\"", message = name)
            val out = render(null)
            assertFalse(out.contains("<dialog class=\"nav-drawer\""), name)
            assertFalse(out.contains("app-header__menu"), name)
            assertContains(out, "app-header__mark", message = name)
        }
    }

    @Test
    fun `the copy is unchanged`() {
        val html = notFoundPage()
        assertContains(html, "Page not found")
        assertContains(html, "exist or has moved.")
        assertContains(html, "Back to worlds")
    }

    @Test
    fun `every sign-out reason renders the shell with its own words and Sign in again`() {
        for (reason in SignOutReason.entries) {
            val html = signOutPage(reason)
            assertContains(html, "app-header")
            assertTrue(html.contains("Sign in again"))
            assertFalse(html.contains("<dialog class=\"nav-drawer\""))
        }
    }
}
