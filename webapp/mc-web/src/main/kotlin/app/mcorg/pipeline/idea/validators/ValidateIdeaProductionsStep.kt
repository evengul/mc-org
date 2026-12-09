package app.mcorg.pipeline.idea.validators

import app.mcorg.item.Experience
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.commonsteps.GetItemsInVersionRangeStep
import io.ktor.http.Parameters

/**
 * Validates the PRODUCTIONS stage of the idea form (MCO-412).
 *
 * Two things are rejected here, and both were previously silent:
 *
 * 1. **Two modes with the same name.** `idea_production_modes` carries `UNIQUE (idea_id, name)`,
 *    so two ways called "Max speed" collide. (Unnamed ways do not: since MCO-804 each is saved as
 *    "Way 2", by where it stands, and a lone one as [IdeaProductionMode.DEFAULT_MODE_NAME].)
 *    Reaching the insert turns that into a 23505 and a rolled-back publish with no field-level
 *    message, which reads as "the site is broken" rather than "name the second one".
 *
 * 2. **An item id that is not in the catalog.** The item field is free text and the client prepends
 *    `minecraft:` to anything without a colon, so "Blue Ice" becomes `minecraft:Blue Ice` and stores
 *    happily. Nothing downstream forgives it: MCO-294 matches farm supply by item id, so the row
 *    never matches anything, and `ImportIdeaPipeline` fails the *entire* import of that idea into
 *    every world. Catching it here is late — after the whole form is filled — but it names the id,
 *    which is the part that was missing. The proper fix is a per-mode item search; see MCO-417.
 *
 * The version range comes from the same submitted parameters, matching what the retired
 * category-data validation did: the single-page form (MCO-310) posts every stage at once.
 */
data class ValidateIdeaProductionsStep(
    /**
     * The ids the catalog has for a version range, or null when it cannot be read. Injected so the
     * name checks stay testable without a database; production uses [catalogItemIds].
     */
    private val knownItemIds: suspend (MinecraftVersionRange) -> Set<String>? = ::catalogItemIds,
) : Step<Parameters, AppFailure, List<ValidationFailure>> {

    override suspend fun process(input: Parameters): Result<AppFailure, List<ValidationFailure>> {
        val modes = parseModes(input)
        if (modes.isEmpty()) return Result.success(emptyList())

        return Result.success(duplicateNameErrors(modes) + unknownItemErrors(input, modes))
    }

    /** Mode index -> (submitted name, item ids). Mirrors `buildStageJson`'s parameter shape. */
    private fun parseModes(params: Parameters): Map<String, Pair<String, List<String>>> {
        val names = params.names()
            .filter { it.startsWith("productionMode[") && it.endsWith("][name]") }
            .associate { key ->
                key.removePrefix("productionMode[").removeSuffix("][name]") to (params[key] ?: "")
            }
        // What a mode uses comes from the same item search as what it makes (MCO-452), so its ids
        // are checked the same way.
        val itemsByMode = params.names()
            .filter { it.startsWith("productionRate[") || it.startsWith("productionUse[") }
            .mapNotNull { key ->
                val body = key.substringAfter("[")
                val index = body.substringBefore("]", missingDelimiterValue = "")
                val itemId = body.substringAfter("][", missingDelimiterValue = "").removeSuffix("]")
                if (index.isBlank() || itemId.isBlank()) null else index to itemId
            }
            .groupBy({ it.first }, { it.second })

        // A build-time variant survives the save on its material list alone, with no rates at all
        // (MCO-463) — so it can collide on name, and leaving it out here would let two variants
        // both called "4 modules" reach the unique index and roll back the publish.
        //
        // Its material ids are deliberately *not* added to the item check: they come from parsing a
        // .litematic against the catalog, not from a text field someone typed, and an id that is in
        // the file but not in this version range is MCO-305's warning to make at import, not a
        // reason to refuse to save the design.
        val requirementModes = params.names()
            .filter { it.startsWith("modeRequirements[") }
            .mapNotNull { key ->
                key.removePrefix("modeRequirements[").substringBefore("]", missingDelimiterValue = "")
                    .takeIf { it.isNotBlank() }
            }
            .toSet()

        return (itemsByMode.keys + requirementModes).associateWith { index ->
            (names[index] ?: "") to itemsByMode[index].orEmpty()
        }
    }

    private fun duplicateNameErrors(modes: Map<String, Pair<String, List<String>>>): List<ValidationFailure> {
        // An unnamed way is saved as "Way 2", by where it stands, once there is more than one
        // (MCO-804), and a lone one as the default: blank names cannot collide.
        val resolved = modes.mapValues { (_, mode) -> mode.first.trim() }.filterValues { it.isNotEmpty() }
        return resolved.values
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .map { name ->
                val index = resolved.entries.first { it.value == name }.key
                val message = "Two ways are both called \"$name\". Names have to differ."
                ValidationFailure.CustomValidation("productionMode[$index][name]", message)
            }
    }

    private suspend fun unknownItemErrors(
        params: Parameters,
        modes: Map<String, Pair<String, List<String>>>,
    ): List<ValidationFailure> {
        val submitted = modes.values.flatMap { it.second }.distinct()
        if (submitted.isEmpty()) return emptyList()

        val versionRange = ValidateIdeaMinecraftVersionStep.process(params).getOrNull()
            ?: MinecraftVersionRange.Unbounded
        // A catalog we cannot read is not evidence the ids are wrong — stay silent rather than
        // rejecting a form that is fine.
        val known = knownItemIds(versionRange) ?: return emptyList()

        return submitted.filterNot { it in known }.mapNotNull { itemId ->
            val index = if (Experience.isExperience(itemId)) {
                // Not in the catalog, but a way can make it (MCO-834). Nothing eats it, so it is
                // wrong only as a use.
                modes.keys.firstOrNull { params.contains("productionUse[$it][$itemId]") } ?: return@mapNotNull null
            } else {
                modes.entries.first { itemId in it.value.second }.key
            }
            // A use is checked like a rate (MCO-452) and named as one, on its own field.
            val makes = params.contains("productionRate[$index][$itemId]") && !Experience.isExperience(itemId)
            ValidationFailure.CustomValidation(
                if (makes) "productionRate[$index][$itemId]" else "productionUse[$index][$itemId]",
                // Player copy (MCO-645): the id is what is wrong, but the id is not something the
                // author ever typed or saw.
                "One of the items it ${if (makes) "makes" else "uses"} isn't in the versions it works in. " +
                    "Remove it, or pick it again from the search.",
            )
        }
    }
}

/** The real catalog lookup, kept out of the step so tests can substitute a set of ids. */
private suspend fun catalogItemIds(versionRange: MinecraftVersionRange): Set<String>? =
    GetItemsInVersionRangeStep.process(versionRange).getOrNull()?.mapTo(mutableSetOf()) { it.id }
