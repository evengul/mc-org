package app.mcorg.pipeline.idea.form

import app.mcorg.pipeline.idea.commonsteps.GetItemFactsStep
import app.mcorg.pipeline.idea.commonsteps.ItemFacts
import app.mcorg.pipeline.idea.commonsteps.stackSizes
import app.mcorg.pipeline.idea.tidyItemId
import app.mcorg.presentation.templated.idea.MaterialRow
import app.mcorg.presentation.templated.idea.createwizard.MaterialListScope
import app.mcorg.presentation.templated.idea.createwizard.MaterialsSummary
import app.mcorg.presentation.templated.idea.createwizard.materialsSummaryHtml
import app.mcorg.presentation.templated.idea.materialCountLine
import app.mcorg.presentation.templated.idea.mostLine
import app.mcorg.pipeline.idea.schematics.parseDesignFormFiles
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/**
 * POST /designs/create/materials-summary — the Materials summary for the rows the form holds now
 * (board F2), re-rendered whenever the list changes. Reads only the base list's fields; the rest of
 * the form rides along and is ignored.
 */
suspend fun ApplicationCall.handleGetMaterialsSummary() {
    // `?mode=` names a way to build it's list (MCO-804), as the upload's does; digits only, since it
    // ends up in the response's ids.
    val scope = MaterialListScope(request.queryParameters["mode"]?.takeIf { it.isNotBlank() && it.length < 4 && it.all(Char::isDigit) })
    val params = receiveParameters()
    val rows = LinkedHashMap<String, Int>()
    params.entries().forEach { (name, values) ->
        val itemId = scope.itemIdOf(name) ?: return@forEach
        values.mapNotNull { it.trim().toIntOrNull()?.takeIf { qty -> qty > 0 } }.forEach { qty ->
            rows[itemId] = (rows[itemId] ?: 0) + qty
        }
    }
    // The files dropped on this list, for the "From" line: each says which list in its own fields.
    val fileNames = parseDesignFormFiles(params).filter { it.variantIndex == scope.modeIndex }.map { it.name }
    respondHtml(materialsSummaryHtml(scope, materialsSummaryOf(rows), fileNames))
}

/**
 * "37 materials · 18,780 items" and "Most: White Stained Glass 6 sb, …": the same two lines the
 * design page's Materials section says (MCO-707: the total is a sum, so a plain count; the examples
 * are rows, so boxes and stacks). Stack sizes are any version's, as on the design page: a design has
 * a version range, not a world, and stack sizes almost never change between versions.
 *
 * Display only: a failed lookup reads as plain counts and tidied ids, never as a failed form.
 */
suspend fun materialsSummaryOf(rows: Map<String, Int>): MaterialsSummary {
    if (rows.isEmpty()) return MaterialsSummary.EMPTY
    val facts: Map<String, ItemFacts> = GetItemFactsStep.process(rows.keys).getOrNull().orEmpty()
    val materialRows = rows.map { (id, qty) -> MaterialRow(id, facts[id]?.name ?: tidyItemId(id), qty.toLong()) }
    return MaterialsSummary(materialCountLine(materialRows), mostLine(materialRows, facts.stackSizes()))
}
