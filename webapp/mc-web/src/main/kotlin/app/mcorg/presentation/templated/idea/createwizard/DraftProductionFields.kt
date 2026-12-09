package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.item.Experience
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.DesignFormProductionMode
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.idea.itemDisplayName
import app.mcorg.presentation.hxTrigger
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.details
import kotlinx.html.summary
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.h3
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.UL
import kotlinx.html.ul


/**
 * Stands in for the mode index inside `#production-mode-template`, replaced when a mode is added.
 *
 * Chosen to survive HTML attribute escaping and to be findable: it appears in element ids, field
 * names and the combo's scope. The template carries it as `data-mode-index-token`, which is where
 * `design-form.js` reads it.
 */
private const val MODE_INDEX_TOKEN = "__MODE_INDEX__"

/**
 * What this idea produces (MCO-412).
 *
 * ## Why modes are almost invisible here
 *
 * Almost every farm has one mode with one set of items, and this exact field carried a
 * Mode → (Item → Rate) nesting once before: MCO-204 tore it out as "the single most tedious thing
 * in the form", and it "never got filled". The model needs modes back — an ice farm runs full
 * speed or slowed, a nether fortress farm has six ways to run — but the form must not charge the
 * common case for the rare one.
 *
 * So the first mode has no name field and is never called a mode. You add items and rates. Only
 * when you press "This farm can be run another way" does a second block appear, and only then do
 * names show up at all — including on the first block, which has to be nameable once there is
 * something to distinguish it from.
 */
fun FlowContent.draftProductionFields(
    data: DesignFormData,
    itemNames: Map<String, String>,
    /** The way to show open, by its index: the one "It can be built another way" just added. */
    openWay: Int? = null,
    /** Whether the list in Materials just became the first way's (board WA4), said on [openWay]. */
    baseListHandedOver: Boolean = false,
) {
    val modes = data.productionModes.orEmpty().ifEmpty { listOf(DesignFormProductionMode()) }
    val versionRange = data.versionRange ?: MinecraftVersionRange.Unbounded

    val isFarm = data.category == IdeaCategory.FARM
    val hasRates = modes.any { it.rates.isNotEmpty() }

    div("design-makes-fields") {
        id = DESIGN_PRODUCTIONS_ID
        attributes["data-mode-count"] = modes.size.toString()


        // Recommended, not required (MCO-412). Requiring it would undo MCO-310, whose whole point
        // was making capture fast enough that the bank fills up — and an author who has watched a
        // video but not built the farm honestly does not know the rate yet. A gate would either
        // block that capture or teach people to type a number they made up, and an invented rate
        // is worse than a missing one.
        //
        // So state the consequence instead of nagging. It is a real one and it is specific: farm
        // suggestions match demand against produced items (MCO-294), so a farm with nothing here
        // is invisible to exactly the moment it was worth capturing for.
        div("callout callout--info production-recommendation") {
            id = "production-recommendation"
            if (!isFarm || hasRates) classes = classes + "production-recommendation--hidden"
            span("callout__body") {
                +"Worth filling in for a farm: Seam suggests farms by what they produce, so one "
                +"with no output here will not come up when a world needs that item."
            }
        }

        // Once there are two, each way is a ruled row headed by its kind in words (MCO-803, boards
        // WA1–WA3): closed, it is the comparison (what it makes and how fast, and for a way to
        // build it, how much its list holds); open, it is the block it always was. Rows are
        // `details` sharing one name, so opening one closes the other without a script.
        //
        // Ways to run it come first, then ways to build it, each in the author's order. The index
        // keeps the order the ways were added in, because their fields, search and upload hang off
        // it. `[position]` carries the order shown, and it is what is saved.
        val lone = modes.size == 1
        val shown = waysInOrder(modes)
        div("production-ways-groups") {
            id = "production-modes"
            if (lone) classes = classes + "production-ways-groups--alone"
            WAY_KINDS.forEach { kind ->
                div("production-ways") {
                    h3("production-ways__heading") { +kind.waysHeading() }
                    div("production-ways__rows") {
                        id = "production-ways-${kind.name}"
                        shown.filter { it.value.kind == kind }.forEach { (index, mode) ->
                            productionModeBlock(
                                index.toString(), mode,
                                showName = !lone,
                                position = shown.indexOfFirst { it.index == index },
                                versionRange = versionRange, itemNames = itemNames,
                                open = lone || index == openWay,
                                namingHint = baseListHandedOver && index == openWay,
                                openOnArrival = index == openWay,
                            )
                        }
                    }
                }
            }
        }

        // The block a new mode is cloned from, rendered by the server so the search combo inside it
        // is the real thing — same hx-vals, same version range. Building it in JS instead would mean
        // maintaining the markup twice and interpolating server state into a string (MCO-417).
        // The template names MODE_INDEX_TOKEN in `data-mode-index-token`, and the script substitutes
        // the real index for it on insert.
        //
        // The rendered fragment carries its own wrapping <div>, which is why the script picks the
        // block out by class rather than taking firstElementChild.
        // A way to run it only: a way to build it is added by the server (MCO-804), because its
        // list has a row in Materials, and the first one takes the list already there (board WA4).
        IdeaModeKind.RUNTIME.let { kind ->
            formTemplate(
                mapOf("id" to "production-mode-template-${kind.name}", "data-mode-index-token" to MODE_INDEX_TOKEN),
                createHTML().div {
                    productionModeBlock(
                        index = MODE_INDEX_TOKEN,
                        mode = DesignFormProductionMode(kind = kind),
                        showName = true,
                        position = 0,
                        open = true,
                        versionRange = versionRange,
                        itemNames = emptyMap(),
                    )
                },
            )
        }
        // A picked item's row, for what a way makes and for what it uses: the same row the server
        // draws, with the way's index and the item id as placeholders.
        listOf(RATE_FIELD to "production-rate-template", USE_FIELD to "production-use-template").forEach { (field, templateId) ->
            formTemplate(
                mapOf(
                    "id" to templateId, "data-mode-index-token" to MODE_INDEX_TOKEN, "data-item-token" to ITEM_TOKEN,
                    // What design-form.js and design-ways.js need to label an experience row (MCO-834).
                    "data-experience-id" to Experience.ID, "data-experience-rate-label" to Experience.RATE_LABEL,
                ),
                createHTML().ul { productionRateRow(MODE_INDEX_TOKEN, ITEM_TOKEN, "", null, field) },
            )
        }

        div("production-mode-actions") {
            div("production-mode-action") {
                ghostButton {
                    type = ButtonType.button
                    id = "add-production-mode"
                    attributes["data-way-add"] = IdeaModeKind.RUNTIME.name
                    +"It can be run another way"
                }
                p("form-help-text") {
                    +"Same build, another output, like a tree farm's oak and birch modes. Each way has its own Makes and Uses."
                }
            }
            // The second door, and the one MCO-463 exists for. Phrased as a question about the
            // design rather than about the schema: an author knows whether their farm has a bigger
            // version; nobody knows what a "build-time mode" is until they are told.
            div("production-mode-action") {
                ghostButton {
                    type = ButtonType.button
                    id = "add-build-time-mode"
                    // The form comes back with the way added, and Materials with a row for it
                    // (MCO-804): the first time, the list already dropped becomes the first way's.
                    hxPost(ADD_WAY_TO_BUILD_IT_URL)
                    hxInclude("closest form")
                    // The answer is partials: these ways, Materials and the files.
                    hxSwap("none")
                    +"It can be built another way"
                }
                p("form-help-text") { +"Other materials, like 4 modules or one. Its .litematic goes in Materials." }
            }
        }
    }
}

const val DESIGN_PRODUCTIONS_ID = "draft-productions"
const val ADD_WAY_TO_BUILD_IT_URL = "/designs/create/ways"

/**
 * The ways in the order they are shown and saved: ways to run it first, then ways to build it, each
 * in the author's order. The index is each way's place in [modes], which its fields hang off.
 */
internal fun waysInOrder(modes: List<DesignFormProductionMode>): List<IndexedValue<DesignFormProductionMode>> {
    val indexed = modes.withIndex().toList()
    return WAY_KINDS.flatMap { kind -> indexed.filter { it.value.kind == kind } }
}

/**
 * One way: a row whose summary compares it with the others, and the block it opens to.
 *
 * [showName] is false while there is only one way. The row is then drawn as a plain block (its
 * summary hidden, always open) and the name is carried unseen: it is stored as blank and becomes
 * "Default" on save, because an author who was never asked about ways has not chosen one.
 */
private fun FlowContent.productionModeBlock(
    index: String,
    mode: DesignFormProductionMode,
    showName: Boolean,
    /** Where it is shown among all the ways, and the order it is saved in (MCO-803). */
    position: Int,
    versionRange: MinecraftVersionRange,
    /** Catalog names for the draft's ids — see [draftItemRequirementFields] (MCO-445). */
    itemNames: Map<String, String>,
    open: Boolean = !showName,
    /** "Name the first way too": the list in Materials just became the first way's (board WA4). */
    namingHint: Boolean = false,
    /** The way just added by the server, to open once it is in the page. */
    openOnArrival: Boolean = false,
) {
    val isBuildTime = mode.kind == IdeaModeKind.BUILD_TIME
    details("production-mode") {
        attributes["name"] = WAYS_GROUP
        attributes["data-mode-index"] = index
        if (!showName) classes = classes + "production-mode--alone"
        if (open) attributes["open"] = ""
        // Opened again once it is in the page (design-ways.js): swapped in while the old rows are
        // still there, it joins a name group with an open member and the browser closes it.
        if (openOnArrival) attributes["data-way-open"] = ""

        // The comparison, recomputed from the fields below on change (design-ways.js). No badge and
        // no side bar for its kind (MCO-659): the heading above the rows says it in words.
        summary("production-mode__summary") {
            span("production-mode__title") {
                if (mode.name.isBlank()) classes = classes + "production-mode__title--unset"
                +mode.name.ifBlank { unnamedWay(position) }
            }
            span("production-mode__line production-mode__makes-line") { +wayMakesLine(mode, itemNames) }
            if (isBuildTime) {
                span("production-mode__line production-mode__materials-line") { +wayMaterialsLine(mode.requirements) }
            }
        }

        // What Remove this way leaves in the row until Save (MCO-805, board WR2): what goes with it,
        // and a way back. Shown only on a removed way; design-ways.js writes the sentence from the
        // fields as they are when Remove is pressed, and the name on Keep.
        div("production-mode__gone") {
            p("production-mode__gone-line") {}
            ghostButton(small = true, classes = "production-mode__keep") {
                type = ButtonType.button
                attributes["data-way-keep"] = ""
                +"Keep this way"
            }
        }

        div("production-mode__body") {
            // Which kind this is, carried explicitly rather than inferred from whether a material list
            // happens to be present. A build-time variant whose .litematic has not been dropped yet is
            // still build-time, and inferring would silently demote it on save.
            hiddenInput {
                name = "productionMode[$index][kind]"
                value = mode.kind.name
            }
            hiddenInput(classes = "production-mode__position") {
                name = "productionMode[$index][position]"
                value = position.toString()
            }

            if (showName) {
                label("production-mode__name-field") {
                    span("form-label") { +"Name" }
                    input(type = InputType.text, classes = "form-control production-mode__name") {
                        name = "productionMode[$index][name]"
                        value = mode.name
                        placeholder = mode.kind.namePlaceholder()
                    }
                }
                if (namingHint) p("form-help-text") { +"Name the first way too. The list you dropped is its list now." }
            } else {
                // Carries the existing name rather than blanking it. A mode can be named and then
                // become the only one — delete the rates from "Slowed" and "Max speed" is alone — and
                // writing "" here would rename it to Default on the next save, silently discarding a
                // name the author chose.
                hiddenInput {
                    name = "productionMode[$index][name]"
                    value = mode.name
                }
            }

            span("production-mode__label") { +"Makes" }
            ul("wizard-item-list production-mode__rates") {
                id = "production-rates-$index"
                mode.rates.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
                    .forEach { (itemId, rate) ->
                        productionRateRow(index, itemId, itemDisplayName(itemId, itemNames[itemId]), rate)
                    }
            }

            // Picking an item makes its row, and the rate is typed on the row (MCO-442): a one-item farm
            // needs no Add click. Once a mode has a row the search folds behind "+ Add another item".
            div("production-mode__add") {
                // A real catalog search, one per mode, scoped by the mode index (MCO-417). Before this
                // the field took a raw id and the script prepended "minecraft:" to it, so "Blue Ice"
                // became minecraft:Blue Ice — accepted here, matched nothing in MCO-294, and failed the
                // whole import of the idea into every world.
                draftItemSearchCombo(
                    scope = "production-$index",
                    versionRange = versionRange,
                    placeholder = "Search items by name...",
                    ariaLabel = "Item it makes",
                    offerExperience = true,
                )
            }
            ghostButton(classes = "production-mode__another") {
                type = ButtonType.button
                attributes["data-way-item-search"] = "makes"
                +"+ Add another item"
            }

            productionUses(index, mode, versionRange, itemNames)

            // A way to build it keeps its list, its files and its uploads in Materials, one row per
            // way (MCO-804, board WA3); here it says only what it makes and uses.

            // The way's last line (board WA2). Move up is the only way to change the order, and the
            // first way in its list has none (CSS). Remove is offered on a way once there are two, and
            // taken from the last one left.
            div("production-mode__acts") {
                secondaryButton(small = true, classes = "production-mode__up") {
                    type = ButtonType.button
                    attributes["data-way-up"] = ""
                    +"Move up"
                }
                if (showName) {
                    // A way that was added can be taken out again (owner, 2026-12-07). Until Save it
                    // stays in the page with its inputs disabled, so Keep puts it back as it was
                    // (MCO-805, design-ways.js). The form parses whatever indices are left, so a gap
                    // is harmless.
                    ghostButton(small = true, classes = "production-mode__remove") {
                        type = ButtonType.button
                        attributes["data-way-remove"] = ""
                        +"Remove this way"
                    }
                }
            }
            }
    }
}

/**
 * What this way of running it eats per hour (MCO-452, board U1): the same two fields as Makes, item
 * and per hour, under its own label. Blank is "not measured", stored as NULL, never 0.
 *
 * Its own wrapper and classes rather than a second `.production-mode__rates`: the Makes search folds
 * away once Makes has a row (`:has(.production-mode__rates li)`), and a use must not count as one.
 */
private fun FlowContent.productionUses(
    index: String,
    mode: DesignFormProductionMode,
    versionRange: MinecraftVersionRange,
    itemNames: Map<String, String>,
) {
    div("production-uses") {
        span("production-mode__label") { +"Uses" }
        ul("wizard-item-list production-uses__rows") {
            id = "production-uses-$index"
            mode.uses.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
                .forEach { (itemId, rate) ->
                    productionRateRow(index, itemId, itemDisplayName(itemId, itemNames[itemId]), rate, field = USE_FIELD)
                }
        }
        div("production-uses__add") {
            draftItemSearchCombo(
                scope = "use-$index",
                versionRange = versionRange,
                placeholder = "Search items by name...",
                ariaLabel = "Item it uses",
            )
        }
        ghostButton(classes = "production-uses__another") {
            type = ButtonType.button
            attributes["data-way-item-search"] = "uses"
            +"+ Add something it uses"
        }
        p("form-help-text") {
            +"What it eats while it runs. Stock to start it, like the first bone meal, belongs in Materials."
        }
    }
}

/** The order the kinds' rows are shown in: running it is the common case, and it comes first. */
private val WAY_KINDS = listOf(IdeaModeKind.RUNTIME, IdeaModeKind.BUILD_TIME)

/** The rows' shared `details` name, so opening one way closes the open one (MCO-803). */
private const val WAYS_GROUP = "production-ways"

private fun IdeaModeKind.waysHeading() = when (this) {
    IdeaModeKind.RUNTIME -> "Ways to run it"
    IdeaModeKind.BUILD_TIME -> "Ways to build it"
}

/** Examples, not instructions, and no em-dash (MCO-659). design-ways.js has the same two. */
private fun IdeaModeKind.namePlaceholder() = when (this) {
    IdeaModeKind.RUNTIME -> "Max speed, or Skeletons only"
    IdeaModeKind.BUILD_TIME -> "4 modules, or With storage"
}

/** A closed row's name while it has none: what MCO-802 saves it as, and that it is not set (board WA4). */
internal fun unnamedWay(position: Int) = "Way ${position + 1}, not named yet"

/** "Ice 72,000 / hour", or "Experience 12,000 points / hour" (MCO-834). design-ways.js has the same. */
private fun perHour(itemId: String, name: String, rate: Int?) = rate?.let {
    if (Experience.isExperience(itemId)) "$name ${Experience.rateText(it)}" else "$name ${"%,d".format(Locale.ROOT, it)} / hour"
} ?: name

/**
 * A closed row's second line (board WA1): the way's fastest output and how fast, "Cherry Log
 * 71,700 / hour", and how many more it makes. design-ways.js computes the same line in the page.
 */
internal fun wayMakesLine(mode: DesignFormProductionMode, itemNames: Map<String, String>): String {
    val top = mode.rates.entries.sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
        .firstOrNull() ?: return "Nothing listed"
    val lead = perHour(top.key, itemDisplayName(top.key, itemNames[top.key]), top.value)
    val more = mode.rates.size - 1
    return if (more > 0) "$lead, and $more more" else lead
}

/**
 * A way to build it's third line (board WA3): how much its list holds, "36 materials, 3,938 items".
 * A count and a sum, unlike [materialsSummary], which names the largest line for the drop zone.
 */
internal fun wayMaterialsLine(requirements: Map<String, Int>): String {
    if (requirements.isEmpty()) return "No materials yet"
    val lines = requirements.size
    val items = requirements.values.sum()
    val materials = if (lines == 1) "1 material" else "$lines materials"
    val total = if (items == 1) "1 item" else "${"%,d".format(Locale.ROOT, items)} items"
    return "$materials, $total"
}

/** The parameter a mode's makes rows post under, and the one its uses rows do (MCO-452). */
private const val RATE_FIELD = "productionRate"
private const val USE_FIELD = "productionUse"

/**
 * One item a mode makes, with its rate editable in place. An empty rate is an unmeasured one: knowing
 * a farm makes bamboo is worth recording even when nobody has timed it, and an invented rate would
 * be worse than none. A picked item's row is copied from this same markup (`production-rate-template`).
 */
private fun UL.productionRateRow(index: String, itemId: String, name: String, rate: Int?, field: String = RATE_FIELD) {
    li("item-req production-rate") {
        // The add-a-rate script de-duplicates on this attribute. Scoped per mode by the enclosing
        // <ul>, since one item can appear in several.
        attributes["data-item-id"] = itemId
        val inputId = "${if (field == USE_FIELD) "production-use" else "production-rate"}-$index-${itemId.replace(':', '-')}"
        span("production-rate__name") { +name }
        label("production-rate__label") {
            htmlFor = inputId
            // Experience is counted in points, not items (MCO-834); design-form.js says the same
            // on a row it adds.
            +(if (Experience.isExperience(itemId)) Experience.RATE_LABEL else "Per hour")
        }
        input(type = InputType.number, classes = "form-control production-rate__input") {
            id = inputId
            this.name = "$field[$index][$itemId]"
            min = "0"
            value = rate?.toString() ?: ""
            // A blank use is saved as not measured, never 0, and says so (board U1).
            if (field == USE_FIELD) placeholder = "Not measured"
        }
        ghostButton(classes = "production-rate__remove") {
            type = ButtonType.button
            attributes["data-remove-closest"] = "li"
            attributes["aria-label"] = "Remove $name"
            +"Remove"
        }
    }
}

/**
 * The "What it makes and uses" disclosure's summary line (board F2): "Nothing listed", or the
 * fastest output, "Ice 72,000 / hour", and how many more there are. A farm that uses something reads
 * as board U1 draws it instead: "Makes 5 items · uses Bone Meal".
 */
internal fun whatItMakesSummary(modes: List<DesignFormProductionMode>, itemNames: Map<String, String>): String {
    val used = modes.flatMap { it.uses.keys }.distinct()
    if (modes.size > 1) return waysSummary(modes, used, itemNames)
    // Board U1: once it uses something, "Makes 5 items · uses Bone Meal".
    if (used.isNotEmpty()) {
        val made = modes.flatMap { it.rates.keys }.distinct().size
        val makes = when (made) {
            0 -> "Makes nothing listed"
            1 -> "Makes 1 item"
            else -> "Makes $made items"
        }
        val first = itemDisplayName(used.first(), itemNames[used.first()])
        val uses = if (used.size == 1) "uses $first" else "uses $first, and ${used.size - 1} more"
        return "$makes · $uses"
    }
    val rates = modes.flatMap { it.rates.entries }
    if (rates.isEmpty()) return "Nothing listed"
    val top = rates.sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }).first()
    val name = itemDisplayName(top.key, itemNames[top.key])
    val lead = perHour(top.key, name, top.value)
    val more = rates.map { it.key }.distinct().size - 1
    return if (more > 0) "$lead, and $more more" else lead
}

/**
 * The summary once a design has more than one way (MCO-803, boards WA1, WA3, WA4): how many ways,
 * of which kind, and the fastest output of any of them. "And 6 more" counts the other ways that
 * list an output, not items: the tree farm's Azalea Mode makes Oak Log too, and is still a way. A
 * way that lists nothing yet is not one more of anything.
 *
 * A design with both kinds of way is not drawn yet ("mixedW"), so it reads "3 ways". One that uses
 * something says so after, as a single way does: "· uses Bone Meal".
 */
private fun waysSummary(modes: List<DesignFormProductionMode>, used: List<String>, itemNames: Map<String, String>): String {
    val kinds = modes.map { it.kind }.distinct()
    val ways = when (kinds.singleOrNull()) {
        IdeaModeKind.RUNTIME -> "${modes.size} ways to run it"
        IdeaModeKind.BUILD_TIME -> "${modes.size} ways to build it"
        null -> "${modes.size} ways"
    }
    val top = modes.flatMap { it.rates.entries }
        .sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
        .firstOrNull()
    val listing = modes.count { it.rates.isNotEmpty() }
    val makes = top?.let {
        val lead = perHour(it.key, itemDisplayName(it.key, itemNames[it.key]), it.value)
        if (listing > 1) ": $lead, and ${listing - 1} more" else ": $lead"
    } ?: ""
    val uses = used.firstOrNull()?.let { first ->
        val name = itemDisplayName(first, itemNames[first])
        if (used.size == 1) " · uses $name" else " · uses $name, and ${used.size - 1} more"
    } ?: ""
    return ways + makes + uses
}

/**
 * What "What it makes and uses" can still hold once it lists something (owner, 2026-12-08): a farm
 * that makes something and uses nothing on record does not say that uses go here. One that only
 * uses says "Makes nothing listed" already, and an empty one is named by its title.
 */
internal fun whatItMakesAlso(modes: List<DesignFormProductionMode>): List<String> {
    val makes = modes.any { it.rates.isNotEmpty() }
    val uses = modes.any { it.uses.isNotEmpty() }
    return if (makes && !uses) listOf("what it uses") else emptyList()
}

/**
 * The one line an author reads to tell two variants apart without expanding either.
 *
 * Deliberately leads with the total rather than the item count: "1,600 cobblestone" next to
 * "400 cobblestone" is the check that catches the likely mistake here, which is dropping the same
 * file into two variants when four downloads have near-identical names.
 */
private fun materialsSummary(requirements: Map<String, Int>): String {
    if (requirements.isEmpty()) return "No materials yet"
    val largest = requirements.maxByOrNull { it.value }!!
    val name = largest.key.substringAfter(':').replace('_', ' ')
    val rest = requirements.size - 1
    val total = "%,d".format(Locale.ROOT, largest.value)
    return if (rest == 0) "$total $name" else "$total $name, and $rest more"
}
