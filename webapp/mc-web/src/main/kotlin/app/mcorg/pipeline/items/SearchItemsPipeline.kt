package app.mcorg.pipeline.items

import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.commonsteps.GetItemsInVersionRangeStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaMinecraftVersionStep
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import kotlinx.html.div
import kotlinx.html.stream.createHTML

suspend fun ApplicationCall.handleSearchItems() {
    val q = parameters["q"]?.trim()?.lowercase() ?: ""
    if (q.isBlank()) {
        respondHtml("")
        return
    }

    val versionRange = ValidateIdeaMinecraftVersionStep.process(parameters).getOrNull()
        ?: MinecraftVersionRange.Unbounded

    val catalog = GetItemsInVersionRangeStep.process(versionRange).getOrNull().orEmpty()
    val items = rankItemSearch(catalog, q)

    respondHtml(createHTML().div {
        if (items.isEmpty()) {
            div("item-search-empty") { +"No items found" }
        } else {
            items.forEach { item ->
                div("item-search-option") {
                    attributes["data-item-id"] = item.id
                    attributes["data-item-name"] = item.name
                    // This loop is every consumer of /items/search at once — the design wizard's
                    // combos, the production and resource-detail panels and the project page — so
                    // the item drawn here is drawn on all of them. data-item-name keeps the
                    // catalog's full name: it is what a pick writes back into the input.
                    //
                    // The glyph is `pointer-events: none` (item-search.css) so a click always
                    // lands on this div. item-search.js's click listener resolves the option with
                    // `closest`, which survives a child target anyway, but the two capture-phase
                    // handlers in resource-panel.js read `e.target`, and this keeps it the option.
                    itemName(item.id, item.name, nameClasses = "item-search-option__name")
                }
            }
        }
    })
}
