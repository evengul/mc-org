package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.ItemSize
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.emptyNote
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.Quantity
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.resources.ResourceSourceType
import app.mcorg.presentation.hxDelete
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.stream.createHTML

/**
 * Renders the resource detail panel fragment that swaps into #resource-panel-content.
 * Contains a header with close controls, editable required quantity, source section,
 * and a remove-resource footer.
 */
fun FlowContent.resourceDetailPanel(
    worldId: Int,
    projectId: Int,
    resource: ResourceGatheringItem,
    projectsInWorld: List<Pair<Int, String>>,
    variantSuggestions: List<Item> = emptyList(),
    version: String? = null,
    /** How far the item stacks; null draws the plain count alone (MCO-707). */
    stackSize: Int?,
) {
    div("resource-panel__header") {
        button(classes = "resource-panel__close-btn") {
            type = ButtonType.button
            attributes["data-resource-panel-close"] = "true"
            attributes["aria-label"] = "Back"
            +"\u2190"
        }
        button(classes = "resource-panel__close-btn resource-panel__close-btn--x") {
            type = ButtonType.button
            attributes["data-resource-panel-close"] = "true"
            attributes["aria-label"] = "Close"
            +"\u00d7"
        }
    }
    div("resource-panel__title") {
        h2("resource-panel__item-name") { itemName(resource.itemId, resource.name, ItemSize.FEATURE) }
        div("resource-panel__qty") {
            attributes["data-resource-id"] = resource.id.toString()
            attributes["data-current-qty"] = resource.required.toString()
            // Exact where you set it (MCO-707 rule 2): the plain count, and beside it the boxes and
            // stacks it fills. resource-panel.js redraws both from data-stack-size after an edit.
            // Set before any child: kotlinx.html refuses an attribute once the tag has content.
            stackSize?.let { attributes["data-stack-size"] = it.toString() }
            span("resource-panel__qty-label") { +"Required:" }
            span("resource-panel__qty-display") {
                +formatPlainCount(resource.required.toLong())
            }
            val breakdown = Quantity(resource.required.toLong(), stackSize).exact()
            span("resource-panel__qty-breakdown") {
                if (breakdown.any { it.unit != null }) {
                    +"· "
                    quantity(breakdown)
                }
            }
            input(type = InputType.number, classes = "resource-panel__qty-input") {
                name = "required"
                min = "1"
                max = "2000000000"
                value = resource.required.toString()
                attributes["data-resource-id"] = resource.id.toString()
                hxPatch("/worlds/$worldId/projects/$projectId/resources/gathering/${resource.id}/required")
                // The response is the whole plan, out of band; the panel itself stays as it is.
                hxSwap("none")
                // Sent by resource-panel.js on Enter or blur, once. A native `change` also fires
                // when the hidden input loses focus, which would send the edit twice.
                hxTrigger("qty-commit")
            }
        }
    }
    div("resource-panel__divider") { +"Source" }
    div("resource-panel__source") {
        id = "resource-panel-source"
        resourcePanelSourceSection(worldId, projectId, resource, projectsInWorld)
    }
    div("resource-panel__divider") { +"Replace item" }
    div("resource-panel__variant") {
        id = "resource-panel-variant"
        resourcePanelVariantSection(worldId, projectId, resource, variantSuggestions, version)
    }
    div("resource-panel__footer") {
        dangerButton(classes = "resource-panel__remove-btn") {
            type = ButtonType.button
            // No dialog: a removal answers with an undo toast (tier 3, MCO-615), like the table's ×.
            hxDelete("/worlds/$worldId/projects/$projectId/resources/gathering/${resource.id}?context=plan")
            // The whole plan comes back; a #project-content swap also closes the panel.
            hxTarget("#project-content")
            hxSwap("outerHTML")
            attributes["data-resource-panel-remove"] = "true"
            +"Remove resource"
        }
    }
}

/**
 * Inner source section — rendered on initial panel load and re-rendered by PATCH/DELETE /source
 * responses to swap into #resource-panel-source.
 */
fun FlowContent.resourcePanelSourceSection(
    worldId: Int,
    projectId: Int,
    resource: ResourceGatheringItem,
    projectsInWorld: List<Pair<Int, String>>,
) {
    val sourceUrl = "/worlds/$worldId/projects/$projectId/resources/gathering/${resource.id}/source"
    when (resource.sourceType) {
        null -> {
            emptyNote("No source selected")
            secondaryButton(classes = "resource-panel__source-btn") {
                type = ButtonType.button
                hxPatch(sourceUrl)
                attributes["hx-vals"] = """{"type":"${ResourceSourceType.MANUAL.value}"}"""
                hxTarget("#resource-panel-source")
                hxSwap("innerHTML")
                +"Manual gather"
            }
            if (projectsInWorld.isNotEmpty()) {
                div("resource-panel__project-picker") {
                    label("resource-panel__project-picker-label") {
                        htmlFor = "resource-panel-project-select"
                        +"Use from existing project"
                    }
                    select(classes = "resource-panel__project-select") {
                        id = "resource-panel-project-select"
                        name = "projectId"
                        hxPatch(sourceUrl)
                        attributes["hx-vals"] = """js:{type:"${ResourceSourceType.PROJECT.value}",projectId:event.target.value}"""
                        hxTarget("#resource-panel-source")
                        hxSwap("innerHTML")
                        hxTrigger("change")
                        option {
                            value = ""
                            disabled = true
                            selected = true
                            +"Select a project..."
                        }
                        projectsInWorld.forEach { (id, name) ->
                            option {
                                value = id.toString()
                                +name
                            }
                        }
                    }
                }
            }
        }
        ResourceSourceType.MANUAL -> {
            div("resource-panel__source-set") {
                span("resource-panel__source-dot") {}
                span("resource-panel__source-label") { +"Manual gather" }
                ghostButton(small = true, classes = "resource-panel__change-btn") {
                    type = ButtonType.button
                    hxDelete(sourceUrl)
                    hxTarget("#resource-panel-source")
                    hxSwap("innerHTML")
                    +"Change"
                }
            }
        }
        ResourceSourceType.PROJECT -> {
            val label = resource.solvedByProject?.second ?: "Unknown project"
            div("resource-panel__source-set") {
                span("resource-panel__source-dot") {}
                span("resource-panel__source-label") { +label }
                ghostButton(small = true, classes = "resource-panel__change-btn") {
                    type = ButtonType.button
                    hxDelete(sourceUrl)
                    hxTarget("#resource-panel-source")
                    hxSwap("innerHTML")
                    +"Change"
                }
            }
        }
    }
}

/**
 * "Replace item" section (MCO-246): swaps the target to ANY item valid for the project's
 * Minecraft version. Two ways to pick:
 *
 * 1. **Suggested** quick-swap chips — the same-tag-family siblings from
 *    [app.mcorg.pipeline.resources.findVariantCandidates] (wood/wool/log/colour families).
 *    Each chip PATCHes `/variant` directly via HTMX. Omitted entirely when there are no
 *    suggestions (coverage is data-dependent), so the section never shows a dead-end.
 * 2. **Free-text search** over the whole version catalog via the shared `/items/search` combo
 *    — for swaps with no shared tag (e.g. Stone -> Concrete). Selecting a result triggers the
 *    swap; the wiring lives in `resource-panel.js` (a capture-phase click handler on
 *    `#resource-panel-variant-results` options), which reuses the search endpoint without the
 *    page-global `selectSearchedItem` (that one targets the add-resource form's fields).
 *
 * [version] scopes the search to the project's Minecraft version when known; the server
 * validates the chosen id against that catalog regardless.
 */
fun FlowContent.resourcePanelVariantSection(
    worldId: Int,
    projectId: Int,
    resource: ResourceGatheringItem,
    variantSuggestions: List<Item>,
    version: String?,
) {
    val swapUrl = "/worlds/$worldId/projects/$projectId/resources/gathering/${resource.id}/variant"

    if (variantSuggestions.isNotEmpty()) {
        sectionHeading("Suggested", classes = "resource-panel__variant-label")
        div("stack--xs resource-panel__variant-suggestions") {
            for (suggestion in variantSuggestions) {
                div("picker-opt") {
                    attributes["hx-patch"] = swapUrl
                    attributes["hx-vals"] = """{"itemId":"${suggestion.id}"}"""
                    // The panel is the main swap; the plan comes back out of band (MCO-585).
                    attributes["hx-target"] = "#resource-panel-content"
                    attributes["hx-swap"] = "innerHTML"
                    itemName(suggestion.id, suggestion.name, nameClasses = "picker-opt__name")
                }
            }
        }
    }

    // Free-text search over the whole version catalog. The results container carries the swap
    // URL on a data attribute so resource-panel.js knows where to PATCH the selected item.
    div("item-search-combo resource-panel__variant-search") {
        sectionHeading(classes = "resource-panel__variant-label") {
            +(if (variantSuggestions.isEmpty()) "Swap to any item" else "Or search any item")
        }
        div("item-search-field") {
            input(type = InputType.text, classes = "form-control") {
                id = "resource-panel-variant-input"
                placeholder = "Search items by name..."
                autoComplete = "off"
                attributes["hx-get"] = "/items/search"
                attributes["hx-trigger"] = "input changed delay:300ms"
                attributes["hx-target"] = "#resource-panel-variant-results"
                attributes["hx-swap"] = "innerHTML"
                attributes["hx-vals"] = if (version != null) {
                    "js:{q: this.value, versionRangeType: 'bounded', versionFrom: '$version', versionTo: '$version'}"
                } else {
                    "js:{q: this.value}"
                }
            }
            div("item-search-results") {
                id = "resource-panel-variant-results"
                attributes["data-swap-url"] = swapUrl
            }
        }
    }
}

/**
 * The inner content of #resource-panel-content: the response to GET .../detail-panel, and the main
 * swap of a `/variant` swap made from the panel (whose plan comes back out of band beside it).
 */
fun resourceDetailPanelFragment(
    worldId: Int,
    projectId: Int,
    resource: ResourceGatheringItem,
    projectsInWorld: List<Pair<Int, String>>,
    variantSuggestions: List<Item> = emptyList(),
    version: String? = null,
    stackSize: Int?,
): String = createHTML().div {
    resourceDetailPanel(worldId, projectId, resource, projectsInWorld, variantSuggestions, version, stackSize)
}

/**
 * Source-section fragment for the PATCH and DELETE /source responses (target:
 * #resource-panel-source, innerHTML). Nothing in the row shows the source (MCO-187), but the plan
 * is derived from it, so the handlers send the re-rendered plan out of band beside this (MCO-585).
 */
fun resourcePanelSourceFragment(
    worldId: Int,
    projectId: Int,
    resource: ResourceGatheringItem,
    projectsInWorld: List<Pair<Int, String>>,
): String = createHTML().div {
    resourcePanelSourceSection(worldId, projectId, resource, projectsInWorld)
}
