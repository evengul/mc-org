package app.mcorg.presentation.templated.idea

import app.mcorg.item.Experience
import app.mcorg.pipeline.idea.DupingFilter
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.pipeline.idea.DesignFilters
import app.mcorg.pipeline.idea.DesignLibraryView
import app.mcorg.pipeline.idea.DesignMatch
import app.mcorg.pipeline.idea.DesignOutput
import app.mcorg.pipeline.idea.DesignSummary
import app.mcorg.pipeline.idea.MakesLine
import app.mcorg.pipeline.idea.SHELF_PREVIEW
import app.mcorg.pipeline.idea.Shelf
import app.mcorg.pipeline.idea.makesLine
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.pages.ratePerHourText
import app.mcorg.presentation.templated.utils.label
import io.ktor.http.encodeURLParameter
import kotlinx.html.*

/** The part of the designs page a search or a category swaps: the shelves, or the ranked results. */
fun FlowContent.designsResults(view: DesignLibraryView, filters: DesignFilters, signedIn: Boolean) {
    // A visitor has only the community's shelf, so it needs no heading (MCO-743 S2).
    if (!signedIn && view is DesignLibraryView.Shelves) return communityRows(view.community, filters)
    when (view) {
        is DesignLibraryView.Shelves -> {
            shelf(Shelf.YOURS, "Yours", view.yours, filters, emptyLine = when {
                filters.scope() != null -> "None of yours ${filters.scope()}."
                else -> "You have no designs. Drop a .litematic into a new one and Seam reads its material list."
            })
            if (view.worlds.isNotEmpty()) {
                shelf(Shelf.WORLDS, "Shared with your worlds", view.worlds, filters, emptyLine = "")
            }
            shelf(Shelf.COMMUNITY, "Shared with the community", view.community, filters, emptyLine = when {
                filters.scope() != null -> "None shared ${filters.scope()}."
                else -> "Nobody has shared a design yet."
            })
        }

        is DesignLibraryView.Search -> searchResults(view, filters)
    }
}

private fun FlowContent.shelf(
    shelf: Shelf,
    title: String,
    designs: List<DesignSummary>,
    filters: DesignFilters,
    emptyLine: String,
) {
    section("designs-shelf") {
        h2("designs-shelf__heading") {
            +title
            if (designs.isNotEmpty()) {
                +" "
                span("designs-shelf__count") { +designs.size.toString() }
            }
        }
        if (designs.isEmpty()) {
            p("designs-shelf__empty") { +emptyLine }
            return@section
        }
        val expanded = filters.expanded == shelf
        div("design-rows") {
            (if (expanded) designs else designs.take(SHELF_PREVIEW)).forEach { designRow(it, madeItem = null) }
        }
        if (!expanded && designs.size > SHELF_PREVIEW) {
            linkButton(ButtonVariant.GHOST, href = designsHref(filters.copy(expanded = shelf)), classes = "designs-shelf__more") {
                +"Show all ${designs.size}"
            }
        }
    }
}

private fun FlowContent.communityRows(designs: List<DesignSummary>, filters: DesignFilters) {
    if (designs.isEmpty()) {
        p("designs-shelf__empty") {
            +(filters.scope()?.let { "None shared $it." } ?: "Nobody has shared a design yet.")
        }
        return
    }
    div("design-rows") {
        designs.forEach { designRow(it, madeItem = null) }
    }
}

private fun FlowContent.searchResults(view: DesignLibraryView.Search, filters: DesignFilters) {
    div("designs-search__summary") {
        p("designs-search__count") { +searchSummary(view, filters.query.orEmpty()) }
        linkButton(ButtonVariant.GHOST, href = designsHref(filters.copy(query = null)), small = true) {
            +"Clear search"
        }
    }
    if (view.matches.isNotEmpty()) {
        div("design-rows") {
            view.matches.forEach { (design, made) -> designRow(design, made) }
        }
    }
}

/** "4 designs match. 3 make Slime Ball." The item is named only when every maker makes the same one. */
internal fun searchSummary(view: DesignLibraryView.Search, query: String): String {
    val n = view.matches.size
    if (n == 0) return "No designs match."
    val matched = if (n == 1) "1 design matches." else "$n designs match."
    if (view.makeCount == 0) return matched
    val verb = if (view.makeCount == 1) "makes" else "make"
    val what = view.itemName ?: "an item matching “$query”"
    return "$matched ${view.makeCount} $verb $what."
}

/**
 * A design on a shelf: a ruled row, not a boxed card (owner, 2026-12-04: a column of identical
 * cards is an AI tell). [madeItem] is the output a search found it by; it replaces the Makes line,
 * since it is what the reader asked about.
 */
private fun FlowContent.designRow(design: DesignSummary, madeItem: DesignOutput?) {
    // Null without an image, and for one that was reported (MCO-780): the plain row either way.
    val image = design.headpiece?.cardUrl()
    // With a headpiece the row is the board's image row (MCO-743 board 4): the thumbnail beside
    // the text. Without one it is the plain row, so the shelf keeps its rhythm either way.
    a(href = Link.Ideas.single(design.id), classes = if (image == null) "design-row" else "design-row design-row--image") {
        if (image == null) {
            designRowText(design, madeItem)
        } else {
            // Signed only for this row, after GetDesignSummariesStep kept to what this viewer may see.
            img(classes = "design-row__thumb") {
                src = image
                alt = ""
                attributes["width"] = "88"
                attributes["height"] = "88"
                attributes["loading"] = "lazy"
            }
            span("design-row__body") { designRowText(design, madeItem) }
        }
    }
}

private fun FlowOrPhrasingContent.designRowText(design: DesignSummary, madeItem: DesignOutput?) {
    span("design-row__head") {
        span("design-row__name") { +design.name }
        // Only the owner is ever shown an unshared private design (MCO-291), so this says which
        // of theirs nobody else can see. Muted text, not a badge (MCO-659 rule 2).
        // Review (MCO-311, R4) is said the same way: In review, Sent back.
        when {
            design.visibility == IdeaVisibility.PENDING_REVIEW -> span("design-row__vis") { +"In review" }
            design.sentBack -> span("design-row__vis") { +"Sent back" }
            design.visibility == IdeaVisibility.PRIVATE && design.sharedWith.isEmpty() -> span("design-row__vis") { +"Private" }
        }
    }
    // The worlds it is shared with (MCO-774): all of them for its owner, the reader's own for
    // anyone else. A line of its own, since world names have no length limit and beside the
    // name they squeeze it to a sliver on a phone.
    if (design.visibility != IdeaVisibility.PUBLIC && design.sharedWith.isNotEmpty()) {
        span("design-row__vis design-row__vis--worlds") { +"Shared with ${design.sharedWith.joinToString(", ")}" }
    }
    span("design-row__meta") {
        // A version range or a credit nobody has given yet is left out, not guessed (MCO-640).
        // Only block duping shows here; TNT duping is on the design's page (MCO-484, R1).
        +listOfNotNull(
            design.category.label(),
            design.versions?.short(),
            "dupes blocks".takeIf { design.dupesBlocks },
            design.author?.creditPhrase(),
        ).joinToString(" · ")
    }
    if (madeItem != null) {
        span("design-row__makes") { output(madeItem) }
    } else {
        design.makesLine()?.let { makes(it) }
    }
    // A sum, so a plain count (MCO-707 rule 3). A design with no base list says nothing.
    if (design.materialCount > 0) {
        span("design-row__size") {
            +"${formatPlainCount(design.materialCount.toLong())} ${if (design.materialCount == 1) "material" else "materials"}"
            +" · ${formatPlainCount(design.itemCount)} ${if (design.itemCount == 1L) "item" else "items"}"
        }
    }
}

private fun FlowOrPhrasingContent.makes(line: MakesLine) {
    span("design-row__makes") {
        span("design-row__makes-label") { +"Makes" }
        when (line) {
            is MakesLine.Items -> {
                span("design-row__outputs") {
                    line.shown.forEach { output(it) }
                    if (line.more > 0) span("design-row__more") { +"and ${line.more} more" }
                }
            }

            is MakesLine.Modes -> span("design-row__outputs") {
                // One run of text after the name: a tag between the name and its comma would let the
                // pretty-printer put a space before it ("logs , 37,600").
                val rest = listOfNotNull(rateRange(line.minRate, line.maxRate, line.item?.itemId), "in ${line.modeCount} modes")
                    .joinToString(", ", prefix = ", ")
                span("design-row__output") {
                    if (line.item != null) {
                        itemName(line.item.itemId, line.item.name) { +rest }
                    } else {
                        +"${line.noun}$rest"
                    }
                }
            }
        }
    }
}

private fun SPAN.output(output: DesignOutput) {
    span("design-row__output") {
        itemName(output.itemId, output.name)
        output.ratePerHour?.let { span("design-row__rate") { +outputRateText(output.itemId, it) } }
    }
}

private fun rateRange(min: Int?, max: Int?, itemId: String?): String? {
    val unit = if (itemId != null && Experience.isExperience(itemId)) "points / hour" else "/ hour"
    return when {
        min == null || max == null -> null
        min == max -> if (itemId != null) outputRateText(itemId, min) else ratePerHourText(min)
        else -> "${formatPlainCount(min.toLong())}–${formatPlainCount(max.toLong())} $unit"
    }
}

/** "785 / hour", or "12,000 points / hour" for experience (MCO-834): its figure is not a count of items. */
internal fun outputRateText(itemId: String, ratePerHour: Int): String =
    if (Experience.isExperience(itemId) && ratePerHour > 0) Experience.rateText(ratePerHour) else ratePerHourText(ratePerHour)

/**
 * "1.21+", "1.18–1.21.4": a row has room for the range, not the sentence the design page writes.
 * Every range, joined by commas, and no note (MCO-454): "1.21+, 1.13–1.20.6 with changes".
 */
internal fun DesignVersions.short(): String = when (this) {
    DesignVersions.All -> "any version"
    is DesignVersions.Some -> ranges.joinToString(", ") { if (it.withChanges) "${it.short()} with changes" else it.short() }
}

private fun VersionSpan.short(): String {
    val from = from
    val to = to
    return when {
        from != null && to != null -> "${from.short()}–${to.short()}"
        from != null -> "${from.short()}+"
        to != null -> "up to ${to.short()}"
        else -> "any version"
    }
}

/**
 * What the category and Duping filters narrow to, as the end of "None shared …": "in Farm", "without
 * block duping", "in Farm, without duping". Null when neither is set.
 */
internal fun DesignFilters.scope(): String? = listOfNotNull(
    category?.let { "in ${it.label()}" },
    when (duping) {
        DupingFilter.ANY -> null
        DupingFilter.NO_BLOCK_DUPING -> "without block duping"
        DupingFilter.NO_DUPING -> "without duping"
    },
).takeIf { it.isNotEmpty() }?.joinToString(", ")

/** The page's own address for [filters], for links that change one of them. */
internal fun designsHref(filters: DesignFilters): String {
    val params = buildList {
        filters.query?.let { add("query=${it.encodeURLParameter()}") }
        filters.category?.let { add("category=${it.name}") }
        filters.expanded?.let { add("shelf=${it.param}") }
        if (filters.unknownAuthorOnly) add("credit=unknown")
        if (filters.duping != DupingFilter.ANY) add("duping=${filters.duping.param}")
    }
    return if (params.isEmpty()) Link.Ideas.to else "${Link.Ideas.to}?${params.joinToString("&")}"
}
