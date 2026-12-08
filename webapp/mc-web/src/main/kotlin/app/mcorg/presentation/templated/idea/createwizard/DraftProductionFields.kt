package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.ButtonVariant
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
import kotlinx.html.script
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.UL
import kotlinx.html.ul
import kotlinx.html.unsafe


/**
 * Stands in for the mode index inside `#production-mode-template`, replaced when a mode is added.
 *
 * Chosen to survive HTML attribute escaping and to be findable — it appears in element ids, field
 * names and the combo's scope, so a change here has to match [productionScript]'s substitution.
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
        // MODE_INDEX_TOKEN is substituted for the real index on insert.
        //
        // Raw <template> because kotlinx.html only offers `template` on PhrasingContent, and this
        // sits in flow content. The rendered fragment carries its own wrapping <div>, which is why
        // the script picks the block out by class rather than taking firstElementChild.
        // A way to run it only: a way to build it is added by the server (MCO-804), because its
        // list has a row in Materials, and the first one takes the list already there (board WA4).
        IdeaModeKind.RUNTIME.let { kind ->
            unsafe {
                raw(
                    "<template id=\"production-mode-template-${kind.name}\">" +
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
                        } +
                        "</template>"
                )
            }
        }

        div("production-mode-actions") {
            div("production-mode-action") {
                ghostButton {
                    type = ButtonType.button
                    id = "add-production-mode"
                    attributes["onclick"] = "addProductionMode('RUNTIME')"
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
        // productionScript() is the form's, not this block's: the block is swapped in again when a
        // way to build it is added, and its listeners would be added twice.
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
                    labelText = "Item",
                )
            }
            ghostButton(classes = "production-mode__another") {
                type = ButtonType.button
                attributes["onclick"] = "showProductionSearch(this)"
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
                    // A way that was added can be taken out again (owner, 2026-12-07). The form parses
                    // whatever indices are left, so a gap is harmless.
                    ghostButton(small = true, classes = "production-mode__remove") {
                        type = ButtonType.button
                        attributes["onclick"] = "removeProductionMode(this)"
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
                labelText = "Item",
            )
        }
        ghostButton(classes = "production-uses__another") {
            type = ButtonType.button
            attributes["onclick"] = "showUseSearch(this)"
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

private fun perHour(name: String, rate: Int?) = rate?.let { "$name ${"%,d".format(Locale.ROOT, it)} / hour" } ?: name

/**
 * A closed row's second line (board WA1): the way's fastest output and how fast, "Cherry Log
 * 71,700 / hour", and how many more it makes. design-ways.js computes the same line in the page.
 */
internal fun wayMakesLine(mode: DesignFormProductionMode, itemNames: Map<String, String>): String {
    val top = mode.rates.entries.sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
        .firstOrNull() ?: return "Nothing listed"
    val lead = perHour(itemDisplayName(top.key, itemNames[top.key]), top.value)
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
 * be worse than none. [productionScript]'s `addProductionRate` builds the same markup client-side.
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
            +"Per hour"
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
            attributes["onclick"] = "this.closest('li').remove()"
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
    val lead = top.value?.let { "$name ${"%,d".format(Locale.ROOT, it)} / hour" } ?: name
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
        val lead = perHour(itemDisplayName(it.key, itemNames[it.key]), it.value)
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
 * Adding a rate row and adding a mode, client-side.
 *
 * The item comes from a real catalog search now (MCO-417), one combo per mode, so an id that is not
 * an item cannot be entered rather than being caught at publish. `ValidateIdeaProductionsStep`
 * still checks ids server-side — drafts saved before this could carry anything.
 */
internal fun productionScript() = """
    /**
     * Makes the picked item's row in its mode and puts the cursor in its rate (MCO-442). [uses] adds
     * to what the mode uses rather than what it makes (MCO-452): same row, another field.
     */
    function addProductionRate(block, uses) {
        var index = block.dataset.modeIndex;
        var combo = block.querySelector((uses ? '.production-uses__add' : '.production-mode__add') + ' .item-search-combo');
        var itemId = selectedItemIn(combo);
        var itemLabel = selectedItemLabelIn(combo);
        if (!itemId) return;

        var field = uses ? 'productionUse' : 'productionRate';
        var list = document.getElementById((uses ? 'production-uses-' : 'production-rates-') + index);
        var existing = list.querySelector('[data-item-id="' + itemId + '"]');
        if (!existing) {
            var inputId = (uses ? 'production-use-' : 'production-rate-') + index + '-' + itemId.replace(':', '-');
            var li = document.createElement('li');
            li.className = 'item-req production-rate';
            li.dataset.itemId = itemId;
            li.innerHTML = '<span class="production-rate__name"></span>' +
                '<label class="production-rate__label" for="' + inputId + '">Per hour</label>' +
                '<input type="number" min="0" class="form-control production-rate__input" id="' + inputId + '"' +
                ' name="' + field + '[' + index + '][' + itemId + ']" value=""' + (uses ? ' placeholder="Not measured"' : '') + '>' +
                '<button type="button" class="${buttonClasses(ButtonVariant.GHOST, classes = "production-rate__remove")}" onclick="this.closest(\'li\').remove()">Remove</button>';
            // As text: the name comes from the catalog, and markup built from it is not ours to trust.
            li.querySelector('.production-rate__name').textContent = itemLabel;
            li.querySelector('button').setAttribute('aria-label', 'Remove ' + itemLabel);
            list.appendChild(li);
            existing = li;
        }
        clearSelectedItem(combo);
        block.classList.remove('production-mode--adding');
        var usesPart = block.querySelector('.production-uses');
        if (usesPart) usesPart.classList.remove('production-uses--adding');
        existing.querySelector('input[type=number]').focus();
        refreshProductionRecommendation();
    }

    function showUseSearch(button) {
        var part = button.closest('.production-uses');
        part.classList.add('production-uses--adding');
        var input = part.querySelector('.production-uses__add .item-search-input');
        if (input) input.focus();
    }

    function showProductionSearch(button) {
        var block = button.closest('.production-mode');
        block.classList.add('production-mode--adding');
        var input = block.querySelector('.production-mode__add .item-search-input');
        if (input) input.focus();
    }

    // A pick in a mode's search is the add. Read in the capture phase: selectSearchedItem
    // (item-search.js) empties the result list as it runs, so by the bubble phase the option is out
    // of the document and no longer knows its mode. The add itself waits until the pick has filled
    // the combo.
    document.addEventListener('click', function (event) {
        var option = event.target && event.target.closest && event.target.closest('.item-search-option');
        var add = option && option.closest('.production-mode__add, .production-uses__add');
        if (!add) return;
        var block = add.closest('.production-mode');
        var uses = add.classList.contains('production-uses__add');
        setTimeout(function () { addProductionRate(block, uses); }, 0);
    }, true);

    function refreshProductionRecommendation() {
        var note = document.getElementById('production-recommendation');
        if (!note) return;
        var farm = document.querySelector('.category-radio[value="FARM"]');
        var isFarm = farm && farm.checked;
        var hasRates = document.querySelectorAll('#production-modes input[name^="productionRate["]').length > 0;
        note.classList.toggle('production-recommendation--hidden', !isFarm || hasRates);
    }

    document.addEventListener('change', function (event) {
        if (event.target && event.target.classList.contains('category-radio')) {
            refreshProductionRecommendation();
        }
    });

    document.addEventListener('click', function (event) {
        // Removing the last rate should bring the note back.
        if (event.target && event.target.tagName === 'BUTTON') setTimeout(refreshProductionRecommendation, 0);
    });

    /**
     * Takes a way out, with its outputs and materials. The last one left loses its Remove: a design
     * with one way has no ways to speak of, which is how the server draws it too.
     */
    function removeProductionMode(button) {
        button.closest('.production-mode').remove();
        var left = document.querySelectorAll('#production-modes .production-mode');
        if (left.length === 1) {
            var lone = left[0].querySelector('.production-mode__remove');
            if (lone) lone.remove();
        }
        refreshProductionRecommendation();
    }

    function addProductionMode(kind) {
        var groups = document.getElementById('production-modes');
        var container = document.getElementById('production-ways-' + (kind || 'RUNTIME'));
        var section = document.getElementById('draft-productions');
        var index = parseInt(section.dataset.modeCount, 10);
        section.dataset.modeCount = index + 1;

        // The first mode only grows a name field, and becomes a row, once there is a second one to
        // tell it apart from (MCO-803).
        groups.classList.remove('production-ways-groups--alone');
        groups.querySelectorAll('.production-mode').forEach(function (block) {
            block.classList.remove('production-mode--alone');
            var hidden = block.querySelector('input[type=hidden][name$="][name]"]');
            if (hidden) {
                var kindInput = block.querySelector('input[type=hidden][name$="][kind]"]');
                var field = document.createElement('label');
                field.className = 'production-mode__name-field';
                var caption = document.createElement('span');
                caption.className = 'form-label';
                caption.textContent = 'Name';
                var named = document.createElement('input');
                named.type = 'text';
                named.className = 'form-control production-mode__name';
                named.name = hidden.name;
                // Keep whatever the hidden input held — a mode that already has a name keeps it
                // when it grows a visible field.
                named.value = hidden.value;
                named.placeholder = kindInput && kindInput.value === 'BUILD_TIME'
                    ? '4 modules, or With storage'
                    : 'Max speed, or Skeletons only';
                field.appendChild(caption);
                field.appendChild(named);
                hidden.replaceWith(field);
            }
        });

        // Cloned from the server-rendered template so the new mode's search combo is identical to
        // the existing ones — including the hx-vals carrying this draft's version range.
        var template = document.getElementById('production-mode-template-' + (kind || 'RUNTIME'));
        if (!template) return;
        var markup = template.innerHTML.split('$MODE_INDEX_TOKEN').join(index);
        var holder = document.createElement('div');
        holder.innerHTML = markup;
        var block = holder.querySelector('.production-mode');
        if (!block) return;
        // Opened after it is inserted, so it closes whichever row was open and is there to be named
        // (board WA4). Inserted already open, the browser closes the newcomer instead: a `details`
        // joining a name group that has an open member gives way to it.
        container.appendChild(block);
        block.open = true;

        // The combo's hx-get is inert until htmx is told about the new nodes.
        if (window.htmx) htmx.process(block);
        var name = block.querySelector('.production-mode__name');
        if (name) name.focus();
    }
""".trimIndent()
