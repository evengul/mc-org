package app.mcorg.presentation.templated.dsl

import app.mcorg.domain.model.user.TokenProfile
import kotlinx.html.*
import kotlinx.html.h1
import kotlinx.html.p
import kotlinx.html.stream.createHTML

internal const val HTMX_CONFIG =
    """{"implicitInheritance": true, "noSwap": [204, 304, "4xx", "5xx"], "includeIndicatorCSS": false}"""

/** A page's `<title>`: the page first and the brand last, "Roadmap | Seam" (MCO-616). */
internal fun documentTitle(page: String?): String = if (page == null) "Seam" else "$page | Seam"

/** @param pageTitle the page's own name; the shell appends the brand ([documentTitle]). */
fun pageShell(
    pageTitle: String? = null,
    user: TokenProfile? = null,
    indexable: Boolean = false,
    body: BODY.() -> Unit
): String {
    return "<!DOCTYPE html>\n" + createHTML().html {
        lang = "en"
        head {
            meta { charset = "utf-8" }
            meta {
                name = "viewport"
                content = "width=device-width, initial-scale=1"
            }
            // The app is behind auth and not a marketing surface — keep it out
            // of search indexes so seam.gg stays the canonical result. A public page
            // someone may search for (/privacy) opts back in.
            if (!indexable) {
                meta {
                    name = "robots"
                    content = "noindex"
                }
            }
            title { +documentTitle(pageTitle) }
            meta {
                name = "theme-color"
                content = "#EBE1C8"
            }
            link {
                rel = "icon"
                type = "image/svg+xml"
                href = "/static/seam-favicon.svg"
            }
            link {
                rel = "icon"
                type = "image/png"
                href = "/static/favicon-32.png"
                attributes["sizes"] = "32x32"
            }
            link {
                rel = "apple-touch-icon"
                href = "/static/seam-icon-180.png"
                attributes["sizes"] = "180x180"
            }
            // Home-screen install: the manifest makes it open standalone (no browser chrome) on iOS
            // and Android. No service worker — the app is server-rendered behind auth, so there is
            // nothing useful to show offline.
            link {
                rel = "manifest"
                href = "/static/manifest.webmanifest"
                // A manifest is fetched without credentials unless asked to, and the preview
                // deploy's PreviewGate answers an unauthenticated /static request with 401.
                attributes["crossorigin"] = "use-credentials"
            }
            meta {
                name = "apple-mobile-web-app-title"
                content = "Seam"
            }
            // One bundle at one content-hashed URL. There is deliberately no per-page list any
            // more — see StylesheetBundle for what that list cost.
            link {
                rel = "stylesheet"
                href = StylesheetBundle.href()
            }
            // Read once, when htmx loads, so it has to come before the script.
            //
            // implicitInheritance: htmx 4 made attribute inheritance opt-in (`hx-target:inherited`).
            // Containers here still set hx-target/hx-swap for the elements inside them.
            //
            // noSwap: htmx 4 swaps a 4xx/5xx into the target like any other response. Listing them
            // keeps htmx 2's "an error swaps nothing", so an error body cannot land in a list row.
            // Out-of-band swaps still run, which is how refusal alerts and field messages arrive
            // (ErrorHandler.kt), and an element's own `hx-status:<code>` still overrides it.
            //
            // includeIndicatorCSS: htmx's injected indicator rule also sets visibility:hidden,
            // which modal.css's own `.htmx-indicator` utility does not undo.
            meta {
                name = "htmx-config"
                content = HTMX_CONFIG
            }
            script {
                src = "https://cdn.jsdelivr.net/npm/htmx.org@4.0.0/dist/htmx.min.js"
                integrity = "sha384-BvJpBiO8Kh31EqtJe5DRIeWrHWnCGkwytKs9NKFi86Hhw96dEqdEMzZDeK9iEGTc"
                crossorigin = ScriptCrossorigin.anonymous
            }
            script {
                src = ScriptBundle.href()
                defer = true
            }
        }
        body {
            navProgress()
            confirmModal()
            alertContainer()
            body()
            siteFooter()
        }
    }
}

fun FlowContent.container(block: FlowContent.() -> Unit) {
    div("container") { block() }
}

fun FlowContent.surface(block: FlowContent.() -> Unit) {
    div("surface") { block() }
}

fun FlowContent.divider() {
    div("divider") {}
}

/**
 * The page's one visible h1 (MCO-721): 24 px, naming the view or the object, never what the header
 * already says. [meta] is at most one line of values joined by " · " under it; [actions] sit to the
 * right. Pages do not build their own h1 — the one exception is the project name, whose inline
 * editor needs the h1 inside its own swap target, and which draws it with [pageHeadingTitle].
 */
fun FlowContent.pageHeading(
    title: String,
    meta: String? = null,
    /** The meta line when it is more than text: a badge, meters, a link (the project header, MCO-735). Wins over [meta]. */
    metaContent: (FlowContent.() -> Unit)? = null,
    /**
     * The page's name is in the phone header's centre (`appHeader(pageName = …)`), so on a phone
     * the h1 is hidden visually and kept for screen readers; the meta line and actions stay.
     */
    titleInHeader: Boolean = false,
    actions: (FlowContent.() -> Unit)? = null,
) {
    div(if (titleInHeader) "page-heading page-heading--title-in-header" else "page-heading") {
        div("page-heading__text") {
            pageHeadingTitle(title)
            if (metaContent != null) {
                div("page-heading__meta page-heading__meta--rich") { metaContent() }
            } else {
                meta?.takeIf { it.isNotBlank() }?.let { p("page-heading__meta") { +it } }
            }
        }
        actions?.let { div("page-heading__actions") { it() } }
    }
}

/** The h1 itself, for the one place that cannot go through [pageHeading] (the project name's inline edit). */
fun FlowContent.pageHeadingTitle(title: String) {
    h1("page-heading__title") { +title }
}
