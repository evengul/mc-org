package app.mcorg.presentation.templated.dsl

import app.mcorg.domain.model.user.TokenProfile
import kotlinx.html.*

class BreadcrumbBuilder {
    internal val segments = mutableListOf<BreadcrumbSegment>()

    fun breadcrumb(label: String, href: String): BreadcrumbBuilder {
        segments.add(BreadcrumbSegment.Link(label, href))
        return this
    }

    fun link(label: String, href: String): BreadcrumbBuilder {
        segments.add(BreadcrumbSegment.Link(label, href))
        return this
    }

    fun current(label: String): BreadcrumbBuilder {
        segments.add(BreadcrumbSegment.Current(label))
        return this
    }

    operator fun div(next: BreadcrumbBuilder): BreadcrumbBuilder {
        segments.addAll(next.segments)
        return this
    }
}

sealed class BreadcrumbSegment {
    data class Link(val label: String, val href: String) : BreadcrumbSegment()
    data class Current(val label: String) : BreadcrumbSegment()
}

/**
 * World-level sections: the roadmap, which is what a world opens to (MCO-474), and its settings.
 * There was a Projects tab between them until MCO-692; the roadmap carries everything it had that
 * was worth keeping.
 */
fun FlowContent.worldTabs(worldId: Int, active: WorldTab, isWorldAdmin: Boolean = false) {
    nav("world-tabs") {
        attributes["aria-label"] = "World sections"
        // Settings is a section of the world like the roadmap, labelled in words where it used to
        // be a bare gear at the far end of the app header (MCO-540). Admins only: the route is
        // admin-gated, and a tab that answers 403 is worse than no tab.
        for (tab in WorldTab.entries.filter { it != WorldTab.SETTINGS || isWorldAdmin }) {
            val isActive = tab == active
            a(classes = if (isActive) "world-tabs__tab world-tabs__tab--active" else "world-tabs__tab") {
                href = "/worlds/$worldId${tab.path}"
                if (isActive) attributes["aria-current"] = "page"
                +tab.label
            }
        }
    }
}

/**
 * The world bar: sections on the left, the world's primary action on the right.
 *
 * "+ New project" lives here rather than in the project list's own toolbar (MCO-474) so it is
 * reachable from the roadmap — which is now what a world opens to, and was the one view with no
 * way to add anything.
 */
fun FlowContent.worldBar(
    worldId: Int,
    active: WorldTab,
    isWorldAdmin: Boolean = false,
    actions: (FlowContent.() -> Unit)? = null,
) {
    div("world-bar") {
        worldTabs(worldId, active, isWorldAdmin)
        if (actions != null) {
            div("world-bar__actions") { actions() }
        }
    }
}

enum class WorldTab(val label: String, val path: String) {
    ROADMAP("Roadmap", "/roadmap"),
    SETTINGS("Settings", "/settings"),
}

/**
 * The way back from a page that has a parent (D2's phone column, MCO-718): the project page goes
 * to the roadmap, project settings to the project, a design to Designs, a draft to My drafts,
 * Admin to Profile. Phone only — the desktop header has the breadcrumb for this.
 */
data class HeaderBack(val href: String, val label: String)

/**
 * The phone header's drawer holds the places the bar has no room for. [isWorldAdmin] and
 * [projectSettingsHref] come from what the route already resolved (the template never queries),
 * the superadmin check from the token. [worldCount] is shown beside Worlds when the page already
 * knows it; no page loads it just for the drawer.
 */
fun FlowContent.appHeader(
    worldName: String? = null,
    worldId: Int? = null,
    user: TokenProfile? = null,
    isWorldAdmin: Boolean = false,
    back: HeaderBack? = null,
    projectSettingsHref: String? = null,
    worldCount: Int? = null,
    /**
     * The page's name, for the phone bar's centre outside a world, where it would otherwise be
     * empty. The page draws its h1 with `pageHeading(titleInHeader = true)` alongside, so the
     * phone shows the name once, in the bar (mobile round). Ignored inside a world: the centre is
     * the world's name there.
     */
    pageName: String? = null,
    /**
     * For a page someone may read signed out (MCO-691): where "Sign in" goes, back to this page.
     * With no [user] it draws a visitor's shell, Designs and Sign in where a player has Profile
     * and the drawer. Without it a signed-out header is the mark alone (the status pages and
     * /privacy, MCO-719), since there is nothing there a visitor could open.
     */
    signInHref: String? = null,
    breadcrumbBlock: (BreadcrumbBuilder.() -> BreadcrumbBuilder)? = null
) {
    val showProfile = user != null
    val visitor = user == null && signInHref != null

    header("app-header") {
        div("app-header__desktop") {
            a(classes = "app-header__logo") {
                href = "/"
                attributes["aria-label"] = "Seam home"
                img(alt = "Seam", src = "/static/seam-lockup-horizontal.svg", classes = "app-header__logo-img") {
                    attributes["width"] = "111"
                    attributes["height"] = "40"
                }
            }

            if (breadcrumbBlock != null) {
                val builder = BreadcrumbBuilder()
                builder.breadcrumbBlock()
                nav("breadcrumb") {
                    for ((index, segment) in builder.segments.withIndex()) {
                        if (index > 0) {
                            span("breadcrumb__sep") {
                                attributes["aria-hidden"] = "true"
                                unsafe { +lucideSvg("chevron-right", 16) }
                            }
                        }
                        when (segment) {
                            is BreadcrumbSegment.Link -> a(classes = "breadcrumb__item") {
                                href = segment.href
                                +segment.label
                            }
                            is BreadcrumbSegment.Current -> span("breadcrumb__item breadcrumb__item--current") {
                                +segment.label
                            }
                        }
                    }
                }
            }

            if (visitor) {
                div("app-header__actions") {
                    a(classes = "app-header__link") {
                        href = "/designs"
                        +"Designs"
                    }
                    // In Profile's place (MCO-743, "A visitor at 1440").
                    linkButton(ButtonVariant.SECONDARY, href = signInHref, small = true) { +"Sign in" }
                }
            }
            // Signed out (the status pages and /privacy, MCO-719) the header is the mark alone.
            if (showProfile) {
                div("app-header__actions") {
                    a(classes = "app-header__link") {
                        href = "/designs"
                        +"Designs"
                    }
                    a(classes = "app-header__link app-header__profile") {
                        href = "/profile"
                        playerHeadSlot("player-head--header")
                        +"Profile"
                    }
                }
            }
        }
        div("app-header__mobile") {
            // Left: the way back where the page has a parent, the mark otherwise.
            if (back != null) {
                a(classes = "app-header__tap app-header__back") {
                    href = back.href
                    attributes["aria-label"] = "Back to ${back.label}"
                    +"←"
                }
            } else {
                a(classes = "app-header__tap app-header__mark") {
                    href = "/"
                    attributes["aria-label"] = "Seam home"
                    img(alt = "", src = "/static/seam-mark.svg", classes = "app-header__mark-img") {
                        attributes["width"] = "28"
                        attributes["height"] = "28"
                    }
                }
            }
            // Centre: the world name, linking to the roadmap; outside a world, the page's name.
            if (worldId != null) {
                a(classes = "app-header__world-name app-header__world-name--link") {
                    href = Link.Worlds.world(worldId).roadmap().to
                    +(worldName ?: "Seam")
                }
            } else if (pageName != null) {
                // Not a heading: the page's h1 is still in the page, hidden on a phone only.
                span("app-header__world-name") {
                    attributes["aria-hidden"] = "true"
                    +pageName
                }
            }
            if (user != null || visitor) {
                button(classes = "app-header__tap app-header__menu") {
                    type = ButtonType.button
                    attributes["aria-label"] = "Menu"
                    attributes["aria-haspopup"] = "dialog"
                    attributes["data-nav-drawer-open"] = NAV_DRAWER_ID
                    +"☰"
                }
            }
        }

        if (user != null) navDrawer(worldName, worldId, user, isWorldAdmin, projectSettingsHref, worldCount)
        else if (signInHref != null) visitorDrawer(signInHref)
    }
}

const val NAV_DRAWER_ID = "nav-drawer"

/**
 * A modal `dialog`, so Escape, focus containment and an inert page behind it come from the
 * browser; `nav-drawer.js` opens it and closes it on a scrim tap. Hidden above the phone
 * breakpoint, where the header has the links itself. Signed out there is no drawer at all.
 */
private fun FlowContent.navDrawer(
    worldName: String?,
    worldId: Int?,
    user: TokenProfile,
    isWorldAdmin: Boolean,
    projectSettingsHref: String?,
    worldCount: Int?,
) {
    dialog("nav-drawer") {
        id = NAV_DRAWER_ID
        attributes["aria-label"] = "Menu"
        div("nav-drawer__panel") {
            div("nav-drawer__top") {
                span("nav-drawer__identity") {
                    playerHeadSlot("player-head--drawer")
                    span("nav-drawer__player") { +user.minecraftUsername }
                }
                button(classes = "nav-drawer__close") {
                    type = ButtonType.button
                    attributes["aria-label"] = "Close menu"
                    attributes["data-nav-drawer-close"] = ""
                    +"×"
                }
            }
            nav("nav-drawer__nav") {
                attributes["aria-label"] = "Menu"
                if (worldId != null) {
                    div("nav-drawer__group") {
                        span("nav-drawer__group-label") { +(worldName ?: "World") }
                        drawerLink(Link.Worlds.world(worldId).roadmap().to, "Roadmap")
                        if (isWorldAdmin) drawerLink("/worlds/$worldId/settings", "World settings")
                        if (projectSettingsHref != null) drawerLink(projectSettingsHref, "Project settings")
                    }
                }
                div("nav-drawer__group") {
                    drawerLink("/worlds", "Worlds", count = worldCount)
                    drawerLink("/designs", "Designs")
                    // The review queue (MCO-311), for whoever decides on it. No count here: it
                    // would be a query on every page, and Designs carries the number.
                    if (user.isIdeaReviewer) drawerLink("/designs/review", "Review designs")
                    drawerLink("/profile", "Profile")
                    if (user.isSuperAdmin) drawerLink("/admin", "Admin")
                }
                div("nav-drawer__group nav-drawer__group--last") {
                    drawerLink("/auth/sign-out", "Sign out")
                }
            }
        }
    }
}

/**
 * A visitor's drawer (MCO-743 S1): the same dialog, holding only what they can open, and Sign in
 * at its foot where Sign out sits for a player.
 */
private fun FlowContent.visitorDrawer(signInHref: String) {
    dialog("nav-drawer") {
        id = NAV_DRAWER_ID
        attributes["aria-label"] = "Menu"
        div("nav-drawer__panel") {
            div("nav-drawer__top") {
                span("nav-drawer__identity nav-drawer__player nav-drawer__player--visitor") { +"Not signed in" }
                button(classes = "nav-drawer__close") {
                    type = ButtonType.button
                    attributes["aria-label"] = "Close menu"
                    attributes["data-nav-drawer-close"] = ""
                    +"×"
                }
            }
            nav("nav-drawer__nav") {
                attributes["aria-label"] = "Menu"
                div("nav-drawer__group") {
                    drawerLink("/designs", "Designs")
                }
                div("nav-drawer__group nav-drawer__group--last nav-drawer__sign-in") {
                    linkButton(ButtonVariant.PRIMARY, href = signInHref, classes = "nav-drawer__sign-in-button") {
                        +"Sign in with Microsoft"
                    }
                    p("nav-drawer__note") { +"Signing in brings you back to this page." }
                }
            }
        }
    }
}

/**
 * Where the player's head goes (MCO-722): 24 px before "Profile" in the header, 32 px before the
 * name in the drawer. The slot is empty until it asks `/profile/head` on load, and stays empty
 * (`:empty` hides it) when there is no head, so the name stands alone and no page render waits on
 * Mojang. The image it receives is served from our own origin.
 */
private fun FlowOrPhrasingContent.playerHeadSlot(sizeClass: String) {
    span("player-head $sizeClass") {
        attributes["hx-get"] = "/profile/head"
        attributes["hx-trigger"] = "load"
        attributes["hx-swap"] = "innerHTML"
        attributes["aria-hidden"] = "true"
    }
}

private fun FlowContent.drawerLink(href: String, label: String, count: Int? = null) {
    a(classes = "nav-drawer__link") {
        this.href = href
        span { +label }
        if (count != null) span("nav-drawer__count") { +count.toString() }
    }
}
