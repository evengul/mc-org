package app.mcorg.data.minecraft.failure

import app.mcorg.domain.model.minecraft.MinecraftVersion
import kotlinx.serialization.json.JsonElement
import java.nio.file.Path

sealed interface ExtractionFailure {
    object ServerListNotFound : ExtractionFailure

    data class ServerExtractionFailed(val version: MinecraftVersion) : ExtractionFailure
    data class NoServerFilesFound(val version: MinecraftVersion) : ExtractionFailure

    object ServerFileDeletionFailed : ExtractionFailure

    data class BasePathNotFound(val basePath: Path, val version: MinecraftVersion) : ExtractionFailure
    data class FilePathExtractionFailed(val basePath: Path, val version: MinecraftVersion) : ExtractionFailure

    data class Multiple(val failures: List<ExtractionFailure>) : ExtractionFailure

    sealed interface JsonFailure : ExtractionFailure {
        data class NotAnObject(val json: JsonElement, val filename: String) : JsonFailure
        data class NotAnArray(val json: JsonElement, val filename: String) : JsonFailure
        data class NotAPrimitive(val json: JsonElement, val filename: String) : JsonFailure

        data class KeyNotFound(val json: JsonElement, val key: String, val filename: String) : JsonFailure

        data class UnknownValue(val value: String, val key: String, val json: JsonElement, val filename: String) : JsonFailure
        data class UnsupportedType(val type: String, val key: String, val json: JsonElement, val filename: String) : JsonFailure

        data class ParseError(val input: String, val filename: String) : JsonFailure
    }

    data class FileReadFailure(val filename: String) : JsonFailure

    /** Loot tables that reference each other in a loop. [chain] starts and ends with the same table. */
    data class LootTableCycle(val chain: List<String>, val filename: String) : ExtractionFailure

    data class ItemExtractionFailed(val version: MinecraftVersion) : ExtractionFailure

    data class MissingFile(val filename: String, val version: MinecraftVersion) : ExtractionFailure
    data class MissingContent(val filename: String) : ExtractionFailure

    /** Files in a folder a parser reads by name, that no one has decided to read or to ignore. */
    data class UnexpectedFiles(val directory: String, val names: List<String>, val version: MinecraftVersion) : ExtractionFailure

    data class FileExtractionFailed(val version: MinecraftVersion, val message: String) : ExtractionFailure

    /** Mojang's data generator did not finish, or finished without writing its reports. */
    data class DataGeneratorFailed(val version: MinecraftVersion, val message: String) : ExtractionFailure

    /** Registry items with no stack size. Never defaulted to 64: an unknown stack size is a fault. */
    data class MissingStackSize(val version: MinecraftVersion, val itemIds: List<String>) : ExtractionFailure

    /** Lang names a potion effect or enchantment that [app.mcorg.data.minecraft.extract.ItemVariantRegistry] does not know (MCO-444). */
    data class UnknownItemVariants(val version: MinecraftVersion, val names: List<String>) : ExtractionFailure

    /** The lang-derived potion list disagrees with the data generator's potion registry (MCO-444). */
    data class PotionRegistryMismatch(val version: MinecraftVersion, val missing: List<String>, val extra: List<String>) : ExtractionFailure

    /** Brewing recipes (26.3+) naming potion variants the version's catalog does not have (MCO-568). */
    data class UnknownBrewingVariants(val version: MinecraftVersion, val variantIds: List<String>) : ExtractionFailure
}
