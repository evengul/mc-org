package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import org.intellij.lang.annotations.Language
import org.slf4j.LoggerFactory

object GetItemsInVersionRangeStep : Step<MinecraftVersionRange, AppFailure.DatabaseError, List<Item>> {
    private val logger = LoggerFactory.getLogger(GetItemsInVersionRangeStep::class.java)
    override suspend fun process(input: MinecraftVersionRange): Result<AppFailure.DatabaseError, List<Item>> {
        return DatabaseSteps.query<MinecraftVersionRange, List<Item>>(
            sql = SafeSQL.select(getQuery(input)),
            resultMapper = {
                // Keyed on the whole item, in first-seen order. A bounded range returns one row per
                // (item, version), and checking a list with `contains` made this O(n²) over the
                // catalog on every search keystroke (MCO-451).
                val items = LinkedHashSet<Item>()
                while (it.next()) {
                    if (input !is MinecraftVersionRange.Unbounded) {
                        val version = try {
                            MinecraftVersion.fromString(it.getString("version"))
                        } catch (e: Exception) {
                            logger.warn("Invalid item version format in database: ${it.getString("version")}", e)
                            continue
                        }
                        if (!input.contains(version)) continue
                    }
                    val item = Item(
                        id = it.getString("item_id"),
                        name = it.getString("item_name")
                    )
                    items.add(item)
                }
                items.toList()
            }
        ).process(input)
    }
}


/**
 * Only ids that are items (MCO-706). This catalog is what search and the design wizard offer as
 * things to gather, and a block with no item form (a wall sign, `beetroots`, a candle cake) is not
 * one: it can only ever be planned as creative-only. `IS NOT FALSE` rather than `IS TRUE` because
 * a version not yet re-ingested has `is_item` NULL and should keep every id it had.
 */
private fun getQuery(range: MinecraftVersionRange): String {
    @Language("SQL")
    val sql = when (range) {
        is MinecraftVersionRange.Unbounded -> "select distinct item_id, item_name from minecraft_items where is_item is not false order by item_name"
        else -> "select distinct item_id, item_name, version from minecraft_items where is_item is not false order by item_name"
    }

    return sql
}
