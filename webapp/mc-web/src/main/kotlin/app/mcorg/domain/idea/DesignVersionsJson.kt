package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `ideas.minecraft_version_range` in and out (MCO-454).
 *
 * Rows written before MCO-454 hold a bare [MinecraftVersionRange], discriminated by its class's
 * full name (`"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded"`).
 * Those are read as the one as-published range they always meant, and are never rewritten in bulk:
 * a design is stored in the new shape the next time it is saved.
 */
object DesignVersionsJson {
    private val json = Json { ignoreUnknownKeys = true }

    private const val LEGACY_PREFIX = "app.mcorg.domain.model.minecraft.MinecraftVersionRange."

    fun encode(versions: DesignVersions): String = json.encodeToString(DesignVersions.serializer(), versions)

    fun decode(text: String): DesignVersions {
        val element = json.parseToJsonElement(text)
        val type = (element as? JsonObject)?.get("type")?.jsonPrimitive?.content
        return if (type != null && type.startsWith(LEGACY_PREFIX)) {
            DesignVersions.fromRange(json.decodeFromJsonElement(MinecraftVersionRange.serializer(), element.jsonObject))
        } else {
            json.decodeFromJsonElement(DesignVersions.serializer(), element)
        }
    }

    /** Null for a design whose versions are not chosen, or for a value that will not read. */
    fun decodeOrNull(text: String?): DesignVersions? = text?.let { runCatching { decode(it) }.getOrNull() }
}
