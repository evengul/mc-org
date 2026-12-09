package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.idea.forItemLookup
import app.mcorg.domain.idea.toParams
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.schema.CategoryField
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.idea.schema.IdeaCategorySchemas
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.validators.parseCredit
import io.ktor.http.Parameters
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Parses the whole design form into [DesignFormData] (MCO-640).
 *
 * The fields come in groups — basic info, credit, versions, materials, productions, category data —
 * each built as a JSON object and merged, because the form model is the JSON shape drafts were
 * stored in and the nested values (author, version range, category data) are polymorphic
 * serializables. A group whose question is unanswered leaves its key out, so the value stays null.
 *
 * [selfName] is who "I did" credits: the signed-in player's Minecraft name.
 */
fun parseDesignForm(
    params: Parameters,
    selfName: String = "",
    /**
     * Keeps a way with nothing in it yet, which a save drops. For re-rendering the form as posted
     * (MCO-804): a way added a moment ago and not yet filled is still on the page.
     */
    keepEmptyWays: Boolean = false,
): DesignFormData {
    val merged = FormGroup.entries
        .map { it.build(params, selfName, keepEmptyWays) }
        .fold(mutableMapOf<String, JsonElement>()) { acc, obj -> acc.apply { putAll(obj) } }
    return formJson.decodeFromJsonElement(DesignFormData.serializer(), JsonObject(merged))
}

private val formJson = Json { ignoreUnknownKeys = true; isLenient = true }

private enum class FormGroup { BASIC_INFO, CREDIT, CREDITS, VERSIONS, MATERIALS, PRODUCTIONS, CATEGORY;
    fun build(params: Parameters, selfName: String, keepEmptyWays: Boolean): JsonObject = buildGroup(this, params, selfName, keepEmptyWays)
}

private fun buildGroup(group: FormGroup, params: Parameters, selfName: String, keepEmptyWays: Boolean): JsonObject {
    return when (group) {
        FormGroup.BASIC_INFO -> buildJsonObject {
            // Trimmed as ValidateIdeaNameStep measures it, so what is stored is what was checked.
            params["name"]?.let { put("name", it.trim()) }
            params["description"]?.let { put("description", it.trim()) }
            // Blank is "no difficulty" (MCO-447), not a value to decode.
            params["difficulty"]?.takeIf { it.isNotBlank() }?.let { put("difficulty", it) }
            // Checkboxes: an unticked one is not posted, and unticked is "it doesn't dupe" (MCO-484).
            put("dupesTnt", params["dupesTnt"] != null)
            put("dupesBlocks", params["dupesBlocks"] != null)
        }

        // An unanswered "Who made it" leaves the key out, so the design keeps no credit rather than
        // one guessed for it (MCO-453).
        FormGroup.CREDIT -> buildJsonObject {
            parseCredit(params, selfName)?.let { put("author", Json.encodeToJsonElement(Author.serializer(), it)) }
        }

        // Who did which part (MCO-837). No rows leaves the key out, so a design without credits reads as before.
        FormGroup.CREDITS -> parseDesignCredits(params).takeIf { it.isNotEmpty() }
            ?.let { buildJsonObject { put("credits", Json.encodeToJsonElement(ListSerializer(DesignCredit.serializer()), it)) } }
            ?: JsonObject(emptyMap())

        // Works in (MCO-454, board VA): "all", or "some" with one row per range. Neither pressed is
        // no answer, and it stays null rather than becoming "All versions": a range the author
        // chose is one of the things sharing needs (MCO-640).
        FormGroup.VERSIONS -> parseDesignVersions(params)
            ?.let { buildJsonObject { put("versions", Json.encodeToJsonElement(DesignVersions.serializer(), it)) } }
            ?: JsonObject(emptyMap())

        FormGroup.MATERIALS -> buildJsonObject {
            val items = params.names()
                .filter { it.startsWith("itemRequirements[") }
                .associate { key ->
                    val itemId = key.removePrefix("itemRequirements[").removeSuffix("]")
                    itemId to (params[key]?.toIntOrNull() ?: 0)
                }
            if (items.isNotEmpty()) {
                putJsonObject("itemRequirements") {
                    items.forEach { (k, v) -> put(k, v) }
                }
            }
        }

        // productionMode[i][name] names a mode; productionRate[i][<item id>] is one of its rates.
        // The index groups them and is positional only — it is the order the author added them in,
        // and it is re-assigned on every save, so nothing may reference it.
        FormGroup.PRODUCTIONS -> buildJsonObject {
            val ratesByMode = parseModeRates(params, "productionRate[")
            // productionUse[i][<item id>] is what mode i eats per hour (MCO-452): the same shape and
            // the same blank-is-unmeasured rule as a rate.
            val usesByMode = parseModeRates(params, "productionUse[")
            val names = params.names()
                .filter { it.startsWith("productionMode[") && it.endsWith("][name]") }
                .associate { key ->
                    key.removePrefix("productionMode[").removeSuffix("][name]") to (params[key] ?: "")
                }
            // modeRequirements[i][<item id>] is one line of a *build-time* variant's own material
            // list, parsed from that variant's own .litematic upload (MCO-463). Same index space as
            // the rates above — one mode block owns both.
            val requirementsByMode = params.names()
                .filter { it.startsWith("modeRequirements[") }
                .mapNotNull { key ->
                    val body = key.removePrefix("modeRequirements[")
                    val index = body.substringBefore("]", missingDelimiterValue = "")
                    val itemId = body.substringAfter("][", missingDelimiterValue = "").removeSuffix("]")
                    val quantity = params[key]?.trim()?.toIntOrNull()
                    // Unlike a rate, a blank or malformed *quantity* carries no reading: "some
                    // cobblestone" is not a material list. Drop the row rather than storing a zero.
                    if (index.isBlank() || itemId.isBlank() || quantity == null || quantity <= 0) null
                    else Triple(index, itemId, quantity)
                }
                .groupBy({ it.first }, { it.second to it.third })

            val kinds = params.names()
                .filter { it.startsWith("productionMode[") && it.endsWith("][kind]") }
                .associate { key ->
                    key.removePrefix("productionMode[").removeSuffix("][kind]") to
                        IdeaModeKind.fromOrDefault(params[key])
                }

            // A mode with no rates says nothing about the farm, so it does not survive the form —
            // unless it is a build-time variant carrying a material list, which says what building
            // it costs even when nobody timed what it makes (MCO-463), or says what it uses (MCO-452).
            // productionMode[i][position] is the order the author left the ways in (MCO-803). Move
            // up rewrites it rather than the index, which ties a way's fields, search and upload
            // together. The saved order is this list's, and an import starts on its first way to
            // build it. A form without positions keeps the index order.
            val positions = params.names()
                .filter { it.startsWith("productionMode[") && it.endsWith("][position]") }
                .mapNotNull { key ->
                    val position = params[key]?.trim()?.toIntOrNull() ?: return@mapNotNull null
                    key.removePrefix("productionMode[").removeSuffix("][position]") to position
                }
                .toMap()
            val modes = (ratesByMode.keys + requirementsByMode.keys + usesByMode.keys + (if (keepEmptyWays) kinds.keys else emptySet()))
                .sortedWith(
                    compareBy<String> { positions[it] ?: Int.MAX_VALUE }
                        .thenBy { it.toIntOrNull() ?: Int.MAX_VALUE }
                )
            // Written even when empty (MCO-418). Saving replaces the design's modes wholesale, and an
            // author correcting a rate they got wrong has to be able to remove the last one.
            putJsonArray("productionModes") {
                modes.forEach { index ->
                    val kind = kinds[index] ?: IdeaModeKind.Default
                    addJsonObject {
                        put("name", names[index] ?: "")
                        put("kind", kind.name)
                        put("formIndex", index)
                        putJsonObject("rates") {
                            ratesByMode[index].orEmpty().forEach { (itemId, rate) ->
                                if (rate == null) put(itemId, JsonNull) else put(itemId, rate)
                            }
                        }
                        val uses = usesByMode[index].orEmpty()
                        if (uses.isNotEmpty()) {
                            putJsonObject("uses") {
                                uses.forEach { (itemId, rate) ->
                                    if (rate == null) put(itemId, JsonNull) else put(itemId, rate)
                                }
                            }
                        }
                        // Only a build-time mode owns a list. Dropping a runtime mode's stray rows
                        // here as well as at the write path keeps the form honest: a mode switched
                        // from build-time back to runtime should not keep materials it no longer
                        // claims, and reloading the form would otherwise show them again.
                        val requirements = requirementsByMode[index].orEmpty()
                        if (kind == IdeaModeKind.BUILD_TIME && requirements.isNotEmpty()) {
                            putJsonObject("requirements") {
                                requirements.forEach { (itemId, quantity) -> put(itemId, quantity) }
                            }
                        }
                    }
                }
            }
        }

        FormGroup.CATEGORY -> {
            val categoryStr = params["category"]
            val category = categoryStr?.let { runCatching { IdeaCategory.valueOf(it) }.getOrNull() }
            val schema = category?.let { IdeaCategorySchemas.getSchema(it) }
            buildJsonObject {
                // Only a category that exists: an unknown one is ValidateDesignFormStep's to refuse.
                category?.let { put("category", it.name) }
                if (schema != null) {
                    val categoryData = buildCategoryData(schema.fields, params)
                    if (categoryData.isNotEmpty()) {
                        put("categoryData", Json.encodeToJsonElement(
                            MapSerializer(String.serializer(), CategoryValue.serializer()),
                            categoryData
                        ))
                    }
                }
            }
        }
    }
}

/**
 * `<prefix>i][<item id>]` rows, grouped by mode index: item id to items per hour.
 *
 * Blank is "produces this, never measured how fast" — a small private bamboo farm still tells you it
 * makes bamboo. Only a *malformed* rate is discarded, and the item with it, since there is nothing to
 * trust in the row.
 */
private fun parseModeRates(params: Parameters, prefix: String): Map<String, List<Pair<String, Int?>>> =
    params.names()
        .filter { it.startsWith(prefix) }
        .mapNotNull { key ->
            val body = key.removePrefix(prefix)
            val index = body.substringBefore("]", missingDelimiterValue = "")
            val itemId = body.substringAfter("][", missingDelimiterValue = "").removeSuffix("]")
            val raw = params[key]?.trim().orEmpty()
            val rate = if (raw.isEmpty()) null else raw.toIntOrNull()
            val malformed = raw.isNotEmpty() && (rate == null || rate < 0)
            if (index.isBlank() || itemId.isBlank() || malformed) null
            else Triple(index, itemId, rate)
        }
        .groupBy({ it.first }, { it.second to it.third })

private fun buildCategoryData(fields: List<CategoryField>, params: Parameters): Map<String, CategoryValue> {
    val result = mutableMapOf<String, CategoryValue>()
    fields.forEach { field ->
        extractCategoryValue(field, params, "categoryData.${field.key}")?.let {
            result[field.key] = it
        }
    }
    return result
}

private fun extractCategoryValue(field: CategoryField, params: Parameters, paramPrefix: String): CategoryValue? = when (field) {
    is CategoryField.Text, is CategoryField.Select ->
        params[paramPrefix]?.takeIf { it.isNotBlank() }?.let { CategoryValue.TextValue(it) }
    is CategoryField.Number, is CategoryField.Rate, is CategoryField.Percentage ->
        params[paramPrefix]?.toIntOrNull()?.let { CategoryValue.IntValue(it) }
    // Only record a ticked box. An unticked one posts nothing, and storing that as an explicit
    // "No" put three rows the author never asserted onto every minimally-filled idea's detail
    // page. Absence already means false, since category data is rebuilt from the form on save.
    is CategoryField.BooleanField ->
        CategoryValue.BooleanValue(true).takeIf { params[paramPrefix] == "true" }
    is CategoryField.MultiSelect ->
        params.getAll("$paramPrefix[]")?.toSet()?.takeIf { it.isNotEmpty() }
            ?.let { CategoryValue.MultiSelectValue(it) }
    is CategoryField.ListField ->
        params[paramPrefix]?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?.toSet()?.takeIf { it.isNotEmpty() }?.let { CategoryValue.MultiSelectValue(it) }
    is CategoryField.StructField -> {
        val subMap = mutableMapOf<String, CategoryValue>()
        field.fields.forEach { subField ->
            extractCategoryValue(subField, params, "$paramPrefix.${subField.key}")
                ?.let { subMap[subField.key] = it }
        }
        if (subMap.isNotEmpty()) CategoryValue.MapValue(subMap) else null
    }
    /**
     * Rows arrive as parallel `key[]` / `value[]` arrays, matching the names
     * [CategoryField.getCompleteKey] renders. A row is kept only when both sides are filled —
     * the form always carries one blank row, and half a row is not an entry.
     *
     * Nested typed maps (a map whose value is itself a map) submit no `value[]` at this level,
     * so they fall out as empty. No schema uses one today; reintroducing one means recursing here.
     */
    is CategoryField.TypedMapField -> {
        val keys = params.getAll("$paramPrefix.key[]").orEmpty()
        val values = params.getAll("$paramPrefix.value[]").orEmpty()
        val entries = mutableMapOf<String, CategoryValue>()
        keys.forEachIndexed { index, key ->
            val raw = values.getOrNull(index)
            if (key.isNotBlank() && !raw.isNullOrBlank()) {
                val value = when (field.valueType) {
                    is CategoryField.Number, is CategoryField.Rate, is CategoryField.Percentage ->
                        raw.toIntOrNull()?.let { CategoryValue.IntValue(it) }
                    else -> CategoryValue.TextValue(raw)
                }
                value?.let { entries[key] = it }
            }
        }
        if (entries.isNotEmpty()) CategoryValue.MapValue(entries) else null
    }
}


/** The Works in answer's field names (MCO-454). `versionRange[i][from|to|changes]` is one row. */
internal const val WORKS_IN_PARAM = "worksIn"
internal const val VERSION_RANGE_PARAM = "versionRange"
internal const val VERSION_NOTE_PARAM = "versionNote"

/**
 * One row of Works in, as posted. The index is positional only, like a production mode's: rows are
 * added and removed in the page, so gaps are normal and nothing may reference it.
 */
internal data class PostedVersionRange(val index: String, val from: String, val to: String, val withChanges: Boolean)

internal fun postedVersionRanges(params: Parameters): List<PostedVersionRange> =
    params.names()
        .filter { it.startsWith("$VERSION_RANGE_PARAM[") }
        .map { it.removePrefix("$VERSION_RANGE_PARAM[").substringBefore("]") }
        .distinct()
        .sortedWith(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
        .map { i ->
            PostedVersionRange(
                index = i,
                from = params["$VERSION_RANGE_PARAM[$i][from]"]?.trim().orEmpty(),
                to = params["$VERSION_RANGE_PARAM[$i][to]"]?.trim().orEmpty(),
                withChanges = params["$VERSION_RANGE_PARAM[$i][changes]"] == "changes",
            )
        }

/**
 * Works in as [DesignVersions], or null when it is not answered. "some" with no row that names a
 * version is not an answer either. A row that names no version at all is dropped; a version that
 * will not read is [ValidateDesignFormStep]'s to refuse, never a range widened to all versions.
 */
internal fun parseDesignVersions(params: Parameters): DesignVersions? = when (params[WORKS_IN_PARAM]) {
    "all" -> DesignVersions.All
    "some" -> {
        val ranges = postedVersionRanges(params).mapNotNull { row ->
            if (row.from.isEmpty() && row.to.isEmpty()) return@mapNotNull null
            val from = row.from.takeIf { it.isNotEmpty() }?.let { runCatching { MinecraftVersion.Release.fromString(it) }.getOrNull() ?: return@mapNotNull null }
            val to = row.to.takeIf { it.isNotEmpty() }?.let { runCatching { MinecraftVersion.Release.fromString(it) }.getOrNull() ?: return@mapNotNull null }
            VersionSpan(from = from, to = to, withChanges = row.withChanges)
        }
        val note = params[VERSION_NOTE_PARAM]?.trim()?.takeIf { it.isNotEmpty() }
        if (ranges.isEmpty()) null else DesignVersions.Some(ranges, note)
    }
    else -> null
}

/**
 * [params] with `versionRangeType` / `versionFrom` / `versionTo` set to the widest range Works in
 * answers (MCO-454), for the validators that scope item lookups by them. Material and output ids
 * are checked against every version the design claims, with or without changes.
 */
internal fun Parameters.scopedToWorksIn(): Parameters {
    val (type, from, to) = (parseDesignVersions(this)?.widest()?.forItemLookup() ?: MinecraftVersionRange.Unbounded).toParams()
    return Parameters.build {
        this@scopedToWorksIn.forEach { name, values ->
            if (name !in setOf("versionRangeType", "versionFrom", "versionTo")) appendAll(name, values)
        }
        append("versionRangeType", type)
        append("versionFrom", from)
        append("versionTo", to)
    }
}
