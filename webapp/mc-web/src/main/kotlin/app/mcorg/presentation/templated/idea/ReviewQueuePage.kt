package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.review.QueuedDesign
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.utils.label
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Where the queue lives (RV2). Under /designs, as a reviewer reaches it from Designs. */
const val REVIEW_QUEUE_PATH = "/designs/review"

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/**
 * Waiting for review (MCO-311, boards RV2 and the 1440 one): every design waiting except the
 * reviewer's own, oldest first, as the Designs shelf's ruled rows. A row opens the design's page,
 * where the reviewer decides, with the materials and what it makes in front of them.
 */
fun reviewQueuePage(user: TokenProfile, queue: List<QueuedDesign>): String = pageShell(
    pageTitle = "Waiting for review",
    user = user,
) {
    appHeader(user = user, back = HeaderBack(Link.Ideas.to, "Designs"), pageName = "Waiting for review") {
        link("Designs", Link.Ideas.to).current("Waiting for review")
    }
    main {
        container {
            pageHeading(
                title = "Waiting for review",
                meta = if (queue.isEmpty()) null else "${designCount(queue.size)}, oldest first",
                titleInHeader = true,
            )
            if (queue.isEmpty()) {
                p("review-queue__empty") { +"Nothing is waiting for review." }
            } else {
                div("design-rows review-queue") {
                    queue.forEach { queuedRow(it) }
                }
            }
        }
    }
}

internal fun designCount(n: Int) = if (n == 1) "1 design" else "$n designs"

private fun FlowContent.queuedRow(design: QueuedDesign) {
    a(href = Link.Ideas.single(design.id), classes = "design-row") {
        span("design-row__body") {
            span("design-row__head") {
                span("design-row__name") { +design.name }
            }
            span("design-row__meta") {
                +listOfNotNull(
                    design.category.label(),
                    design.versions?.short(),
                    design.author?.creditPhrase(),
                ).joinToString(" · ")
            }
            span("design-row__size") {
                +"Submitted ${design.submittedAt.format(DATE)}"
                when (design.timesSentBack) {
                    0 -> {}
                    1 -> +", sent back once"
                    else -> +", sent back ${design.timesSentBack} times"
                }
            }
            if (design.materialCount > 0) {
                span("design-row__size") {
                    +"${formatPlainCount(design.materialCount.toLong())} ${if (design.materialCount == 1) "material" else "materials"}"
                    +" · ${formatPlainCount(design.itemCount)} ${if (design.itemCount == 1L) "item" else "items"}"
                }
            }
        }
    }
}
