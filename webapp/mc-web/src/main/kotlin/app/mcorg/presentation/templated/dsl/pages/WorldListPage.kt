package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.emptyNote
import app.mcorg.presentation.templated.dsl.emptyState
import app.mcorg.presentation.templated.dsl.modal
import app.mcorg.presentation.templated.dsl.modalActions
import app.mcorg.presentation.templated.dsl.styledButton
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.isDemoUserInProduction
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.invite.Invite
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.world.commonsteps.WorldProjectPeek
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.projectStateBadge
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.lucide
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.worldTally
import app.mcorg.presentation.templated.dsl.components.pendingInvitationsSection
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import kotlinx.html.ButtonType
import kotlinx.html.form
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.b
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.textArea
import kotlinx.html.ul

fun worldListPage(
    user: TokenProfile,
    worlds: List<World>,
    supportedVersions: List<MinecraftVersion.Release>,
    pendingInvitations: List<Invite> = emptyList(),
    heroPeek: List<WorldProjectPeek> = emptyList(),
): String = pageShell(
    pageTitle = "Worlds",
    user = user,
) {
    appHeader(user = user, worldCount = worlds.size)
    main {
        container {
            div {
                id = "worlds-content"
                worldsContent(user, worlds, supportedVersions, pendingInvitations, heroPeek)
            }
        }
    }
}

fun FlowContent.worldsContent(
    user: TokenProfile,
    worlds: List<World>,
    supportedVersions: List<MinecraftVersion.Release>,
    pendingInvitations: List<Invite> = emptyList(),
    heroPeek: List<WorldProjectPeek> = emptyList(),
    justCreatedWorldId: Int? = null,
) {
    div("worlds-main") {
        pendingInvitationsSection(pendingInvitations)

        if (worlds.isEmpty()) {
            worldsEmptyState(user, supportedVersions)
        } else {
            val justCreated = justCreatedWorldId?.let { id -> worlds.firstOrNull { it.id == id } }
            if (justCreated != null) {
                div("callout callout--success worlds-callout") {
                    attributes["role"] = "note"
                    div("callout__body") {
                        span("callout__lead") { +"${justCreated.name} is ready." }
                        +" Open it to plan your first project."
                    }
                }
            }

            div("worlds-head") {
                pageHeading("Worlds", "${worlds.size} world${if (worlds.size == 1) "" else "s"}") {
                    newWorldButton(user, primary = false, label = "New world")
                }
            }

            val hero = worlds.first()
            worldHero(
                world = hero,
                peek = heroPeek,
                fresh = hero.id == justCreatedWorldId,
                lead = worlds.size > 1,
            )

            val others = worlds.drop(1)
            if (others.isNotEmpty()) {
                sectionHeading("Other worlds", classes = "worlds-subsection")
                div("worlds-roster") {
                    others.forEach { worldRow(it) }
                }
            }
        }

        createWorldModal(user, supportedVersions)
    }
}

private fun FlowContent.worldsEmptyState(
    user: TokenProfile,
    supportedVersions: List<MinecraftVersion.Release>,
) {
    emptyState(
        heading = "No worlds yet",
        pageHeading = true,
        glyph = { lucide("box", 34) },
        richBody = {
            +"A "
            b { +"world" }
            +" in Seam mirrors one of your Minecraft worlds: a singleplayer save or a server."
        },
    ) {
        newWorldButton(user, primary = true, label = "Create world")
        div("worlds-features") {
            worldsFeature("layers", "Plan projects & tasks")
            worldsFeature("route", "Generate resource paths")
            worldsFeature("lightbulb", "Keep designs for later")
        }
    }
}

private fun FlowContent.worldsFeature(icon: String, text: String) {
    div("worlds-feature") {
        lucide(icon, 20)
        span { +text }
    }
}

private fun FlowContent.newWorldButton(user: TokenProfile, primary: Boolean, label: String) {
    if (user.isDemoUserInProduction()) {
        styledButton(if (primary) ButtonVariant.PRIMARY else ButtonVariant.SECONDARY) {
            type = ButtonType.button
            disabled = true
            +label
        }
        p("worlds-demo-notice") {
            +"Demo users cannot create worlds. Please register for a full account."
        }
    } else {
        styledButton(if (primary) ButtonVariant.PRIMARY else ButtonVariant.SECONDARY) {
            type = ButtonType.button
            attributes["onclick"] = "document.getElementById('create-world-modal')?.showModal()"
            lucide("plus", 15)
            +label
        }
    }
}

private fun FlowContent.worldHero(world: World, peek: List<WorldProjectPeek>, fresh: Boolean, lead: Boolean) {
    val classes = buildString {
        append("world-hero")
        if (fresh) append(" world-hero--fresh")
        if (lead) append(" world-hero--lead")
    }
    div(classes) {
        div("world-hero__main") {
            div("world-identity") {
                if (!fresh) pinButton(world)
                span("world-name") { +world.name }
                span("badge badge--neutral") { +world.version.toString() }
            }

            if (fresh) {
                div("world-meta world-hero__submeta") { +"created just now" }
                div("world-hero__empty") {
                    lucide("clock", 15)
                    span { +"No projects yet. Plan your first build." }
                }
            } else {
                val opened = world.lastOpenedAt?.formatAsRelative()
                div("world-hero__meta world-meta") {
                    +(if (opened != null) "opened $opened" else "not opened yet")
                }
                div("world-hero__body") {
                    if (world.projectTally.isEmpty) {
                        div("world-hero__empty") {
                            lucide("clock", 15)
                            span { +"No projects yet. Plan your first build." }
                        }
                        div("world-hero__cta") {
                            openWorldButton(world)
                            newProjectLink(world)
                        }
                    } else {
                        div("world-hero__body--row") {
                            worldTally(world.projectTally)
                            div("world-hero__cta") {
                                openWorldButton(world)
                                newProjectLink(world)
                            }
                        }
                    }
                }
            }
        }
        div("world-hero__aside") {
            if (fresh) {
                div("world-hero__actions") {
                    linkButton(ButtonVariant.PRIMARY, href = Link.Worlds.world(world.id).roadmap().to) {
                        lucide("arrow-right", 15)
                        +"Open & add first project"
                    }
                    linkButton(ButtonVariant.SECONDARY, href = Link.Ideas.to) { +"Open designs" }
                }
            } else {
                sectionHeading("Active projects")
                if (peek.isEmpty()) {
                    emptyNote("No active projects")
                } else {
                    peek.forEach { item ->
                        a(href = Link.Worlds.world(world.id).project(item.id).to, classes = "world-peek__row") {
                            span("world-peek__name") { +item.name }
                            projectStateBadge(item.state)
                            lucide("arrow-right", 14, false, "world-peek__go")
                        }
                    }
                }
            }
        }
    }
}

private fun FlowContent.worldRow(world: World) {
    div("world-row") {
        pinButton(world)
        a(href = Link.Worlds.world(world.id).roadmap().to, classes = "world-row__link") {
            div("world-row__id") {
                div("world-name") { +world.name }
                div("world-meta") { +world.version.toString() }
            }
            div("world-row__tally") {
                worldTally(world.projectTally, compact = true)
            }
            span("world-row__time") { +(world.lastOpenedAt?.formatAsRelative() ?: "never") }
            lucide("arrow-right", 16, false, "world-row__go")
        }
    }
}

private fun FlowContent.pinButton(world: World) {
    button(classes = "pin-btn${if (world.pinned) " pin-btn--on" else ""}") {
        type = ButtonType.button
        attributes["hx-post"] = "/worlds/pin/${world.id}"
        attributes["hx-target"] = "#worlds-content"
        attributes["hx-swap"] = "outerHTML"
        attributes["aria-pressed"] = world.pinned.toString()
        attributes["aria-label"] = if (world.pinned) "Unpin ${world.name}" else "Pin ${world.name}"
        lucide("star", 16, filled = world.pinned)
    }
}

/**
 * The nudge that took the progress bar's place. The Worlds page is a launcher, and
 * "start another one" is what you came to do — so link straight at the roadmap's
 * "pick a door" menu, which np-menu.js opens on the #new fragment.
 */
private fun FlowContent.newProjectLink(world: World) {
    linkButton(ButtonVariant.SECONDARY, href = "${Link.Worlds.world(world.id).roadmap().to}#new") {
        lucide("plus", 15)
        +"New project"
    }
}

private fun FlowContent.openWorldButton(world: World) {
    linkButton(ButtonVariant.PRIMARY, href = Link.Worlds.world(world.id).roadmap().to) {
        lucide("arrow-right", 15)
        +"Open world"
    }
}

private fun FlowContent.createWorldModal(
    user: TokenProfile,
    supportedVersions: List<MinecraftVersion.Release>,
) {
    modal(id = "create-world-modal", title = "Create world") {
        form {
            hxPost("/worlds")
            hxTarget("#worlds-content")
            hxSwap("outerHTML")
            hxOnSuccess("this.reset(); this.closest('dialog')?.close()")
            p("worlds-modal-intro") { +"Match it to a Minecraft save or server. You can rename it later." }

            if (user.isDemoUserInProduction()) {
                p("form-error") {
                    +"Demo users cannot create worlds. Please register for a full account."
                }
            }

            label("form-label") {
                htmlFor = "create-world-name"
                +"World name"
            }
            input(classes = "form-control") {
                id = "create-world-name"
                type = InputType.text
                name = "name"
                placeholder = "e.g. Survival, SkyBlock SMP"
                maxLength = "100"
                minLength = "3"
                required = true
                if (user.isDemoUserInProduction()) disabled = true
            }
            fieldError("name")

            versionField(supportedVersions, disabled = user.isDemoUserInProduction())
            fieldError("version")

            label("form-label form-label--optional") {
                htmlFor = "create-world-description"
                +"Description · optional"
            }
            textArea(classes = "form-control form-control--optional") {
                id = "create-world-description"
                name = "description"
                maxLength = "500"
                placeholder = "short note about this world"
                if (user.isDemoUserInProduction()) disabled = true
            }
            fieldError("description")

            modalActions {
                ghostButton {
                    type = ButtonType.button
                    attributes["onclick"] = "this.closest('dialog')?.close()"
                    +"Cancel"
                }
                primaryButton {
                    type = ButtonType.submit
                    if (user.isDemoUserInProduction()) disabled = true
                    +"Create world"
                }
            }
        }
    }
}

/**
 * Custom dropdown over the fixed set of supported versions. A hidden input carries the
 * value for the form POST; worlds.js toggles the menu and updates value + label. Falls
 * back to the first (latest) version as the initial selection.
 */
private fun FlowContent.versionField(supportedVersions: List<MinecraftVersion.Release>, disabled: Boolean) {
    val default = supportedVersions.firstOrNull()?.toString() ?: ""
    div("version-field") {
        label("form-label") {
            id = "ver-label"
            +"Minecraft version"
        }
        div("version-control") {
            div("form-control version-select") {
                attributes["role"] = "button"
                attributes["tabindex"] = if (disabled) "-1" else "0"
                attributes["aria-haspopup"] = "listbox"
                attributes["aria-expanded"] = "false"
                attributes["aria-labelledby"] = "ver-label"
                attributes["data-version-select"] = ""
                span("version-select__value") { +default }
                lucide("chevron-down", 16)
            }
            ul("version-menu") {
                attributes["role"] = "listbox"
                attributes["aria-labelledby"] = "ver-label"
                attributes["hidden"] = "true"
                supportedVersions.forEachIndexed { index, version ->
                    val v = version.toString()
                    li("version-menu__row${if (index == 0) " version-menu__row--selected" else ""}") {
                        attributes["role"] = "option"
                        attributes["tabindex"] = "-1"
                        attributes["aria-selected"] = (index == 0).toString()
                        attributes["data-version"] = v
                        +v
                        if (index == 0) lucide("check", 15)
                    }
                }
            }
        }
        input(classes = "version-input") {
            type = InputType.hidden
            name = "version"
            value = default
            attributes["data-version-input"] = ""
        }
        p("form-help-text") { +"Required. The planner uses it to pick recipes that exist in your version." }
    }
}
