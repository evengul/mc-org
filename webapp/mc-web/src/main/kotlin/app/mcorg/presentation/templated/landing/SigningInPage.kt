package app.mcorg.presentation.templated.landing

import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.*

/**
 * Shown while the sign-in chain runs (MCO-772). `sign-in-forward.js` reads [forwardTo] and moves on
 * with `location.replace`, so the back button never returns here; without script, a meta refresh
 * does the same. Only one of the two can run, since a `<noscript>` body is inert text when script
 * is on — two forwards would spend the single-use code twice.
 *
 * [forwardTo] carries the authorization code, so it appears only in attributes, never as text.
 */
fun signingInPage(forwardTo: String): String = pageShell(pageTitle = "Signing you in") {
    appHeader()
    main {
        container {
            div("error-page") {
                attributes["data-sign-in-forward"] = forwardTo
                pageHeading("Signing you in…")
                div("modal__progress") {
                    attributes["role"] = "status"
                    span("modal__progress-spinner") { attributes["aria-hidden"] = "true" }
                    +"Checking with Microsoft, Xbox and Minecraft. This takes a few seconds."
                }
                noScript {
                    meta {
                        httpEquiv = "refresh"
                        content = "0;url=$forwardTo"
                    }
                    p("error-page__body") {
                        a(href = forwardTo) { +"Continue signing in" }
                    }
                }
            }
        }
    }
}
