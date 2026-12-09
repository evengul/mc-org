package app.mcorg.presentation.plugins

import app.mcorg.presentation.utils.getUser
import io.ktor.server.application.createRouteScopedPlugin

/**
 * Gates publishing an idea to the public hub (MCO-291).
 *
 * This used to gate *creating* an idea, which meant nobody could record a personal design without
 * a role only a database INSERT could grant — and the bank stayed empty. Creation is now open to
 * everyone; the curated step is putting a design in front of the community.
 *
 * The role is `idea_reviewer` (MCO-311, V2_114_0 renamed it from `idea_creator`): a reviewer
 * approves other authors' designs, and shares their own without asking anyone.
 */
val IdeaPublisherPlugin = createRouteScopedPlugin("IdeaPublisherPlugin") {
    onUnansweredCall {
        if (!it.getUser().isIdeaReviewer) {
            it.forbid("You don't have permission to share designs with the community.")
        }
    }
}


/**
 * Gates the review queue and a reviewer's two answers (MCO-311). The same role as
 * [IdeaPublisherPlugin], under the name of what it lets you do here.
 */
val IdeaReviewerPlugin = createRouteScopedPlugin("IdeaReviewerPlugin") {
    onUnansweredCall {
        if (!it.getUser().isIdeaReviewer) {
            it.forbid("Only reviewers decide on designs waiting for review.")
        }
    }
}
