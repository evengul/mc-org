package app.mcorg.presentation.templated.error

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.div
import kotlinx.html.main
import kotlinx.html.p

/**
 * One message, set like any other page: the app's header, the page heading, a line of body text
 * and the way out, left-aligned in `main` (MCO-719). The heading is also the page's `<title>`, so
 * a tab and the page it shows say the same thing.
 *
 * @param user the signed-in player, when the request has one: they get the header's drawer. Null
 *   is the signed-out header, the mark alone.
 * @param signInHref on a page someone may read signed out, the visitor's header with its way in
 *   (MCO-691); see `appHeader`.
 */
fun errorPageLayout(
    heading: String,
    body: String,
    ctaText: String? = null,
    ctaHref: String? = null,
    user: TokenProfile? = null,
    signInHref: String? = null,
): String = pageShell(
    pageTitle = heading,
    user = user,
) {
    appHeader(user = user, signInHref = signInHref)
    main {
        container {
            div("error-page") {
                pageHeading(heading)
                p("error-page__body") { +body }
                if (ctaText != null && ctaHref != null) {
                    linkButton(ButtonVariant.PRIMARY, classes = "error-page__cta") {
                        href = ctaHref
                        +ctaText
                    }
                }
            }
        }
    }
}
