package app.mcorg.domain.model.admin

import java.time.ZonedDateTime

/**
 * A user as the admin page lists them. [roles] are the global roles in force, the same predicate
 * sign-in and every role check read (`GetGlobalRolesStep`); [banned] is any `banned` row, as the
 * ban check reads it.
 */
data class ManagedUser(
    val id: Int,
    val displayName: String,
    val minecraftUsername: String,
    val roles: Set<String>,
    val banned: Boolean,
    val joinedAt: ZonedDateTime,
    val lastSeen: ZonedDateTime? = null,
) {
    val isSuperAdmin: Boolean get() = "superadmin" in roles
    val isIdeaReviewer: Boolean get() = "idea_reviewer" in roles

    /** The one word the Status column shows: the strongest of what applies. */
    val status: ManagedUserStatus
        get() = when {
            banned -> ManagedUserStatus.BANNED
            isSuperAdmin -> ManagedUserStatus.SUPERADMIN
            isIdeaReviewer -> ManagedUserStatus.REVIEWER
            else -> ManagedUserStatus.MEMBER
        }
}

enum class ManagedUserStatus { BANNED, SUPERADMIN, REVIEWER, MEMBER }
