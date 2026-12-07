package app.mcorg.presentation.templated.idea

import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.idea.IdeaSearchFilters
import app.mcorg.pipeline.idea.PaginatedResult
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.emptyState
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.utils.label
import app.mcorg.presentation.templated.utils.toPrettyEnumName
import java.util.Locale
import kotlinx.html.*
import kotlin.math.min
import java.net.URLEncoder

fun FlowContent.ideasListContainerContent(result: PaginatedResult<Idea>, filters: IdeaSearchFilters) {
    if (result.items.isEmpty()) {
        emptyState(heading = "No designs match your filters")
    } else {
        div("ideas-card-grid") {
            result.items.forEach { idea ->
                ideaCard(idea)
            }
        }
    }
    ideaPaginationControls(result, filters)
}

fun FlowContent.ideaCard(idea: Idea) {
    a(classes = "idea-card") {
        href = Link.Ideas.single(idea.id)
        div("idea-card__header") {
            h2("idea-card__name") { +idea.name }
            // The hub mixes the viewer's own private designs in with public ones, so say which
            // is which (MCO-291). Only the owner is ever shown a private card.
            if (idea.visibility == IdeaVisibility.PRIVATE) {
                span("badge badge--status") { +"Private" }
            }
            span("badge") { +idea.category.label() }
        }
        p("idea-card__meta") {
            // A credit nobody has given yet is left out, not guessed (MCO-640).
            +listOfNotNull(idea.author?.creditAtLineStart(), idea.createdAt.formatAsRelative()).joinToString(" · ")
        }
        p("idea-card__description") {
            val maxLen = 150
            if (idea.description.length > maxLen) {
                +"${idea.description.take(maxLen)}…"
            } else {
                +idea.description
            }
        }
        div("idea-card__footer") {
            div("idea-card__badges") {
                idea.difficulty?.let { span("badge") { +it.toPrettyEnumName() } }
                idea.worksInVersionRange?.let { span("badge") { +it.toString() } }
            }
            div("idea-card__stats") {
                span("idea-card__stat") { +"♥ ${idea.favouritesCount}" }
                span("idea-card__stat") {
                    val avg = "%.1f".format(Locale.ROOT, idea.rating.average)
                    val stars = "★".repeat(min(idea.rating.average.toInt().coerceAtLeast(0), 5))
                    +"$avg $stars (${idea.rating.total})"
                }
            }
        }
    }
}

fun FlowContent.ideaPaginationControls(result: PaginatedResult<Idea>, filters: IdeaSearchFilters) {
    if (result.totalPages <= 1) return

    nav("ideas-pagination") {
        attributes["aria-label"] = "Pagination"

        if (result.hasPreviousPage) {
            val prevPage = result.page - 1
            linkButton(ButtonVariant.GHOST, small = true) {
                href = "/designs/search?${filtersToQueryString(filters, prevPage)}"
                hxGet("/designs/search?page=$prevPage${creditSuffix(filters)}")
                hxTarget("#ideas-list-container")
                hxSwap("outerHTML")
                hxInclude("#idea-filter-form")
                +"← Previous"
            }
        }

        for (pageNum in 1..result.totalPages) {
            if (pageNum == result.page) {
                span("ideas-pagination__page ideas-pagination__page--current") { +"$pageNum" }
            } else {
                a(classes = "ideas-pagination__page") {
                    href = "/designs/search?${filtersToQueryString(filters, pageNum)}"
                    hxGet("/designs/search?page=$pageNum${creditSuffix(filters)}")
                    hxTarget("#ideas-list-container")
                    hxSwap("outerHTML")
                    hxInclude("#idea-filter-form")
                    +"$pageNum"
                }
            }
        }

        if (result.hasNextPage) {
            val nextPage = result.page + 1
            linkButton(ButtonVariant.GHOST, small = true) {
                href = "/designs/search?${filtersToQueryString(filters, nextPage)}"
                hxGet("/designs/search?page=$nextPage${creditSuffix(filters)}")
                hxTarget("#ideas-list-container")
                hxSwap("outerHTML")
                hxInclude("#idea-filter-form")
                +"Next →"
            }
        }
    }
}

/** `credit` has no control in the filter form, so the htmx page links carry it themselves. */
private fun creditSuffix(filters: IdeaSearchFilters): String =
    if (filters.unknownAuthorOnly) "&credit=unknown" else ""

private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

fun filtersToQueryString(filters: IdeaSearchFilters, page: Int): String {
    val params = mutableListOf<String>()
    filters.query?.let { params.add("query=${encode(it)}") }
    filters.category?.let { params.add("category=${it.name}") }
    filters.difficulties.forEach { params.add("difficulty[]=${it.name}") }
    filters.minRating?.let { params.add("minRating=$it") }
    filters.minecraftVersion?.let { params.add("minecraftVersion=${encode(it)}") }
    if (filters.unknownAuthorOnly) params.add("credit=unknown")
    params.add("page=$page")
    return params.joinToString("&")
}
