package app.mcorg.pipeline.items

import app.mcorg.domain.model.minecraft.Item

internal const val ITEM_SEARCH_LIMIT = 20

/**
 * Orders the catalog's matches for [query] by how well they match, then truncates.
 *
 * The order of the tiers is the order a player means: the item they typed exactly, then names
 * that start with it ("Blackstone Slab"), then names with a word that starts with it ("Gilded
 * Blackstone"), then the query anywhere inside a word. Within a tier the shortest name goes first,
 * which is a good proxy for "the basic item", then ascending alphabetical so the order is stable.
 *
 * The limit is applied last. Truncating first kept the twenty matches the catalog happened to list
 * first, which for a broad query like "copper" could leave the wanted item out entirely (MCO-451).
 *
 * Matching runs on the name without its " (Block)" / " (Item)" suffix. Extraction appends that
 * only to tell two lang keys apart (`ExtractionContext.cleanNames`); as searchable text it made
 * "block" match every block in the game. The suffix still breaks an exact tie, so "Redstone (Block)"
 * and "Redstone (Item)" both appear, in a fixed order. The query loses a trailing suffix the same
 * way, because picking an option writes its full catalog name back into the search input
 * (`selectSearchedItem`), and searching that again has to find the item it names, first.
 */
internal fun rankItemSearch(items: List<Item>, query: String, limit: Int = ITEM_SEARCH_LIMIT): List<Item> {
    val typed = query.trim().lowercase()
    val q = searchableName(typed)
    if (q.isEmpty()) return emptyList()

    return items.asSequence()
        .mapNotNull { item ->
            val searchable = searchableName(item.name)
            matchTier(searchable, q)?.let { tier -> Ranked(item, tier, searchable.length) }
        }
        .sortedWith(
            compareBy<Ranked>(
                { it.tier },
                // Within the exact tier, the option whose full name was typed — suffix and all — wins,
                // so re-searching a picked "Redstone (Item)" puts the item ahead of the block.
                { it.item.name.lowercase() != typed },
                { it.length },
                { it.item.name.lowercase() },
                { it.item.id },
            )
        )
        .take(limit)
        .map { it.item }
        .toList()
}

private data class Ranked(val item: Item, val tier: Int, val length: Int)

private fun searchableName(name: String): String =
    name.lowercase().removeSuffix(" (block)").removeSuffix(" (item)").trim()

/** 0 exact, 1 prefix, 2 a word starts with the query, 3 anywhere; null when it does not match. */
private fun matchTier(name: String, q: String): Int? {
    if (name == q) return 0
    if (name.startsWith(q)) return 1
    var at = name.indexOf(q)
    if (at < 0) return null
    while (at >= 0) {
        if (!name[at - 1].isLetterOrDigit()) return 2
        at = name.indexOf(q, at + 1)
    }
    return 3
}
