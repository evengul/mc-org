package app.mcorg.pipeline.resources

import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.UnitCostModel
import java.util.Locale

/**
 * What an item's price is made of, in minutes of player time: the lines `cost-diagnostics why`
 * prints for one item, returned rather than printed so a source report (MCO-249) carries the same
 * breakdown the operator would get from the CLI. One function for both, so a report never shows
 * arithmetic the tool would not.
 *
 * Read-only: it asks [model] for prices and picks, and changes nothing about how they are made.
 *
 * Each ingredient is expanded once, one level down. Deeper than that and the chain stops being
 * readable, which defeats the point of printing it at all.
 */
fun costBreakdownLines(graph: ItemSourceGraph, model: UnitCostModel, item: MinecraftId): List<String> =
    buildList { explain(graph, model, item, depth = 0, seen = HashSet()) }

private fun MutableList<String>.explain(
    graph: ItemSourceGraph,
    model: UnitCostModel,
    item: MinecraftId,
    depth: Int,
    seen: MutableSet<String>,
) {
    val pad = "  ".repeat(depth + 1)
    val total = model.cost[item.id] ?: UnitCostModel.UNREACHABLE
    if (total >= UnitCostModel.UNREACHABLE) {
        add("$pad${item.id.substringAfter(':')}  no finite route")
        return
    }
    val source = model.best(item)
    if (source == null) {
        add("$pad${item.id.substringAfter(':')}  ${formatCostMinutes(total)}  (supplied or terminal)")
        return
    }

    val perAttempt = model.effortTable.of(source)
    val bareAction = model.effortTable.of(source.sourceType)
    // A charged creeper's storm, rod and blast are minutes added on top, not a multiple of the
    // kill, so they are kept out of the factor and printed as their own term.
    val charged = model.effortTable.chargedCreeperMinutes(source)
    val factor = if (bareAction > 0) (perAttempt - charged) / bareAction else 1.0
    val out = graph.getItemNode(item)?.let { node ->
        graph.getExpectedYield(source, node)?.takeIf { it > 0.0 }
            ?: graph.getProducedQuantity(source, node).coerceAtLeast(1).toDouble()
    } ?: 1.0

    add("$pad${item.id.substringAfter(':')}  ${formatCostMinutes(total)}  via ${costMethod(source)}  ${source.filename}")
    val trip = model.effortTable.tripOf(source)
    val factorNote = when {
        // A mob reached by a trip: the two halves rather than the one multiplier they fold
        // into, because each half is a separate claim to argue with (MCO-564).
        // A right-click on a mob pays the same trip and no fight (MCO-853).
        trip != null && source.sourceType == ResourceSource.SourceType.LootTypes.ENTITY_INTERACT ->
            "  +  a %.3g min trip shared by %.4g %s".format(Locale.ROOT, 
                trip.tripMinutes, trip.perTrip, if ("/bucket_" in source.filename) "catches" else "visits",
            )
        trip != null -> "  x %.4g (the fight)  +  a %.3g min trip shared by %.4g kills".format(Locale.ROOT, 
            trip.fight, trip.tripMinutes, trip.perTrip,
        )
        kotlin.math.abs(factor - 1.0) < 0.001 -> ""
        else -> "  x %.4g (how hard this one is to reach)".format(Locale.ROOT, factor)
    }
    val chargedNote = if (charged > 0.0) "  +  %.4g min for a charged creeper (storm, rod, blast)".format(Locale.ROOT, charged) else ""
    val yieldNote = if (kotlin.math.abs(out - 1.0) < 0.001) "" else "  / %.4g per attempt".format(Locale.ROOT, out)
    add("$pad  the action: %.4g min$factorNote$chargedNote$yieldNote  =  %s".format(Locale.ROOT, bareAction, formatCostMinutes(perAttempt / out)))

    for (requirement in graph.getRequiredItems(source)) {
        val each = model.cost[requirement.itemId] ?: UnitCostModel.UNREACHABLE
        val needed = graph.getRequiredQuantity(source, requirement).coerceAtLeast(1)
        val share = if (each >= UnitCostModel.UNREACHABLE) Double.NaN else (needed / out) * each
        add(
            "$pad  needs %d %s at %s each  =  %s".format(Locale.ROOT, 
                needed, requirement.itemId.substringAfter(':'), formatCostMinutes(each), formatCostMinutes(share)
            )
        )
        if (depth < 1 && seen.add(requirement.itemId)) explain(graph, model, requirement.item, depth + 2, seen)
    }
}

/** A price as `cost-diagnostics` prints it: "12 min", "3.4 min", "0.05 min", or "unreachable". */
fun formatCostMinutes(v: Double): String = when {
    v.isNaN() -> "?"
    v >= UnitCostModel.UNREACHABLE -> "unreachable"
    v >= 100 -> "%.0f min".format(Locale.ROOT, v)
    v >= 1 -> "%.1f min".format(Locale.ROOT, v)
    else -> "%.2f min".format(Locale.ROOT, v)
}

/** A source's method as the CLI prints it: its type id without the namespace ("crafting_shaped", "block"). */
fun costMethod(source: SourceNode): String = source.sourceType.id.substringAfter(':')
