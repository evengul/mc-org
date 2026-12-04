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
                span("np-menu__door-glyph") { +"⤓" }
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"From a schematic" }
                    span("np-menu__door-sub") { +".litematic" }
                }
            }
            a(classes = "np-menu__door") {
                href = "/ideas"
                span("np-menu__door-glyph") { +"◆" }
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
                    span("np-menu__door-sub") { +"name it, fill it later" }
                }
            }
            // MCO-298: farms that predate Seam enter the world already producing — a
            // separate door because it creates the project Done, not pending.
            button(classes = "np-menu__door") {
                type = ButtonType.button
                attributes["onclick"] =
                    "document.getElementById('new-project-menu')?.removeAttribute('open'); document.getElementById('record-farm-modal')?.showModal()"
                span("np-menu__door-glyph") { +"⚙" }
                span("np-menu__door-text") {
                    span("np-menu__door-title") { +"Record an existing farm" }
                    span("np-menu__door-sub") { +"already built, already producing" }
                }
            }
        }
    }
}
