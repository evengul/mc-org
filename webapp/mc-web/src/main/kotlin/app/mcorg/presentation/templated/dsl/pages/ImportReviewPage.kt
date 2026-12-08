package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.project.ImportCaveats
import app.mcorg.presentation.templated.idea.short
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.project.ImportWarning
import app.mcorg.pipeline.project.ImportWarningKind
import app.mcorg.pipeline.project.ImportWarnings
import app.mcorg.pipeline.project.ImportWizardStep
import app.mcorg.pipeline.project.ImportedRuntimeMode
import app.mcorg.pipeline.project.ResolvedRegion
import app.mcorg.pipeline.project.ReviewedMaterial
import app.mcorg.pipeline.project.ReviewedMaterialsCodec
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr

/**
 * The import review screen (MCO-289 phase 1) — what the import *would* create, before it
 * creates it. "Not building the decorative shell" is a decision worth making while the
 * list is still a form, not after it is a hundred resource rows in a project.
 *
 * The whole material list is in this page's form — as a *single* field (MCO-315). It used to
 * be two fields per row, which walked straight into Ktor's 1000-parameter body cap and lost
 * everything past row ~466 of a 560-material schematic without saying so. One field per list
 * is flat in the number of rows; see [ReviewedMaterialsCodec] for the payload and for why
 * raising the cap was the wrong fix. The checkboxes are now pure UI — `import-review.js`
 * folds their state back into the field.
 *
 * Shared by both import doors (MCO-306): the schematic upload posts its parsed list here,
 * and an idea import arrives with the idea's requirements. [action] and [hiddenFields] are
 * the only difference — what the screen *does* is identical either way.
 *
 * **This screen does not swap materials, and should not grow the ability again (MCO-399).**
 * MCO-304 shipped batch substitution by family here and it was removed after one real use:
 * the `.litematic` is what you place blocks from once gathering is done, so rewriting the
 * gathering list without rewriting the file desyncs the two, and you find out at build time.
 * Litematica's own material-swap edits the schematic itself and keeps them in sync by
 * construction. That is the right door; this screen deliberately no longer offers a worse one.
 *
 * [regions] (MCO-398) split the list into collapsible sections, one per Litematica subregion,
 * each with a header checkbox that includes or excludes the whole thing. A 555-row flat table
 * is a screen people skip; sections are what make "I am not building the decorative shell" a
 * single click. Fewer than two regions renders with no group chrome at all — a lone region is
 * named after the schematic or left "Unnamed", so a header would wrap the list in noise.
 *
 * [warnings] (MCO-305) name the painful rows without standing in their way. Advisory only —
 * every warned row arrives checked. Since MCO-397 the strip above the list carries only the
 * kinds worth interrupting for — creative-only rows, and since MCO-321 hard-capped ones;
 * everything else is a row chip.
 *
 * [wizard] (MCO-459) makes this one step of a batch started from a plan's suggestion list.
 * The screen itself is unchanged — the review is the point, and MCO-306 put it here on
 * purpose — so the wizard adds only a position line, a Skip, a way out, and a submit that
 * promises the next step rather than the end. Null for every other door in, which is what
 * keeps a single import exactly what it was.
 */
/**
 * The door a review was reached by (MCO-720, MCO-646). Everything on the page that says where you
 * are or takes you back follows it: the breadcrumb, the phone header's ←, the meta line under the
 * h1, Cancel and the empty copy. A design import, single or a step of the farm-suggestion wizard,
 * reads `Designs › {design} › Review import` and goes back to the design; a schematic upload reads
 * `Worlds › {world} › Review import` and goes back to the roadmap.
 */
sealed interface ImportOrigin {
    data class Design(val ideaId: Int, val name: String) : ImportOrigin

    /** [fileNames] are the uploaded files, as the user named them: the meta line's "what". */
    data class Schematic(val fileNames: List<String>) : ImportOrigin
}

/** Where ← and Cancel go: the design for the design door, the roadmap for the schematic door. */
internal fun ImportOrigin.backHref(worldId: Int): String = when (this) {
    is ImportOrigin.Design -> Link.Ideas.single(ideaId)
    is ImportOrigin.Schematic -> Link.Worlds.world(worldId).roadmap().to
}

private fun ImportOrigin.backLabel(): String = when (this) {
    is ImportOrigin.Design -> "Design"
    is ImportOrigin.Schematic -> "Roadmap"
}

/** The empty list's copy names the thing you came from. */
internal fun ImportOrigin.emptyCopy(): String = when (this) {
    is ImportOrigin.Design -> "This design has no materials."
    is ImportOrigin.Schematic -> "This schematic contains no recognisable materials."
}

fun importReviewPage(
    user: TokenProfile,
    worldId: Int,
    worldName: String,
    projectName: String,
    requirements: Map<Item, Int>,
    action: String = "/worlds/$worldId/projects/from-schematic",
    hiddenFields: Map<String, String> = emptyMap(),
    placedCounts: Map<String, Int> = emptyMap(),
    regions: List<ResolvedRegion> = emptyList(),
    containerCounts: Map<String, Int> = emptyMap(),
    warnings: ImportWarnings = ImportWarnings(),
    unrecordableProductions: List<String> = emptyList(),
    offerAlreadyBuilt: Boolean = false,
    wizard: ImportWizardStep? = null,
    /**
     * The ways this design can be built, when there is more than one (MCO-463). Empty for every
     * idea with a single material list, and for the schematic door, which has no modes at all.
     */
    buildTimeModes: List<String> = emptyList(),
    chosenBuildTimeMode: String? = null,
    /** The review URL for another variant — see `reviewHrefFor`. */
    reviewHref: (String) -> String = { "" },
    /** The ways the built farm can be run, when there are several (MCO-413). */
    runtimeModes: List<ImportedRuntimeMode> = emptyList(),
    /**
     * What the design makes when it has a single way to run (MCO-646). Ignored when [runtimeModes]
     * is not empty: each mode then carries its own rates.
     */
    production: Map<Item, Int> = emptyMap(),
    /** Stack sizes for this world's version, so rows read in shulker boxes and stacks (MCO-707). */
    stackSizes: StackSizes = StackSizes.UNKNOWN,
    /** The door the review was reached by. */
    origin: ImportOrigin,
    /** What the design needs here, or does that this world leaves out (MCO-454, MCO-484). */
    caveats: ImportCaveats = ImportCaveats.NONE,
): String = pageShell(
    pageTitle = "Review import",
    user = user,
) {
    appHeader(
        worldName = worldName,
        worldId = worldId,
        user = user,
        back = HeaderBack(origin.backHref(worldId), origin.backLabel()),
        breadcrumbBlock = {
            when (origin) {
                is ImportOrigin.Design -> link("Designs", "/designs")
                    .link(origin.name, Link.Ideas.single(origin.ideaId))
                    .current("Review import")
                is ImportOrigin.Schematic -> link("Worlds", "/worlds")
                    .link(worldName, Link.Worlds.world(worldId).roadmap().to)
                    .current("Review import")
            }
        }
    )
    main {
        container {
            div("import-review__title") {
                wizardProgress(wizard)
                pageHeading(title = "Review import", metaContent = { importMeta(origin, worldName) })
            }

            form(classes = "import-review__form") {
                id = "import-review-form"
                method = kotlinx.html.FormMethod.post
                this.action = action
                // Posted with htmx so a validation error lands beside its field (MCO-646) rather
                // than replacing the review with a status page; success answers with HX-Redirect.
                // method/action stay, so the form still submits with scripting off.
                hxPost(action)
                hxTarget("this")
                hxSwap("none")

                hiddenFields.forEach { (field, fieldValue) ->
                    hiddenInput {
                        name = field
                        value = fieldValue
                    }
                }

                importCaveats(caveats)

                div("import-review__name-field") {
                    label {
                        htmlFor = "import-review-name"
                        +"Project name"
                    }
                    input(classes = "form-control") {
                        id = "import-review-name"
                        type = InputType.text
                        name = "name"
                        value = projectName
                        maxLength = "100"
                        required = true
                    }
                    fieldError("name")
                }

                buildTimeChoice(buildTimeModes, chosenBuildTimeMode, reviewHref)

                productionNotice(unrecordableProductions)

                alreadyBuiltControl(offerAlreadyBuilt)

                if (offerAlreadyBuilt) {
                    val rows = supplyRows(production, runtimeModes)
                    if (rows.isEmpty()) makesNothingNotice() else suppliesTable(rows, runtimeModes.size)
                }

                materialsSection(requirements, emptySet(), placedCounts, regions, containerCounts, warnings, stackSizes, origin)

                if (offerAlreadyBuilt) builtMaterialsLine(requirements)

                div("import-review__actions") {
                    primaryButton {
                        type = ButtonType.submit
                        // Both labels render and CSS shows one, as with the region toggle: the
                        // button is the last thing read before committing, and "Create project"
                        // above a struck-through list would be the wrong promise. Mid-batch
                        // both gain "& next", for the same reason — the button should say where
                        // it puts you (MCO-459).
                        val next = if (wizard != null && !wizard.isLast) " & next" else ""
                        span("import-review__submit--planned") { +"Create project$next" }
                        span("import-review__submit--built") { +"Record as built$next" }
                    }
                    if (wizard != null) {
                        // Skip is a link, not a form control: it must not submit. Passing on a
                        // design is a real answer — the batch was selected against a plan, and
                        // reading the list is when you find out one of them is wrong.
                        wizard.nextHref?.let { href ->
                            linkButton(ButtonVariant.GHOST) {
                                this.href = href
                                +"Skip this one"
                            }
                        }
                        linkButton(ButtonVariant.GHOST) {
                            href = wizard.returnHref
                            +"Done, back to plan"
                        }
                    } else {
                        linkButton(ButtonVariant.GHOST) {
                            href = origin.backHref(worldId)
                            +"Cancel"
                        }
                    }
                }
            }
        }
    }
}

/**
 * Over the project name, and neither stops the import.
 *
 * * One amber callout when the world is in a with-changes range (MCO-454, R3): "Needs changes on
 *   1.20.4:" and the design's note.
 * * One sentence when the design dupes what this world leaves out of its suggestions (MCO-484, R4).
 */
private fun FlowContent.importCaveats(caveats: ImportCaveats) {
    caveats.changesOn?.let { version ->
        div("callout import-review__caveat") {
            id = "import-review-changes"
            div("callout__body") {
                p {
                    span("callout__lead") { +"Needs changes on ${version.short()}:" }
                    caveats.note?.let { +" $it" }
                }
            }
        }
    }
    // A sentence, not a callout: the world's setting is about suggestions, and nothing is wrong.
    caveats.excludedDupes?.let { dupes ->
        p("import-review__lead import-review__caveat") {
            id = "import-review-dupes"
            +"This design dupes $dupes, and ${caveats.worldName} leaves those out of its suggestions. "
            +"Importing it here is still your call."
        }
    }
}

/**
 * "Review 2 of 3", with a dot per design (MCO-459).
 *
 * The count is the whole point of the component: the complaint that opened MCO-459 was not
 * that reviewing is slow, it was not knowing how much of it was left or how to get back. A
 * bare review screen answers neither.
 */
private fun FlowContent.wizardProgress(wizard: ImportWizardStep?) {
    if (wizard == null) return

    div("import-review__wizard") {
        span("import-review__wizard-count") { +"Review ${wizard.position} of ${wizard.total}" }
        div("import-review__wizard-dots") {
            repeat(wizard.total) { index ->
                val state = when {
                    index + 1 < wizard.position -> " import-review__wizard-dot--done"
                    index + 1 == wizard.position -> " import-review__wizard-dot--current"
                    else -> ""
                }
                span("import-review__wizard-dot$state") {}
            }
        }
    }
}

/**
 * "This is already built in my world" (MCO-457) — the one control on this screen that changes
 * what the import *is* rather than which rows it carries.
 *
 * Ticked, the project is created operational with its productions and no gathering list, so it
 * supplies the world's other plans immediately (MCO-287's DONE-is-producing rule). That is the
 * same fact MCO-298's "record an existing farm" records for a farm with no idea behind it; this
 * is the door that also keeps the idea's rates and the link back to it.
 *
 * It sits above the material list rather than beside it because it makes the whole list moot,
 * and the list is long. MCO-306's argument for reviewing — "not that part" — has no meaning for
 * a build that already exists, so ticking this strikes the list through wholesale rather than
 * hiding it: what the design cost is still worth seeing, it is just not work any more.
 *
 * No JavaScript. The label, the list and the submit button all key off `:has(:checked)` in CSS,
 * so the screen reads correctly with scripting off — and the server ignores the material field
 * entirely when the box is ticked, so nothing depends on the styling having happened.
 */
private fun FlowContent.alreadyBuiltControl(offer: Boolean) {
    if (!offer) return

    div("import-review__already-built") {
        label("import-review__already-built-label") {
            htmlFor = ALREADY_BUILT_ID
            input(type = InputType.checkBox, classes = "import-review__already-built-box") {
                id = ALREADY_BUILT_ID
                name = "alreadyBuilt"
            }
            span("import-review__already-built-text") {
                span("import-review__already-built-title") { +"This is already built in my world" }
                span("import-review__already-built-hint") {
                    +"Records it as a finished project that produces from now on, with nothing to gather."
                }
            }
        }
    }
}

private const val ALREADY_BUILT_ID = "import-review-already-built"

/**
 * What is being imported, and into where (MCO-646). The design door names the design and links
 * to it: the project name field below is editable and may already say something else. The
 * schematic door names the files, in monospace, since they are file names.
 */
private fun FlowContent.importMeta(origin: ImportOrigin, worldName: String) {
    // One inline run, so a long design name wraps as text rather than leaving the "·" stranded
    // at the end of a flex row.
    span("import-review__meta") {
        when (origin) {
            is ImportOrigin.Design -> a {
                href = Link.Ideas.single(origin.ideaId)
                +origin.name
            }
            is ImportOrigin.Schematic -> span("import-review__meta-files") {
                +origin.fileNames.ifEmpty { listOf("Schematic") }.joinToString(", ")
            }
        }
        +" · into $worldName"
    }
}

/** One row of what the farm supplies: an item, the modes that make it, at the best of their rates. */
internal data class SupplyRow(val item: Item, val modes: List<String>, val ratePerHour: Int)

/**
 * The rows of "Supplies once …" (MCO-646): the design page's Makes table, with one change. An item
 * several modes make is one row naming them all ("Oak Log · Oak, Azalea"), at the higher rate:
 * once the farm is Done every mode supplies (MCO-588), so the item is available at the best rate
 * any mode offers, and two rows for one item would read as two supplies.
 *
 * Modes win over [production] when there are any; they carry the rates, and the import writes them
 * instead of a flat production list.
 */
internal fun supplyRows(production: Map<Item, Int>, modes: List<ImportedRuntimeMode>): List<SupplyRow> {
    val rows = if (modes.isEmpty()) {
        production.map { (item, rate) -> SupplyRow(item, emptyList(), rate) }
    } else {
        modes.sortedBy { it.position }
            .flatMap { mode -> mode.production.map { (item, rate) -> Triple(item, mode.name, rate) } }
            .groupBy { it.first.id }
            .map { (_, makers) ->
                SupplyRow(makers.first().first, makers.map { it.second }.distinct(), makers.maxOf { it.third })
            }
    }
    return rows.sortedWith(compareByDescending<SupplyRow> { it.ratePerHour }.thenBy { it.item.name })
}

/**
 * What the design supplies once it is a project (MCO-646), as the design page's Makes and a built
 * farm's MAKES draw it: item, mode, rate. The heading says when: "once Done" for a planned import,
 * "once recorded" when the already-built box is ticked, which CSS swaps with no script.
 */
private fun FlowContent.suppliesTable(rows: List<SupplyRow>, modeCount: Int) {
    val named = modeCount > 1
    div("import-review__supplies") {
        div("import-review__supplies-head") {
            sectionHeading(note = if (named) "$modeCount modes" else rows.size.toString()) {
                span("import-review__supplies--planned") { +"Supplies once Done" }
                span("import-review__supplies--built") { +"Supplies once recorded" }
            }
        }
        // The design page's Makes table (MCO-644), which stays a table at 375 rather than
        // stacking into cards as a data-table does: three short columns fit a phone.
        table("design-table") {
            thead {
                tr {
                    th { +"Item" }
                    if (named) th { +"Mode" }
                    th(classes = "design-table__num") { +"Rate" }
                }
            }
            tbody {
                rows.forEach { row ->
                    tr {
                        td { itemName(row.item.id, row.item.name) }
                        if (named) td("design-table__mode") { +row.modes.joinToString(", ") }
                        td("design-table__num") {
                            if (row.ratePerHour > 0) {
                                +ratePerHourText(row.ratePerHour)
                            } else {
                                span("design-table__muted") { +"rate unknown" }
                            }
                        }
                    }
                }
            }
        }
        if (named) {
            p("import-review__supplies-hint") { +"Once the project is Done, the farm supplies what every mode makes." }
        }
    }
}

/**
 * A design that lists nothing it makes, recorded as built (MCO-646, frame I3): the import marks it
 * `makes_nothing` (MCO-727), so it lands in the roadmap's Done panel without being asked again.
 * Shown only while the already-built box is ticked; a planned import is not Done yet, so there is
 * nothing to say.
 */
private fun FlowContent.makesNothingNotice() {
    p("import-review__makes-nothing") {
        +"The design lists nothing it makes, so it goes to Done as making nothing. Add what it makes from the project if it does."
    }
}

/**
 * The materials, folded to one line once the already-built box is ticked: "Materials 63 · Nothing to
 * gather: it's built". CSS shows this and hides the list; the server ignores the list in that case.
 */
private fun FlowContent.builtMaterialsLine(requirements: Map<Item, Int>) {
    div("import-review__built-materials") {
        // One line, as the board draws it: "Materials 63 · Nothing to gather: it's built".
        div("import-review__supplies-head") {
            sectionHeading("Materials", note = requirements.size.toString())
            span("import-review__built-materials-line") { +"· Nothing to gather: it's built" }
        }
    }
}

/**
 * One group of rows. [name] is null for a schematic that has nothing worth grouping by, which
 * is the common case and renders exactly as the screen did before MCO-398 — no group chrome.
 */
private data class MaterialGroup(val name: String?, val rows: List<Pair<Item, Int>>)

private fun FlowContent.materialsSection(
    requirements: Map<Item, Int>,
    excluded: Set<String>,
    placedCounts: Map<String, Int>,
    regions: List<ResolvedRegion>,
    containerCounts: Map<String, Int>,
    warnings: ImportWarnings,
    stackSizes: StackSizes,
    origin: ImportOrigin,
) {
    div("import-review__materials") {
        val groups = groupsFor(requirements, regions)

        // One order for the whole section: the hidden field and the tables must describe the
        // same rows in the same sequence. `import-review.js` rebuilds the field from the
        // checkboxes in DOM order, so the two only agree if this order is the render order.
        val allRows = groups.flatMap { it.rows }

        materialsField(allRows, excluded)
        warningStrip(warnings)
        materialsSummary(groups, allRows, excluded)
        stockedLead(allRows, containerCounts)
        // Sections stack rule to rule, so they share one box; a lone group is just its table.
        if (groups.any { it.name != null }) {
            div("import-review__regions") {
                groups.forEachIndexed { index, group ->
                    regionGroup(index, group, excluded, placedCounts, containerCounts, warnings, stackSizes)
                }
            }
        } else {
            groups.forEachIndexed { index, group ->
                materialsTable(index, group.rows, excluded, placedCounts, containerCounts, warnings, stackSizes)
            }
        }

        // The server refuses an empty list too, but a form with no rows at all should not have
        // reached this page in the first place.
        if (allRows.isEmpty()) {
            p("form-error") { +origin.emptyCopy() }
        }
        fieldError(ReviewedMaterialsCodec.FIELD)
    }
}

/**
 * Says, once and above the rows, how much of this list is stock rather than structure.
 *
 * The per-row chip is the detail; this is the part that is actually readable. The reported case
 * was a 519,844-unit import whose largest row — 362,706 carved pumpkins, 70% of the total — was
 * what that wither farm consumes, and a chip on one row of hundreds is not how anyone finds
 * that out. The claim worth making up front is *most of this is not the building*.
 *
 * Deliberately not phrased as a problem. Stocked containers are normal and usually intended —
 * the same fixture set has a shulker loader that is 96% redstone, which is simply what a shulker
 * loader is for. The line reports a proportion and stops; the reader decides whether they want
 * that much of it.
 *
 * A line, not the `!` strip. MCO-397 cut that strip back to creative-only rows — the one kind
 * that asks for a decision before the import lands. Nothing here is wrong, so a warning icon
 * would repeat exactly the mistake MCO-397 undid.
 *
 * Silent below a fifth of the list. A sorter's filter items are container contents too, and
 * every redstone build has some; announcing a 2% share would turn a real distinction into
 * chrome that appears on every import and is read on none.
 */
private fun FlowContent.stockedLead(allRows: List<Pair<Item, Int>>, containerCounts: Map<String, Int>) {
    if (containerCounts.isEmpty()) return

    val total = allRows.sumOf { it.second.toLong() }
    if (total <= 0) return

    // Against the rows actually on screen, so the share and the list agree. A container count
    // for a row that resolution dropped is not part of what the user is being shown.
    val shown = allRows.map { it.first.id }.toSet()
    val stocked = containerCounts.filterKeys { it in shown }.values.sumOf { it.toLong() }
    if (stocked <= 0) return

    val percent = (stocked * 100 / total).toInt()
    if (percent < 20) return

    p("import-review__stocked-lead") {
        // "items", as the count line a few lines above says: both are sums of quantities, so the
        // same word means the same thing on both (MCO-646 made that line a quantity sum).
        +"$percent% of this list (${"%,d".format(Locale.ROOT, stocked)} items) is what the build is stocked "
        +"with (filter items, fuel, whatever it consumes) and not blocks it places. That is "
        +"normal for a farm or a sorter, but the amount is the original builder's, so it is worth "
        +"a look before you gather it."
    }
}

/**
 * Splits the list into the groups the screen offers.
 *
 * Grouping needs **more than one** region to be worth anything. Litematica names a lone region
 * after the schematic itself, or leaves it `"Unnamed"` — every real single-region fixture in
 * `mc-nbt/src/test/resources` does one or the other — so a header there would be noise wrapped
 * around the entire list. Those files render exactly as they did before MCO-398.
 */
private fun groupsFor(requirements: Map<Item, Int>, regions: List<ResolvedRegion>): List<MaterialGroup> {
    val byQuantity = compareByDescending<Pair<Item, Int>> { it.second }.thenBy { it.first.name }

    // The mapper already drops regions that resolve to nothing; this keeps the screen honest
    // if one ever arrives anyway, rather than rendering a section with an empty table.
    val populated = regions.filter { it.requirements.isNotEmpty() }

    if (populated.size < 2) {
        return listOf(MaterialGroup(null, requirements.toList().sortedWith(byQuantity)))
    }

    // Largest section first: on a build whose decorative shell is the thing you want to strike,
    // the section worth a decision is usually the big one.
    return populated
        .map { MaterialGroup(groupName(it, populated), it.requirements.sortedWith(byQuantity)) }
        .sortedByDescending { group -> group.rows.sumOf { it.second.toLong() } }
}

/**
 * What a section is called once several files can contribute them (MCO-414).
 *
 * The file is the part the user recognises — they named it, and for a build split by dimension
 * the name usually says which half it is. The region name inside is Litematica's, and for a
 * single-region file it merely repeats the schematic, so showing both would read as
 * "Sorter (nether) — Sorter (nether)".
 *
 * So: the file alone when it contributed one section, and `file — region` when it contributed
 * several and the region name actually adds something. Regions from a single-file import carry
 * no file at all and keep their own names, exactly as before.
 */
private fun groupName(region: ResolvedRegion, all: List<ResolvedRegion>): String {
    val fallback = region.name.ifBlank { "Unnamed section" }
    val file = region.sourceFile?.takeIf { it.isNotBlank() } ?: return fallback

    val siblings = all.count { it.sourceFile == region.sourceFile }
    if (siblings < 2) return file

    val regionName = region.name.trim()
    val addsNothing = regionName.isBlank() ||
        regionName.equals("Unnamed", ignoreCase = true) ||
        regionName.equals(file, ignoreCase = true)

    return if (addsNothing) file else "$file · $regionName"
}

private const val MATERIALS_FIELD_ID = "import-review-materials-field"

/**
 * The list itself — every row, its quantity and whether it is struck — in one field
 * (MCO-315). Rewritten by `import-review.js` whenever a checkbox moves.
 *
 * Struck rows are carried rather than dropped, so the payload always describes the list the
 * server rendered. That is what lets [ReviewedMaterialsCodec]'s declared row count tell a
 * user's exclusions apart from a transport truncating the list — the failure MCO-315 fixed.
 *
 * Without JavaScript this still submits the list exactly as the server rendered it; only the
 * exclusions would be missed, and the payload's declared row count means nothing can be lost
 * without the server saying so.
 */
private fun FlowContent.materialsField(rows: List<Pair<Item, Int>>, excluded: Set<String>) {
    hiddenInput {
        id = MATERIALS_FIELD_ID
        name = ReviewedMaterialsCodec.FIELD
        value = ReviewedMaterialsCodec.encode(
            rows.map { (item, amount) -> ReviewedMaterial(item.id, amount, item.id !in excluded) }
        )
    }
}

/**
 * The strip carries the kinds that change what the build *is* — creative-only rows (MCO-397)
 * and hard-capped ones (MCO-321) — and nothing else.
 *
 * MCO-305 gave every warning kind a paragraph here, which put a `!` above the fold of every
 * import. Most did not earn it. "Not really materials" is gone entirely (MCO-396 — those rows
 * no longer exist). "Slow to gather" is the row chip alone: a wither skeleton skull *is* a
 * grind, but the user chose the build knowing that, and interrupting them with it reads as an
 * error where there is none.
 *
 * What is left are the kinds a user cannot act on later. A creative-only row is one to strike
 * now, before it becomes a permanently blocked plan node. A limited-supply row is not one to
 * strike at all — it is genuinely required — but "there is one of these in your world and the
 * design wants 55" is the single most important thing to know before the gathering starts, and
 * a chip's hover text is not where that belongs. A `!` is proportionate for both.
 *
 * Creative-only comes first: it is the one asking for a decision on this screen.
 *
 * Long creative-only lists are truncated — the per-row chips carry the full detail. Capped rows
 * are listed one per line with their own reason, because the cap differs per item and the set
 * is deliberately tiny (see `LIMITED_SUPPLY_NOTES`).
 */
private fun FlowContent.warningStrip(warnings: ImportWarnings) {
    val blocked = warnings.of(ImportWarningKind.UNOBTAINABLE)
    val capped = warnings.of(ImportWarningKind.LIMITED_SUPPLY)
    if (blocked.isEmpty() && capped.isEmpty()) return

    div("callout import-review__warnings") {
        div("callout__body") {
            if (blocked.isNotEmpty()) {
                p("import-review__warning") {
                    span("callout__lead") { +"${ImportWarningKind.UNOBTAINABLE.heading}: " }
                    +unobtainableLine(blocked)
                }
            }
            capped.forEach { warning ->
                p("import-review__warning") {
                    span("callout__lead") { +"${ImportWarningKind.LIMITED_SUPPLY.heading}: " }
                    // Kept included on purpose — these rows are functional, not decorative, so
                    // the useful thing to say is what kind of problem this is, not "uncheck it".
                    +"${warning.item.name} (${warning.amount}): ${warning.message}"
                }
            }
        }
    }
}

/**
 * Which way this design is being built (MCO-463), when its author recorded more than one.
 *
 * ## Why it is on this screen at all
 *
 * A build-time variant changes *what the project costs*: the 4-module cobblestone farm needs about
 * four times the materials of the single-module one, and they are different `.litematic` files.
 * That is the same class of decision as unchecking the decorative shell, so it belongs to the
 * screen whose whole job is showing what the import will cost — made deliberately, not defaulted
 * silently in a pipeline the user never sees.
 *
 * ## Links, not radios
 *
 * Choosing re-runs the review GET rather than toggling anything client-side. Everything on this
 * page is derived from the chosen variant — the material list, MCO-305's warnings, the totals, the
 * creative-only strip — so re-deriving all of it server-side is the only way they cannot disagree.
 * A radio that swapped the table alone would leave the warnings describing a different build,
 * which is exactly the two-answers-to-one-question shape that MCO-458/460/461 were all instances
 * of. The chosen name also rides the form as a hidden field, so the POST imports what was on
 * screen.
 *
 * Renders nothing at all below two variants, which is every idea that has no build-time axis.
 */
private fun FlowContent.buildTimeChoice(
    available: List<String>,
    chosen: String?,
    reviewHref: (String) -> String,
) {
    if (available.size < 2) return

    div("import-review__build-time") {
        p("import-review__build-time-label") { +"This design can be built more than one way" }
        p("import-review__build-time-hint") {
            +"Each way costs different materials. The list below is for the one selected."
        }
        div("import-review__build-time-options") {
            available.forEach { mode ->
                val isChosen = mode == chosen
                if (isChosen) {
                    // The current one is not a link: it goes nowhere, and making it clickable
                    // invites a reload that changes nothing.
                    span("import-review__build-time-option import-review__build-time-option--chosen") {
                        +mode
                    }
                } else {
                    a(classes = "import-review__build-time-option") {
                        href = reviewHref(mode)
                        +mode
                    }
                }
            }
        }
    }
}

/**
 * What the idea claims to produce that this world cannot record (MCO-456).
 *
 * Productions are not reviewable — they are the author's statement about their farm, not work
 * this world is agreeing to do (MCO-306) — so this is a notice and not a control. It exists
 * because the alternative is silence: the import succeeds, the farm supplies less than the idea
 * page said it would, and nothing anywhere connects the two.
 *
 * Info rather than warning. Nothing is wrong with the import and nothing is lost that this
 * version could have used; a full-weight warning here would outrank the creative-only strip,
 * which is about materials the user is about to go and gather.
 */
private fun FlowContent.productionNotice(unrecordable: List<String>) {
    if (unrecordable.isEmpty()) return

    div("callout callout--info import-review__warnings") {
        div("callout__body") {
            p("import-review__warning") {
                span("callout__lead") { +"Not recorded as production: " }
                +itemNamesFromIds(unrecordable)
                +". This design says it produces these, but this world's Minecraft version has no "
                +"such item. The project is created without them."
            }
        }
    }
}

/**
 * A readable name for an id the catalog cannot name.
 *
 * These ids resolve to nothing in this world's version, so there is no stored display name to
 * look up — `minecraft:sculk_shrieker` becomes `Sculk Shrieker` here rather than being shown
 * raw. Same four-then-a-count cutoff as [namesOf].
 */
private fun itemNamesFromIds(ids: List<String>): String {
    val shown = ids.take(4).joinToString(", ") { id ->
        id.substringAfter(':').split('_').joinToString(" ") { word ->
            word.replaceFirstChar { it.uppercase() }
        }
    }
    val rest = ids.size - 4
    return if (rest > 0) "$shown and $rest more" else shown
}

/**
 * "Bubble Column, 126. Nothing in this Minecraft version produces it, so the plan shows it as
 * blocked." (MCO-646). Up to four names, then a count: a strip that lists thirty items is a wall,
 * not a warning. Names are "Item, amount", separated by semicolons once there are several, so a
 * count never reads as the next name.
 */
internal fun unobtainableLine(flagged: List<ImportWarning>): String {
    val shown = flagged.take(4).joinToString("; ") { "${itemKind(it.item.name).first}, ${formatPlainCount(it.amount.toLong())}" }
    val rest = flagged.size - 4
    val names = if (rest > 0) "$shown and $rest more" else shown
    val one = flagged.size == 1
    return "$names. Nothing in this Minecraft version produces ${if (one) "it" else "them"}, " +
        "so the plan shows ${if (one) "it" else "them"} as blocked."
}

/**
 * The head of the list (MCO-646, frame I2): the heading, the one sentence that says materials
 * become resources, and a count of what is still in.
 *
 * The sentence lives here, over the table, rather than under the h1: it is about the rows, and it
 * is the one place the page says they become resources to gather. "The project's checklist" is
 * where a struck row can be added back (MCO-740).
 *
 * The count line is a sum, so a plain count (MCO-707 rule 3): "2,951 of 3,081 items · 2 of 3
 * sections". It counts items, not materials, because the struck rows' quantities are what leaves
 * the gathering. `import-review.js` recounts it as boxes move; the server renders the state it was
 * given, so it reads right with scripting off.
 */
private fun FlowContent.materialsSummary(
    groups: List<MaterialGroup>,
    allRows: List<Pair<Item, Int>>,
    excluded: Set<String>,
) {
    sectionHeading("Materials")
    p("import-review__lead") {
        +"Each material becomes a resource to gather in the project. Untick what you won't build; you can add it back from the project's checklist."
    }
    if (allRows.isEmpty()) return
    val total = allRows.sumOf { it.second.toLong() }
    val kept = allRows.filter { it.first.id !in excluded }.sumOf { it.second.toLong() }
    // A section is in while any of its rows is, as the script counts a partly ticked one.
    val sections = if (groups.size > 1) {
        groups.count { group -> group.rows.any { it.first.id !in excluded } } to groups.size
    } else {
        null
    }
    p("import-review__count") {
        id = COUNT_ID
        +countLine(kept, total, sections)
    }
}

private const val COUNT_ID = "import-review-count"

/** "2,951 of 3,081 items · 2 of 3 sections"; no sections part for an ungrouped list. */
internal fun countLine(kept: Long, total: Long, sections: Pair<Int, Int>?): String = buildString {
    append(formatPlainCount(kept)).append(" of ").append(formatPlainCount(total))
    append(if (total == 1L) " item" else " items")
    if (sections != null) append(" · ").append(sections.first).append(" of ").append(sections.second).append(" sections")
}

/**
 * One section of a multi-region schematic (MCO-398), collapsed by default.
 *
 * Collapsed is the point: 555 rows in one flat table is a screen people skip, and the thing
 * that makes it skippable is that nothing tells you where one part of the build ends and the
 * next begins. The section header carries enough — name, material count, item total — to
 * decide "not building that" without expanding it.
 *
 * The checkbox in the header includes or excludes everything inside. It is deliberately
 * nameless like every other box on this screen: `import-review.js` folds it into the single
 * materials field, and it submits nothing of its own.
 *
 * Since MCO-646 the section is a disclosure set off by rules with a chevron, as the design
 * page's Materials is (MCO-743 board I2). It used to be a box with a worded "Show materials"
 * toggle, argued for when the section was a bordered card whose chevron read as decoration; a
 * full-width row with a rule above it reads as a row that opens. A section left out is struck
 * through and says "left out" after its counts, which CSS keys off the header box alone.
 */
private fun FlowContent.regionGroup(
    index: Int,
    group: MaterialGroup,
    excluded: Set<String>,
    placedCounts: Map<String, Int>,
    containerCounts: Map<String, Int>,
    warnings: ImportWarnings,
    stackSizes: StackSizes,
) {
    val items = group.rows.sumOf { it.second.toLong() }
    details("import-review__region") {
        summary("import-review__region-summary") {
            input(type = InputType.checkBox, classes = "import-review__region-include") {
                id = "region-include-$index"
                checked = true
                attributes["aria-label"] = "Include everything in ${group.name}"
            }
            span("import-review__region-text") {
                span("import-review__region-name") { +(group.name ?: "") }
                span("import-review__region-meta") {
                    +"${group.rows.size} ${if (group.rows.size == 1) "material" else "materials"}"
                    +" · ${formatPlainCount(items)} ${if (items == 1L) "item" else "items"}"
                    span("import-review__region-left-out") { +" · left out" }
                }
            }
        }
        materialsTable(index, group.rows, excluded, placedCounts, containerCounts, warnings, stackSizes)
    }
}

/**
 * Says how much of a row is stock the build carries rather than blocks it places (MCO-322).
 *
 * Litematica saves chest, hopper, dispenser and dropper contents alongside the blocks, and the
 * material list has always merged the two. What is in those containers is normally deliberate —
 * the filter items a sorter needs, the redstone a shulker loader loads, the carved pumpkins that
 * keep wither skeletons from despawning. This does not mark a mistake, and must not read as
 * though it does.
 *
 * It is worth marking because the two are different kinds of ask. Placed blocks are structure
 * and their count follows from its shape; stock is consumable, occupies no volume, and its
 * quantity is whatever scale the original builder worked at — a fine thing to want less of. A
 * real perimeter farm's list was 70% carved pumpkins and a shulker loader's 96% redstone, both
 * entirely correct and both easy to mistake for structure at a glance.
 *
 * **Marked, never excluded.** A chip in the same register as MCO-396's `placed N×`: a fact about
 * where a number came from, sitting next to the number, with no control attached and nothing
 * unchecked on its behalf.
 *
 * Two shapes, because "all of it" and "some of it" are different facts. A row that is entirely
 * stock says so plainly; a partly-stocked row gives the count, since "12 in containers" against
 * a quantity of 40 is what tells you the other 28 are structure.
 */
private fun FlowContent.containerMarker(item: Item, amount: Int, fromContainers: Int?) {
    if (fromContainers == null || fromContainers <= 0) return

    val all = fromContainers >= amount
    span("import-review__stocked") {
        attributes["title"] = if (all) {
            "Every ${item.name} here is container contents: what the build is stocked with, " +
                "not a block it places. Filter items, fuel and consumables normally " +
                "arrive this way."
        } else {
            "${"%,d".format(Locale.ROOT, fromContainers)} of these were in containers when the schematic was " +
                "saved; the rest are placed blocks."
        }
        +if (all) "in containers" else "${"%,d".format(Locale.ROOT, fromContainers)} in containers"
    }
}

private fun FlowContent.materialsTable(
    groupIndex: Int,
    rows: List<Pair<Item, Int>>,
    excluded: Set<String>,
    placedCounts: Map<String, Int>,
    containerCounts: Map<String, Int>,
    warnings: ImportWarnings,
    stackSizes: StackSizes,
) {
    div("import-review__table-wrap") {
        // The design page's table (MCO-644), which stays three columns at 375 rather than
        // stacking each row into a card as a data-table does (MCO-646, board I2).
        table(classes = "design-table import-review__table") {
            id = "import-review-table-$groupIndex"
            thead {
                tr {
                    th(classes = "import-review__include-cell") { +"Include" }
                    th { +"Item" }
                    th(classes = "design-table__num") { +"Quantity" }
                }
            }
            tbody {
                rows.forEach { (item, amount) ->
                    // Scoped by group: the same item can legitimately appear in two sections,
                    // and a duplicate DOM id would point every label at the first one's box.
                    val rowId = "$groupIndex-" + item.id.replace(Regex("[^a-zA-Z0-9]"), "-")
                    tr("import-review__row") {
                        td("import-review__include-cell") {
                            // Deliberately nameless: the box submits nothing of its own. It
                            // describes one row of the single materials field, which
                            // `import-review.js` rebuilds from these boxes (MCO-315). Two
                            // fields per row is what overflowed the body's parameter cap.
                            input(type = InputType.checkBox, classes = "import-review__include") {
                                id = "include-$rowId"
                                checked = item.id !in excluded
                                attributes["data-item-id"] = item.id
                                attributes["data-amount"] = amount.toString()
                                attributes["aria-label"] = "Include ${item.name}"
                            }
                        }
                        td {
                            label("import-review__item-name") {
                                htmlFor = "include-$rowId"
                                itemName(item.id, item.name)
                            }
                            warnings.forItem(item.id)?.let { warning ->
                                span("import-review__flag") {
                                    // The item's own reason where it has one (MCO-321), so the
                                    // dragon egg's chip explains the cap rather than the category.
                                    attributes["title"] = warning.message
                                    +warning.kind.chip
                                }
                            }
                            // One bucket, and the cell count it stands for (MCO-396). The
                            // amount column is what you gather; this is what the schematic
                            // holds, so the row still reconciles against Litematica's list.
                            placedCounts[item.id]?.let { cells ->
                                span("import-review__placed") {
                                    attributes["title"] =
                                        "The schematic places $cells of these. A bucket is reusable, so you only need to carry one."
                                    +"placed ${"%,d".format(Locale.ROOT, cells)}×"
                                }
                            }
                            containerMarker(item, amount, containerCounts[item.id])
                        }
                        td("design-table__num") {
                            // Rounded up to what you fill (MCO-707). The exact count stays in the
                            // checkbox's data-amount, which is what the import carries.
                            quantity(stackSizes.quantityOf(item.id, amount.toLong()).rounded())
                        }
                    }
                }
            }
        }
    }
}
