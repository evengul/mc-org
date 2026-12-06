package app.mcorg.presentation.templated.dsl

import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.span
import kotlinx.html.summary

/**
 * A door's one-line note. On a phone only [always] is shown (MCO-729): [wide] before it and
 * [wideAfter] after it are cut below 768 px, where the door has half the width.
 */
fun FlowContent.doorNote(always: String, wide: String = "", wideAfter: String = "") {
    span("np-menu__door-sub") {
        if (wide.isNotEmpty()) span("np-menu__wide") { +wide }
        +always
        if (wideAfter.isNotEmpty()) span("np-menu__wide") { +wideAfter }
    }
}

/**
 * "+ New project" — a dropdown gathering every way to start a project
 * ("pick a door"). A fourth door (describe a build) slots in later.
 * Outside-click/Escape dismissal lives in /static/scripts/np-menu.js.
 */
fun FlowContent.newProjectMenu(worldId: Int) {
    details("np-menu") {
        attributes["id"] = "new-project-menu"
        summary(buttonClasses(ButtonVariant.PRIMARY, classes = "np-menu__trigger")) {
            // "+ New" on a phone, where the heading's action has a quarter of the line.
            +"+ New"
            span("np-menu__trigger-more") { +" project" }
        }
        div("np-menu__panel") {
            div("np-menu__header") {
                sectionHeading("New project · pick a door")
            }
            button(classes = "np-menu__door") {
                type = ButtonType.button
                attributes["onclick"] =
                    "document.getElementById('new-project-menu')?.removeAttribute('open'); document.getElementById('schematic-project-modal')?.showModal()"
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"From a schematic" }
                    span("np-menu__door-sub") { +".litematic" }
                }
            }
            a(classes = "np-menu__door") {
                href = "/designs"
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"From a design" }
                    span("np-menu__door-sub") { +"browse Designs" }
                }
            }
            button(classes = "np-menu__door") {
                type = ButtonType.button
                attributes["onclick"] =
                    "document.getElementById('new-project-menu')?.removeAttribute('open'); document.getElementById('create-project-modal')?.showModal()"
                span("np-menu__door-glyph") { +"+" }
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"Blank project" }
                    doorNote(wide = "name it, ", always = "fill it later")
                }
            }
            // MCO-298: farms that predate Seam enter the world already producing — a
            // separate door because it creates the project Done, not pending.
            button(classes = "np-menu__door") {
                type = ButtonType.button
                attributes["onclick"] =
                    "document.getElementById('new-project-menu')?.removeAttribute('open'); document.getElementById('record-farm-modal')?.showModal()"
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"Record an existing farm" }
                    doorNote(always = "already built", wideAfter = ", already producing")
                }
            }
        }
    }
}
