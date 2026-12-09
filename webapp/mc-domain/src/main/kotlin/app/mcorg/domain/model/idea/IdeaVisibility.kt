package app.mcorg.domain.model.idea

/**
 * How widely an idea is visible (MCO-291).
 *
 * A scope ladder, deliberately narrow:
 *
 * - **No DRAFT.** Drafts live in their own table with their own shape — partial, unvalidated,
 *   stage-tracked. An [Idea] is complete by construction. That boundary is about shape, not visibility.
 * - **No WORLD.** "Visible to a world" is a *target*, not a scope: it has to name which world, and an
 *   idea shared with two worlds cannot be one enum value. Sharing is the `idea_shares` relation
 *   (MCO-774, V2_97_0): a [PRIVATE] idea with a share row is readable by that world's members, and
 *   by nobody else. Whether a viewer is reached by a share is the database function
 *   `idea_shared_with`; `IdeaAccess.kt` in mc-web combines it with this value.
 *
 * The natural next rung is UNLISTED (reachable by link, absent from the hub) — it needs no target,
 * so it does fit this ladder. MCO-774 chose the world share over it: anyone holding the link can
 * read an unlisted design, and a forwarded link cannot be taken back, which matters once the
 * schematic itself is hosted (MCO-455). Left unadded until something needs it.
 */
enum class IdeaVisibility {
    /**
     * A personal design. Visible to its creator, and to the members of any world it is shared with
     * (`idea_shares`). The default for everything newly published.
     */
    PRIVATE,

    /**
     * Submitted for review by an author without the reviewer role (MCO-311). Reaches everyone
     * [PRIVATE] reaches, and every reviewer. Not on the hub. A reviewer approves it to [PUBLIC] or
     * sends it back to [PRIVATE] with a reason; its author can withdraw it to [PRIVATE].
     */
    PENDING_REVIEW,

    /** On the community hub, visible to everyone. Reaching this state is the privileged step. */
    PUBLIC,
}
