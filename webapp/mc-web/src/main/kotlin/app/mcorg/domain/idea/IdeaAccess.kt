package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.project.ImportedIdea
import app.mcorg.domain.model.user.TokenProfile

/**
 * Reads `ideas.visibility`. A value this build does not know (a rung added by a migration ahead of
 * the code, or left behind by a rollback) reads as [IdeaVisibility.PRIVATE], so it fails closed:
 * the idea stays visible to its creator and to superadmins, and to no one else.
 */
fun ideaVisibilityOf(stored: String): IdeaVisibility =
    IdeaVisibility.entries.firstOrNull { it.name == stored } ?: IdeaVisibility.PRIVATE

/**
 * The visibility half of what the idea route checks: IdeaVisibilityPlugin applies this, after
 * IdeaParamPlugin has refused an inactive idea. Listings filter on the same rule in SQL
 * (GetIdeaProducersStep, GetDesignSummariesStep), without the superadmin bypass.
 *
 * [sharedWithViewer] is the world-share half (MCO-774): whether the idea is shared with a world the
 * viewer is a member of. It is always read from the database function `idea_shared_with` (V2_97_0),
 * the one statement of that join, so the plugin, the listings and the project page cannot disagree
 * on who a share reaches. It has no default: a caller that forgets it would otherwise fail open or
 * closed by accident.
 *
 * [IdeaVisibility.PENDING_REVIEW] reaches what [IdeaVisibility.PRIVATE] does, and every reviewer.
 *
 * No [viewer] is someone not signed in (MCO-691): shared with everyone only, never more. A world
 * share reaches members, and a signed-out visitor is a member of nothing, whatever the flag says.
 */
fun IdeaVisibility.isVisibleTo(viewer: TokenProfile?, createdBy: Int, sharedWithViewer: Boolean): Boolean =
    this == IdeaVisibility.PUBLIC ||
        (viewer != null && (createdBy == viewer.id || viewer.isSuperAdmin || sharedWithViewer)) ||
        // A design waiting for review is opened by whoever decides on it (MCO-311).
        (this == IdeaVisibility.PENDING_REVIEW && viewer != null && viewer.isIdeaReviewer)

/**
 * Whether the idea route would open this idea for [viewer]: both checks, so a link drawn on it is
 * never a 404. Drawn on a project's page, which only the project's world's members reach, so a share
 * with that world is a share with the viewer.
 */
fun ImportedIdea.canBeOpenedBy(viewer: TokenProfile?): Boolean =
    isActive && visibility.isVisibleTo(viewer, createdBy, sharedWithViewer = sharedWithWorld)
