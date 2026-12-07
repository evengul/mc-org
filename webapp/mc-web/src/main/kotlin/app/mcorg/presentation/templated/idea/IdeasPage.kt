package app.mcorg.presentation.templated.idea

import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.IdeaSearchFilters
import app.mcorg.pipeline.idea.PaginatedResult
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.*

fun ideasPage(
    user: TokenProfile,
    result: PaginatedResult<Idea>,
    filters: IdeaSearchFilters = IdeaSearchFilters()
): String = pageShell(
    pageTitle = "Designs",
    user = user,
) {
    appHeader(user = user, pageName = "Designs") {
        current("Designs")
    }
    main {
        container {
            // Open to everyone (MCO-291): creating a design is unprivileged and the result is
            // private, so the entry point must not be gated on the publishing role. "New" rather
            // than "Submit" — this no longer puts anything in front of the community.
            //
            // Sits above the layout grid, not inside it: as a grid child it landed in the second
            // row *under* the filter sidebar, which was tolerable when only creators saw it and is
            // not now that it is every user's way in.
            pageHeading(title = "Designs", titleInHeader = true) {
                linkButton(ButtonVariant.PRIMARY) {
                    href = "${Link.Ideas.to}/create"
                    +"New design"
                }
            }

            div("ideas-layout") {
                // Mobile: filter toggle button (hidden on desktop)
                ghostButton(classes = "ideas-filter-toggle") {
                    attributes["aria-controls"] = "ideas-filter-panel"
                    attributes["onclick"] =
                        "document.getElementById('ideas-filter-panel').classList.toggle('ideas-filter-panel--open'); document.getElementById('ideas-filter-backdrop').classList.toggle('ideas-filter-backdrop--open')"
                    +"Filters"
                }

                // Mobile: backdrop for filter overlay
                div("ideas-filter-backdrop") {
                    id = "ideas-filter-backdrop"
                    attributes["onclick"] =
                        "document.getElementById('ideas-filter-panel').classList.remove('ideas-filter-panel--open'); this.classList.remove('ideas-filter-backdrop--open')"
                }

                // Filter sidebar
                aside("ideas-filter-panel") {
                    id = "ideas-filter-panel"
                    // Mobile close button
                    div("ideas-filter-close") {
                        ghostButton(small = true) {
                            attributes["onclick"] =
                                "document.getElementById('ideas-filter-panel').classList.remove('ideas-filter-panel--open'); document.getElementById('ideas-filter-backdrop').classList.remove('ideas-filter-backdrop--open')"
                            +"Close"
                        }
                    }
                    ideaFilter(unknownAuthorOnly = filters.unknownAuthorOnly)
                }

                // Card grid + pagination wrapped in #ideas-list-container
                div {
                    id = "ideas-list-container"
                    ideasListContainerContent(result, filters)
                }
            }
        }
    }
}
