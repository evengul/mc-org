package app.mcorg.presentation.templated.landing

import app.mcorg.pipeline.failure.SignInError
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.figure
import kotlinx.html.h1
import kotlinx.html.header
import kotlinx.html.id
import kotlinx.html.img
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span

fun landingPage(microsoftUrl: String, error: SignInError? = null): String = pageShell(
    pageTitle = "Sign in",
) {
    header("landing-brand-bar") {
        // The lockup the app header draws, not the word in body type: the sign-in page is the first
        // the app shows, and it showed no logo at all (mobile round).
        a(classes = "landing-brand-bar__logo") {
            href = "/"
            attributes["aria-label"] = "Seam home"
            img(alt = "Seam", src = "/static/seam-lockup-horizontal.svg", classes = "landing-brand-bar__logo-img") {
                attributes["width"] = "111"
                attributes["height"] = "40"
            }
        }
    }
    main {
        container {
            div("landing-page") {
                landingHero(microsoftUrl, error)
            }
        }
    }
}

private fun kotlinx.html.FlowContent.landingHero(microsoftUrl: String, error: SignInError?) {
    div("landing-hero") {
        h1("landing-hero__title") {
            +"Know what a build takes before you start it."
        }
        // After a failed sign-in the reason takes the pitch's place: whoever comes back from one
        // already knows what Seam is, and this is the line they read first (MCO-625).
        if (error != null) {
            div("landing-hero__error") {
                id = "sign-in-error"
                attributes["role"] = "alert"
                span("landing-hero__error-label") { +"Sign-in stopped" }
                p("landing-hero__error-body") { +error.message }
            }
        } else {
            p("landing-hero__tagline") {
                +"Add a build or drop in its schematic. Seam works out what to gather and where each item comes from."
            }
        }
        a(classes = "btn-microsoft landing-hero__cta") {
            href = microsoftUrl
            attributes["aria-label"] = "Sign in with Microsoft"
            img(classes = "btn-microsoft__logo") {
                src = "/static/icons/Microsoft_Logo_48x48.svg"
                alt = ""
                attributes["aria-hidden"] = "true"
            }
            span { +"Sign in with Microsoft" }
        }
        p("landing-hero__learn-more") {
            +"New to Seam? "
            a {
                href = "https://seam.gg"
                +"See how it works"
            }
        }
    }
    // The product, not a hero formula (MCO-659, verdict I): one group of a real plan's work list,
    // captured from the app. It goes stale when the project page is redrawn (MCO-611), and is
    // re-captured then.
    figure("landing-shot") {
        img(classes = "landing-shot__img") {
            src = "/static/sign-in-work-list.png"
            alt = "A Seam work list: blocks to gather with the amount still needed, where each comes from, and a Log button per row, then the small jobs as chips."
            attributes["width"] = "1048"
            attributes["height"] = "398"
        }
    }
}
