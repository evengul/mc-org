package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.DupingFilter
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.CategoryCount
import app.mcorg.pipeline.idea.DesignFilters
import app.mcorg.pipeline.idea.DesignLibraryView
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.utils.label
import kotlinx.html.*

/** The part htmx swaps when the search or the category changes, selected out of the page it fetches. */
const val DESIGNS_RESULTS_ID = "designs-results"

/**
 * The designs page (MCO-643, direction A of the MCO-613 round, redrawn in MCO-743): your shelf
 * above the community's, search by name or by what a design makes, and category buttons.
 *
 * Search and category are one GET form, so the URL carries both and reload and back keep them.
 * htmx swaps only the results and pushes the URL; without it the form still submits on Enter.
 */
fun ideasPage(
    user: TokenProfile?,
    view: DesignLibraryView,
    filters: DesignFilters,
    /** Where a visitor signs in and comes back here (MCO-691). */
    signInHref: String,
    /** Designs waiting for this reviewer (MCO-311, RV1); 0 for everyone else, and then nothing shows. */
    waitingForReview: Int = 0,
): String = pageShell(
    pageTitle = "Designs",
    user = user,
    // The one part of Seam worth finding before you have a world (MCO-669): what it lists is
    // shared, or the signed-in reader's own, which a crawler never is.
    indexable = true,
) {
    appHeader(user = user, pageName = "Designs", signInHref = signInHref) {
        current("Designs")
    }
    main {
        container {
            if (user == null) {
                // A visitor has no shelf of their own and nothing to create (MCO-743 S2); the
                // meta line counts what they can open.
                pageHeading(title = "Designs", meta = sharedCountText(view.total), titleInHeader = true)
            } else {
                // Open to everyone (MCO-291): creating a design is unprivileged and the result is
                // private, so the entry point is not gated on the publishing role. Primary, as the
                // roadmap's "+ New project": it is the page's one action, and the only lapis on it.
                pageHeading(title = "Designs", titleInHeader = true) {
                    linkButton(ButtonVariant.PRIMARY, href = "${Link.Ideas.to}/create") {
                        +"+ New design"
                    }
                }
            }

            if (waitingForReview > 0) reviewCue(waitingForReview)

            div("designs") {
                // One design or none is nothing to search; frames 1 and 2 draw no toolbar. A URL
                // that already filters keeps it, so the way back out is on the page.
                if (view.total > 1 || filters.query != null || filters.category != null || filters.duping != DupingFilter.ANY) {
                    designsToolbar(view, filters)
                }
                div("designs-results") {
                    id = DESIGNS_RESULTS_ID
                    designsResults(view, filters, signedIn = user != null)
                }
            }
        }
    }
}

/** RV1: one plain line, only while something waits, and only a reviewer ever gets a count. */
private fun FlowContent.reviewCue(waiting: Int) {
    div("designs-review-cue") {
        span { +"${designCount(waiting)} ${if (waiting == 1) "is" else "are"} waiting for review." }
        a(href = REVIEW_QUEUE_PATH, classes = "designs-review-cue__link") {
            +if (waiting == 1) "Review it" else "Review them"
        }
    }
}

private fun sharedCountText(count: Int) = if (count == 1) "1 shared design" else "$count shared designs"

private fun FlowContent.designsToolbar(view: DesignLibraryView, filters: DesignFilters) {
    form(action = Link.Ideas.to, method = FormMethod.get, classes = "designs-toolbar") {
        id = "designs-filter"
        hxGet(Link.Ideas.to)
        hxTarget("#$DESIGNS_RESULTS_ID")
        hxSwap("outerHTML")
        // The server answers with the whole page and htmx takes the results out of it, so the
        // address it pushes is the page's own and nothing reads htmx's request headers (whose
        // format htmx 4 changed: HX-Target became "div#id").
        attributes["hx-select"] = "#$DESIGNS_RESULTS_ID"
        attributes["hx-push-url"] = "true"
        // `search` is the clear button inside a search field; it fires no `input` in every browser.
        hxTrigger("input changed delay:300ms from:#designs-query, search from:#designs-query, change from:.designs-category__input, change from:.designs-duping__input, submit")

        if (filters.unknownAuthorOnly) {
            // `?credit=unknown` has no control of its own (MCO-453); carried so searching inside it keeps it.
            input(type = InputType.hidden, name = "credit") { value = "unknown" }
        }

        label("designs-toolbar__search") {
            htmlFor = "designs-query"
            span("form-label") { +"Search" }
            input(type = InputType.search, name = "query", classes = "form-control") {
                id = "designs-query"
                placeholder = "A name, or an item it makes"
                attributes["autocomplete"] = "off"
                filters.query?.let { value = it }
            }
        }

        // Radios drawn as buttons: the group keeps its own state between swaps, and the URL gets
        // `category=` like any other field. The counts are the whole library's, so they never
        // change under a search and need no swap.
        fieldSet("designs-category") {
            legend("visually-hidden") { +"Category" }
            categoryOption(value = "", text = "All", count = view.total, checked = filters.category == null)
            // A link can name a category no design has any more; it still gets its pressed button,
            // at 0, so the page shows what it is filtered by and All is one click away.
            val shown = view.categories + listOfNotNull(
                filters.category?.takeIf { selected -> view.categories.none { it.category == selected } }
                    ?.let { CategoryCount(it, 0) }
            )
            shown.forEach { (category, count) ->
                categoryOption(category.name, category.label(), count, filters.category == category)
            }
        }

        // MCO-484, D3: under Category, drawn the same way and counted over the whole library too,
        // with a label of its own: "No duping" alone does not say what it filters.
        fieldSet("designs-duping") {
            legend("form-label designs-duping__legend") { +"Duping" }
            div("designs-category") {
                view.duping.forEach { (filter, count) ->
                    label("designs-category__option") {
                        input(type = InputType.radio, name = "duping", classes = "designs-duping__input visually-hidden") {
                            value = filter.param
                            checked = filters.duping == filter
                        }
                        +"${filter.label} "
                        span("designs-category__count") { +count.toString() }
                    }
                }
            }
        }
    }
}

private fun FIELDSET.categoryOption(value: String, text: String, count: Int, checked: Boolean) {
    label("designs-category__option") {
        input(type = InputType.radio, name = "category", classes = "designs-category__input visually-hidden") {
            this.value = value
            this.checked = checked
        }
        +"$text "
        span("designs-category__count") { +count.toString() }
    }
}
