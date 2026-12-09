package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.pipeline.idea.commonsteps.ItemFacts
import app.mcorg.pipeline.idea.commonsteps.stackSizes
import app.mcorg.pipeline.idea.single.IdeaMaterial
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.dsl.pages.ModeUse
import app.mcorg.item.Experience
import app.mcorg.presentation.templated.dsl.pages.ratePerHourText
import app.mcorg.presentation.templated.dsl.pages.useRateText
import app.mcorg.presentation.templated.dsl.pages.useRows
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.toText
import kotlinx.html.FlowContent
import kotlinx.html.TR
import kotlinx.html.checkBoxInput
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr

/** How many Makes rows a phone shows before "Show all". */
internal const val MAKES_SHOWN = 5

/** How many material rows show before "Show all", once the disclosure is open. */
internal const val MATERIALS_SHOWN = 8

private data class MakesRow(val itemId: String, val mode: String?, val rate: Int?)

/**
 * Makes (MCO-412, reshaped by MCO-644): item and rate, the same table as a built farm's MAKES
 * (MCO-738), with a Mode column only once there is more than one mode. A design that makes
 * nothing has no section at all, and says nothing about it (MCO-743 frame 3).
 *
 * Rows read largest rate first across every mode; an unmeasured item keeps its row.
 */
internal fun FlowContent.designMakes(modes: List<IdeaProductionMode>, items: Map<String, ItemFacts>) {
    val populated = modes.filter { it.rates.isNotEmpty() }
    if (populated.isEmpty()) return
    val named = populated.size > 1

    val rows = populated
        .flatMap { mode -> mode.rates.map { (itemId, rate) -> MakesRow(itemId, mode.name.takeIf { named }, rate) } }
        .sortedWith(compareByDescending<MakesRow> { it.rate ?: -1 }.thenBy { it.itemId })

    section("design-page__block design-page__block--makes design-makes") {
        id = "design-makes"
        div("design-page__head") {
            sectionHeading(
                "Makes",
                note = if (named) "${populated.size} modes" else rows.size.toString(),
                classes = "design-page__heading",
            )
        }
        foldedTable(
            rows = rows,
            shown = MAKES_SHOWN,
            foldId = "design-makes-all",
            // A Mode column leaves a half too narrow for the item names (MCO-644 UX review).
            split = !named,
            head = {
                th { +"Item" }
                if (named) th { +"Mode" }
                th(classes = "design-table__num") { +"Rate" }
            },
        ) { row ->
            td { itemName(row.itemId, items[row.itemId]?.name ?: itemDisplayName(row.itemId, null)) }
            if (named) td("design-table__mode") { +(row.mode ?: "") }
            td("design-table__num") {
                if (row.rate != null && row.rate > 0 && Experience.isExperience(row.itemId)) {
                    // Points, with the level a player recognises under it (MCO-834).
                    +Experience.rateText(row.rate)
                    Experience.levelEquivalent(row.rate)?.let { span("design-table__sub") { +it } }
                } else if (row.rate != null && row.rate > 0) {
                    +ratePerHourText(row.rate)
                } else {
                    span("design-table__muted") { +"rate unknown" }
                }
            }
        }
        // Run modes are one farm run different ways; build variants are different builds. It is
        // about what the farm supplies, so it stays under Makes even when Uses follows.
        if (named && populated.none { it.isBuildTime }) {
            p("form-help-text") { +"One mode runs at a time. Once built, the farm can supply any of them." }
        }
    }
}

/**
 * Uses (MCO-452, boards U2 and U4): what the farm eats while it runs, right under Makes in the same
 * table, Item, Mode, Rate. The mode column appears when the farm has more than one mode, even if
 * only one row, and modes sharing a rate share a row ("All 7 modes"). A blank rate reads "not
 * measured". A design that uses nothing has no section.
 *
 * The stock it needs to start stays in Materials: that is a build cost, this is upkeep.
 */
internal fun FlowContent.designUses(modes: List<IdeaProductionMode>, items: Map<String, ItemFacts>) {
    if (modes.none { it.uses.isNotEmpty() }) return
    val populated = modes.filter { it.rates.isNotEmpty() || it.uses.isNotEmpty() }
    val rows = useRows(
        populated.flatMap { mode -> mode.uses.map { (itemId, rate) -> ModeUse(itemId, mode.name, rate) } },
        allModes = populated.map { it.name },
    )
    val named = rows.any { it.modes != null }

    section("design-page__block design-page__block--uses design-makes") {
        id = "design-uses"
        div("design-page__head") {
            sectionHeading("Uses", note = rows.size.toString(), classes = "design-page__heading")
        }
        foldedTable(
            rows = rows,
            shown = MAKES_SHOWN,
            foldId = "design-uses-all",
            split = !named,
            head = {
                th { +"Item" }
                if (named) th { +"Mode" }
                th(classes = "design-table__num") { +"Rate" }
            },
        ) { row ->
            td { itemName(row.itemId, items[row.itemId]?.name ?: itemDisplayName(row.itemId, null)) }
            if (named) td("design-table__mode") { +(row.modes ?: "") }
            td("design-table__num") {
                val rate = useRateText(row.ratePerHour)
                if (rate != null) +rate else span("design-table__muted") { +"not measured" }
            }
        }
    }
}

/**
 * Materials (MCO-443): a disclosure, closed by default, whose summary is enough to decide on.
 * Rows are in shulker boxes and stacks rounded up (MCO-707 rule 1); the summary's total is a sum,
 * so a plain count (rule 3).
 *
 * A design with build-time variants has no base list: each variant owns a complete list that
 * replaces it (MCO-463), so each is shown with its own total, since how much more one costs is
 * the comparison worth making.
 */
internal fun FlowContent.designMaterials(
    materials: List<IdeaMaterial>,
    modes: List<IdeaProductionMode>,
    items: Map<String, ItemFacts>,
) {
    val stackSizes = items.stackSizes()
    val named: (String, String?) -> String = { id, catalog -> catalog ?: items[id]?.name ?: id.prettifyId() }

    val base = materials.map { MaterialRow(it.itemId, named(it.itemId, it.name), it.quantity.toLong()) }
    val variants = modes.filter { it.isBuildTime && it.requirements.isNotEmpty() }
        .map { mode ->
            mode.name to mode.requirements.map { (id, q) -> MaterialRow(id, named(id, null), q.toLong()) }
                .sortedByDescending { it.quantity }
        }
    if (base.isEmpty() && variants.isEmpty()) return

    details("design-page__block design-page__block--materials design-disclosure") {
        id = "design-materials"
        summary("design-disclosure__summary") {
            span("design-disclosure__text") {
                sectionHeading("Materials", classes = "design-page__heading")
                when {
                    base.isNotEmpty() -> materialsSummary(base, stackSizes)
                    variants.size == 1 -> materialsSummary(variants.single().second, stackSizes)
                    else -> span("design-disclosure__line") { +"Built ${variants.size} ways, each with its own list" }
                }
            }
        }
        div("design-disclosure__body") {
            if (base.isNotEmpty()) {
                materialTable(base, stackSizes, "design-materials-all")
            } else {
                variants.forEachIndexed { i, (name, rows) ->
                    div("design-materials__variant") {
                        sectionHeading(name, note = materialCountLine(rows), level = 3, classes = "design-page__heading")
                        materialTable(rows, stackSizes, "design-materials-all-$i")
                    }
                }
            }
        }
    }
}

internal data class MaterialRow(val itemId: String, val name: String, val quantity: Long)

/** "51 materials · 2,778 items": a sum, so a plain count. */
internal fun materialCountLine(rows: List<MaterialRow>): String {
    val n = rows.size
    return "$n ${if (n == 1) "material" else "materials"} · ${formatPlainCount(rows.sumOf { it.quantity })} items"
}

/** "Most: White Concrete 8 st, White Stained Glass 7 st, Hopper 7 st". */
internal fun mostLine(rows: List<MaterialRow>, stackSizes: StackSizes): String =
    "Most: " + rows.sortedByDescending { it.quantity }.take(3).joinToString(", ") { row ->
        "${itemKind(row.name).first} ${stackSizes.quantityOf(row.itemId, row.quantity).rounded().toText()}"
    }

private fun FlowContent.materialsSummary(rows: List<MaterialRow>, stackSizes: StackSizes) {
    span("design-disclosure__line") { +materialCountLine(rows) }
    span("design-disclosure__most") { +mostLine(rows, stackSizes) }
}

private fun FlowContent.materialTable(rows: List<MaterialRow>, stackSizes: StackSizes, foldId: String) {
    foldedTable(rows = rows, shown = MATERIALS_SHOWN, foldId = foldId, split = false, head = null) { row ->
        td { itemName(row.itemId, row.name) }
        td("design-table__num") { quantity(stackSizes.quantityOf(row.itemId, row.quantity).rounded()) }
    }
}

/**
 * A table that shows its first [shown] rows and folds the rest behind "Show all N", without a
 * script: a visually hidden checkbox and its label, and CSS that shows the folded rows once it is
 * checked and turns the label into "Show fewer" (`pages/design-page.css`). A `<details>` cannot
 * live inside a table.
 *
 * [split] lays the rows out in two tables side by side at desktop width, where every row shows
 * and the toggle is hidden (MCO-743, "A · A design — 1440").
 */
private fun <T> FlowContent.foldedTable(
    rows: List<T>,
    shown: Int,
    foldId: String,
    split: Boolean,
    head: (TR.() -> Unit)?,
    row: TR.(T) -> Unit,
) {
    val folds = rows.size > shown
    val halves = if (split && folds) rows.chunked((rows.size + 1) / 2) else listOf(rows)
    div(if (halves.size > 1) "design-fold design-fold--split" else "design-fold") {
        if (folds) {
            checkBoxInput(classes = "design-fold__toggle visually-hidden") { id = foldId }
        }
        div("design-fold__tables") {
            var index = 0
            halves.forEach { half ->
                table("design-table") {
                    if (head != null) thead { tr { head() } }
                    tbody {
                        half.forEach { r ->
                            tr(if (index >= shown) "design-fold__more" else null) { row(r) }
                            index++
                        }
                    }
                }
            }
        }
        if (folds) {
            label(buttonClasses(ButtonVariant.GHOST, small = true, classes = "design-fold__show")) {
                htmlFor = foldId
                // The label stays where it is when toggled, so keyboard focus has somewhere to be.
                span("design-fold__label-more") { +"Show all ${rows.size}" }
                span("design-fold__label-less") { +"Show fewer" }
            }
        }
    }
}

/**
 * Select keys and rate keys are raw ids ("minecraft:iron_ingot"). Tidied for reading when the
 * catalog has no name for the item.
 */
internal fun String.prettifyId(): String = substringAfter(':')
    .split('_')
    .filter { it.isNotBlank() }
    .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

internal fun String.isLinkable(): Boolean = startsWith("http://") || startsWith("https://")

/**
 * [catalogName] with its suffix dropped, or the tidied [itemId] when the catalog has no name for it.
 * Shared by every idea surface that shows an item to the person writing or reading a design.
 */
internal fun itemDisplayName(itemId: String, catalogName: String?): String = when {
    Experience.isExperience(itemId) -> Experience.NAME
    else -> catalogName?.removeSuffix(" (Block)")?.removeSuffix(" (Item)") ?: itemId.prettifyId()
}
