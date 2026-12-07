package app.mcorg.domain.idea

import app.mcorg.domain.model.minecraft.MinecraftVersionRange

/**
 * A range as the `versionRangeType` / `versionFrom` / `versionTo` parameters the item search and
 * the category fields read (`ValidateIdeaMinecraftVersionStep`).
 *
 * The one encoder, and exhaustive: a fourth range shape fails to compile here rather than being
 * sent as "unbounded" and widening every search to all versions (MCO-454).
 */
data class VersionRangeParams(val type: String, val from: String, val to: String)

fun MinecraftVersionRange.toParams(): VersionRangeParams = when (this) {
    MinecraftVersionRange.Unbounded -> VersionRangeParams("unbounded", "", "")
    is MinecraftVersionRange.LowerBounded -> VersionRangeParams("lowerBounded", from.toString(), "")
    is MinecraftVersionRange.UpperBounded -> VersionRangeParams("upperBounded", "", to.toString())
    is MinecraftVersionRange.Bounded -> VersionRangeParams("bounded", from.toString(), to.toString())
}
