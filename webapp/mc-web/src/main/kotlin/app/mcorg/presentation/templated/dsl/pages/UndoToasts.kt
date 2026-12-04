package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.ProjectProduction
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.resources.ResourceSourceType
import app.mcorg.presentation.templated.dsl.undoToast
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The undo toasts of the plan's tier-3 actions (MCO-615): each carries what its action took, and
 * its button sends it back. Values ride in `hx-vals` as JSON, built rather than spliced, since an
 * item name may hold a quote.
 */

/** A removed target; the button POSTs the row as it was to `/restore`. */
fun resourceRemovedUndoToast(worldId: Int, projectId: Int, removed: ResourceGatheringItem): String =
    undoToast(id = "undo-resource-${removed.id}", title = "Removed ${removed.name}") {
        attributes["hx-post"] = "/worlds/$worldId/projects/$projectId/resources/gathering/restore"
        attributes["hx-vals"] = json {
            put("requiredItemId", removed.itemId)
            put("requiredAmount", removed.required)
            put("ignored", removed.ignored)
            when (removed.sourceType) {
                ResourceSourceType.MANUAL -> put("type", ResourceSourceType.MANUAL.value)
                ResourceSourceType.PROJECT -> removed.solvedByProject?.let { (id, _) ->
                    put("type", ResourceSourceType.PROJECT.value)
                    put("projectId", id)
                }
                null -> {}
            }
        }
        attributes["hx-target"] = "#project-content"
        attributes["hx-swap"] = "outerHTML"
    }

/**
 * A removed production rate; the button re-posts it to the productions upsert, which answers with
 * the panel the × was in.
 */
fun productionRemovedUndoToast(worldId: Int, projectId: Int, removed: ProjectProduction): String =
    undoToast(id = "undo-production-${removed.id}", title = "Removed ${removed.name}") {
        attributes["hx-post"] = productionsBase(worldId, projectId)
        attributes["hx-vals"] = json {
            put("itemId", removed.itemId)
            put("ratePerHour", removed.ratePerHour)
            removed.modeId?.let { put("modeId", it) }
        }
        attributes["hx-target"] = "#resource-panel-content"
        attributes["hx-swap"] = "innerHTML"
    }

/** What a Clear took: a pinned source, or a tag's chosen member. */
sealed interface ClearedOverride {
    data class Source(val sourceKey: String) : ClearedOverride
    data class TagMember(val memberItemId: String) : ClearedOverride
}

/**
 * A cleared plan choice; the button gives the same answer again through the endpoint that took it
 * the first time (`/pin` or `/tag`), from the surface the Clear was on ([origin]).
 */
fun overrideClearedUndoToast(
    worldId: Int,
    projectId: Int,
    targetItemId: String,
    nodeId: String,
    cleared: ClearedOverride,
    origin: String?,
    graph: ItemSourceGraph?,
): String =
    undoToast(
        id = "undo-override-${nodeId.replace(Regex("[^a-zA-Z0-9]"), "-")}",
        // The same words as the Active choices row it came from.
        title = "Cleared " + when (cleared) {
            is ClearedOverride.Source -> "${resolveItemName(nodeId, graph)} · ${trySourceMethodLabel(cleared.sourceKey)}"
            is ClearedOverride.TagMember -> "${resolveItemName(nodeId, graph)} → ${resolveItemName(cleared.memberItemId, graph)}"
        },
    ) {
        val base = "/worlds/$worldId/projects/$projectId/plan/chain/${encodeId(targetItemId)}"
        attributes["hx-post"] = when (cleared) {
            is ClearedOverride.Source -> "$base/pin"
            is ClearedOverride.TagMember -> "$base/tag"
        }
        attributes["hx-vals"] = json {
            put("node", nodeId)
            when (cleared) {
                is ClearedOverride.Source -> put("sourceKey", cleared.sourceKey)
                is ClearedOverride.TagMember -> put("memberItemId", cleared.memberItemId)
            }
            origin?.let { put("origin", it) }
        }
        attributes["hx-target"] = "#project-content"
        attributes["hx-swap"] = "outerHTML"
    }

/** A dismissed farm suggestion; the button is the ignored list's Restore. */
fun farmDismissedUndoToast(worldId: Int, projectId: Int, itemId: String, itemName: String): String =
    undoToast(
        id = "undo-dismissal-${itemId.replace(Regex("[^a-zA-Z0-9]"), "-")}",
        title = "Stopped suggesting a farm for $itemName",
    ) {
        attributes["hx-delete"] = farmDismissalHref(worldId, projectId, itemId)
        attributes["hx-target"] = "#project-content"
        attributes["hx-swap"] = "outerHTML"
    }

internal fun json(block: JsonObjectBuilder.() -> Unit): String = buildJsonObject(block).toString()
