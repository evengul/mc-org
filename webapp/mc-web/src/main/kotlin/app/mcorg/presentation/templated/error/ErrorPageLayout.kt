package app.mcorg.presentation.templated.error

import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.header
import kotlinx.html.main
import kotlinx.html.p

/** The heading is also the page's `<title>`, so a tab and the page it shows say the same thing. */
fun errorPageLayout(
    heading: String,
    body: String,
    ctaText: String? = null,
    ctaHref: String? = null,
): String = pageShell(
    pageTitle = heading,
) {
    header("error-brand-bar") {
        a(classes = "error-brand-bar__logo") {
            href = "/"
            +"Seam"
        }
    }
    main {
        div("error-page") {
            div("error-page__card") {
                h1("error-page__heading") { +heading }
                p("error-page__body") { +body }
                if (ctaText != null && ctaHref != null) {
                    errorPageCta(ctaText, ctaHref)
                }
            }
        }
    }
}

private fun FlowContent.errorPageCta(text: String, target: String) {
    linkButton(ButtonVariant.PRIMARY, classes = "error-page__cta") {
        href = target
        +text
    }
}
