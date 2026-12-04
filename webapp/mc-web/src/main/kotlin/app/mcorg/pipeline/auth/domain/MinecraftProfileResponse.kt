package app.mcorg.pipeline.auth.domain

import kotlinx.serialization.Serializable

@Serializable
data class MinecraftProfileResponse(
    val id: String,
    val name: String,
    // Tolerant on purpose (MCO-722): a profile with no skins, a null list or a skin without a URL
    // must still sign the player in. The head is a nicety, never a reason to fail a sign-in.
    val skins: List<MinecraftSkin>? = null,
) {
    /** The URL of the skin Minecraft marks ACTIVE, if there is one. */
    fun activeSkinUrl(): String? = skins.orEmpty()
        .firstOrNull { it.state.equals("ACTIVE", ignoreCase = true) && !it.url.isNullOrBlank() }
        ?.url
}

@Serializable
data class MinecraftSkin(
    val state: String? = null,
    val url: String? = null,
)
