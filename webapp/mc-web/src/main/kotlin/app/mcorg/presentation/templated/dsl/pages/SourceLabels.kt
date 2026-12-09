package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.SourceNode

/*
 * How a page words a source (MCO-716). The engine carries a source's type and file and nothing
 * meant for a reader; every label the plan shows for "how is this obtained" is made here, in
 * sentence case (MCO-616). Nothing may key on these strings: `cost-diagnostics` compares
 * [SourceType]s, so rewording a label here cannot change what it reports.
 */

private val TRADE_PROFESSIONS = mapOf(
    SourceType.TradeTypes.ARMORER to "Armorer",
    SourceType.TradeTypes.BUTCHER to "Butcher",
    SourceType.TradeTypes.CARTOGRAPHER to "Cartographer",
    SourceType.TradeTypes.CLERIC to "Cleric",
    SourceType.TradeTypes.FARMER to "Farmer",
    SourceType.TradeTypes.FISHERMAN to "Fisherman",
    SourceType.TradeTypes.FLETCHER to "Fletcher",
    SourceType.TradeTypes.LEATHERWORKER to "Leatherworker",
    SourceType.TradeTypes.LIBRARIAN to "Librarian",
    SourceType.TradeTypes.MASON to "Mason",
    SourceType.TradeTypes.SHEPHERD to "Shepherd",
    SourceType.TradeTypes.SMITH to "Smith",
    SourceType.TradeTypes.TOOLSMITH to "Toolsmith",
    SourceType.TradeTypes.WEAPONSMITH to "Weaponsmith",
)

/** The method a source type stands for: "Break block", "Crafting", "Chest loot", "Librarian trade". */
fun sourceMethodLabel(type: SourceType): String = when (type) {
    SourceType.LootTypes.BLOCK -> "Break block"
    SourceType.LootTypes.BLOCK_INTERACT, SourceType.LootTypes.ENTITY_INTERACT -> "Interact"
    SourceType.LootTypes.ENTITY -> "Entity drop"
    SourceType.LootTypes.SHEARING -> "Shearing"
    SourceType.LootTypes.BARTER -> "Bartering"
    SourceType.LootTypes.FISHING -> "Fishing"
    SourceType.LootTypes.CHEST -> "Chest loot"
    SourceType.LootTypes.ARCHAEOLOGY -> "Archaeology"
    SourceType.LootTypes.EQUIPMENT -> "Equipment"
    SourceType.LootTypes.GIFT -> "Gift drop"
    SourceType.RecipeTypes.CRAFTING_SHAPED, SourceType.RecipeTypes.CRAFTING_SHAPELESS,
    SourceType.RecipeTypes.CRAFTING_TRANSMUTE, SourceType.RecipeTypes.CRAFTING_IMBUE -> "Crafting"
    SourceType.RecipeTypes.STONECUTTING -> "Stonecutting"
    SourceType.RecipeTypes.SMELTING -> "Smelting"
    SourceType.RecipeTypes.CAMPFIRE_COOKING -> "Campfire cooking"
    SourceType.RecipeTypes.SMOKING -> "Smoking"
    SourceType.RecipeTypes.BLASTING -> "Blasting"
    SourceType.RecipeTypes.SMITHING_TRANSFORM -> "Smithing table"
    SourceType.RecipeTypes.BREWING -> "Brewing"
    SourceType.RecipeTypes.IGNORED -> "Ignored recipe"
    SourceType.TradeTypes.WANDERING_TRADER -> "Wandering trader"
    SourceType.MechanicTypes.COLLECT -> "Collect"
    SourceType.MechanicTypes.IN_WORLD_TRANSFORM -> "In-world transformation"
    else -> TRADE_PROFESSIONS[type]?.let { "$it trade" } ?: "Unknown"
}

fun sourceMethodLabel(source: SourceNode): String = sourceMethodLabel(source.sourceType)

/**
 * A source named on its own, where nothing else on the line says which one it is: block and
 * entity loot add what is broken or killed ("Break block · Iron ore", "Entity drop · Zombie");
 * every other type is its method alone.
 */
fun sourceName(source: SourceNode): String =
    if (namesItsTarget(source.sourceType)) "${sourceMethodLabel(source)} · ${prettyFilename(source.filename)}"
    else sourceMethodLabel(source)

/**
 * The looting location for a loot source, from its loot-table file ("Desert pyramid",
 * "Simple dungeon"), or null for any other source. Block and entity loot are already named by
 * their file in [sourceName]; recipes carry ingredients — only the bare-typed loot tables
 * (chest, gift, archaeology, barter, …) need this, and the distinguishing info is in `filename`.
 */
internal fun lootTableName(source: SourceNode): String? {
    if (!source.sourceType.isLoot() || namesItsTarget(source.sourceType)) return null
    return prettyFilename(source.filename).trim().ifBlank { null }
}

/**
 * The method label for a persisted source key ("Break block", "Crafting", …), or a prettified
 * fallback when the key does not parse.
 */
internal fun trySourceMethodLabel(sourceKey: String): String = try {
    sourceMethodLabel(SourceNode.fromKey(sourceKey))
} catch (_: Exception) {
    sourceKey.substringAfterLast(':').replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}

private val NAMED_BY_TARGET = setOf(
    SourceType.LootTypes.BLOCK, SourceType.LootTypes.BLOCK_INTERACT,
    SourceType.LootTypes.ENTITY, SourceType.LootTypes.ENTITY_INTERACT,
)

private fun namesItsTarget(type: SourceType): Boolean = type in NAMED_BY_TARGET

private fun prettyFilename(filename: String): String =
    filename.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ')
        .replaceFirstChar { it.uppercaseChar() }
