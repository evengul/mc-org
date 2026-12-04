package app.mcorg.domain.model.user

import java.time.ZonedDateTime

sealed interface User {
    val id: Int
}

data class WorldMember(
    override val id: Int,
    val worldId: Int,
    val displayName: String,
    val worldRole: Role,
    val createdAt: ZonedDateTime,
    val updatedAt: ZonedDateTime
) : User

// No email field: the app never collected one. `users.email` held a synthetic
// "<uuid>@minecraft.temp" placeholder for every account, which leaked into the admin page and into
// event actor names. Dropped in V2_53_0 rather than backfilled — nothing needs an email, and
// collecting one we do not use would turn a pseudonymous dataset into personal data (MCO-339).
data class Profile(
    override val id: Int,
) : User {
    val discordConnection: Boolean
        get() = false
    val microsoftConnection: Boolean
        get() = true
    val avatarUrl: String?
        get() = null
}

data class TokenProfile(
    override val id: Int,
    val uuid: String,
    val minecraftUsername: String,
    val displayName: String,
    val roles: List<String>,
    val activeWorldId: Int? = null,
) : User {
    val isSuperAdmin: Boolean
        get() = roles.contains("superadmin")
    val isModerator: Boolean
        get() = isSuperAdmin || roles.contains("moderator")
    val isIdeaCreator: Boolean
        get() = isSuperAdmin || roles.contains("idea_creator")
    val isBanned: Boolean
        get() = roles.contains("banned")
    val isDemoUser: Boolean
        get() = roles.contains("demo_user")
}

data class MinecraftProfile(
    val uuid: String,
    val username: String,
    val isDemoUser: Boolean = false,
    /** The URL of the player's active skin, from their own Minecraft profile at sign-in (MCO-722). */
    val skinUrl: String? = null,
)
