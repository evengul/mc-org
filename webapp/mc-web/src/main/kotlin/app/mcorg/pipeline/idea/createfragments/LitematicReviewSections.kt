package app.mcorg.pipeline.idea.createfragments

import app.mcorg.pipeline.project.FLUID_PLACEMENTS
import app.mcorg.pipeline.project.ParsedSchematic

/**
 * One section of a multi-file upload's review: a Litematica region, named for the file it came
 * from (MCO-448).
 *
 * [items] are the ids a design records — placed block ids, resolved to items only when the
 * design is imported into a world (`ValidateItemIdsStep`), because a design spans a version range
 * and the catalog it resolves against belongs to the world. The one exception is fluids; see
 * [bucketPerSection].
 */
data class ReviewSection(val name: String, val items: Map<String, Int>)

/**
 * The sections a several-file upload is reviewed in, largest first.
 *
 * The same reading as the project import's (MCO-398, MCO-414): a section is a **region**, and the
 * file is a qualifier on it. A file whose regions are all empty, or that has none, becomes one
 * section named after the file, so it can still be left out.
 *
 * Catalog-free on purpose, which is why this does not reuse `MapSchematicFilesToMaterialsStep`:
 * that step resolves blocks against one world's version, and a design has no world.
 */
fun reviewSections(files: List<ParsedSchematic>): List<ReviewSection> =
    files.flatMap { file ->
        val regions = file.litematica.regions.filter { it.items.isNotEmpty() }
        if (regions.isEmpty()) {
            listOf(ReviewSection(fileLabel(file), file.litematica.items))
        } else {
            regions.map { region ->
                ReviewSection(sectionName(fileLabel(file), region.name, regions.size), region.items)
            }
        }
    }
        .map { it.copy(items = bucketPerSection(it.items)) }
        .filter { it.items.isNotEmpty() }
        .sortedByDescending { section -> section.items.values.sumOf { it.toLong() } }

private fun fileLabel(file: ParsedSchematic) = file.stem.ifBlank { "Unnamed file" }

/**
 * The file alone when it contributed one section, and `file · region` when it contributed
 * several and the region's name says something the file's does not.
 *
 * The project review's rule (`ImportReviewPage.groupName`), kept apart from it because that
 * screen is typed on resolved items and this one is not.
 */
internal fun sectionName(file: String, region: String, regionsInFile: Int): String {
    if (regionsInFile < 2) return file
    val name = region.trim()
    val addsNothing = name.isBlank() ||
        name.equals("Unnamed", ignoreCase = true) ||
        name.equals(file, ignoreCase = true)
    return if (addsNothing) file else "$file · $name"
}

/**
 * Fluid cells become one bucket per section, which is the project import's reading (MCO-398):
 * a bucket is reusable, so any number of water cells is one bucket carried — but one per section
 * you go and build, so the overworld and nether halves of a farm ask for one each.
 *
 * Done here rather than left to import-time resolution, because the sections are summed into
 * one flat list on accept: summed as cells, the two halves' water would arrive at the import as
 * one pool and resolve to one bucket. Stored as a bucket id it resolves as the item it is.
 */
internal fun bucketPerSection(items: Map<String, Int>): Map<String, Int> {
    val buckets = items.keys.mapNotNull { FLUID_PLACEMENTS[it] }.toSet()
    if (buckets.isEmpty()) return items
    val result = LinkedHashMap<String, Int>()
    items.forEach { (id, count) -> if (id !in FLUID_PLACEMENTS) result[id] = count }
    buckets.forEach { bucket -> result[bucket] = (result[bucket] ?: 0) + 1 }
    return result
}

/**
 * What an accepted review adds: every ticked row of every ticked section, summed per item.
 *
 * Summed, not assigned: the same item legitimately arrives once per section it appears in, and
 * the last row would otherwise replace the earlier ones (MCO-398).
 *
 * [rows] are `(section, item id, amount)` as the review posted them; an unticked row is simply
 * absent, because an unchecked checkbox submits nothing.
 */
fun acceptedReviewItems(includedSections: Set<Int>, rows: List<Triple<Int, String, Int>>): Map<String, Int> {
    val total = LinkedHashMap<String, Int>()
    rows.filter { (section, _, amount) -> section in includedSections && amount > 0 }
        .forEach { (_, itemId, amount) -> total[itemId] = addQuantities(total[itemId] ?: 0, amount) }
    return total
}

/** The most a material row may ask for, as the form's own quantity field allows. */
const val MAX_ROW_QUANTITY = 2_000_000_000

/** Two quantities of one row added, held at [MAX_ROW_QUANTITY] rather than wrapping negative. */
fun addQuantities(a: Int, b: Int): Int = (a.toLong() + b.toLong()).coerceIn(0, MAX_ROW_QUANTITY.toLong()).toInt()
