package app.mcorg.pipeline.project

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.Litematica
import app.mcorg.event.ProjectCreated
import app.mcorg.event.actorDisplayName
import app.mcorg.event.eventBus
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.project.resources.GetItemsInWorldVersionStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.plugins.MAX_SCHEMATIC_UPLOAD_BYTES
import app.mcorg.presentation.plugins.UPLOAD_TOO_LARGE_MESSAGE
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.utils.clientRedirect
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.getWorldName
import app.mcorg.presentation.templated.dsl.pages.ImportOrigin
import app.mcorg.presentation.templated.dsl.pages.importReviewPage
import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import java.time.Instant

/**
 * Creates a project directly from an uploaded schematic file with its exact
 * material list — one of the "+ New project" doors. Currently .litematic only;
 * .schem/.nbt parsing is not yet supported by mc-nbt.
 */

/** One uploaded `.litematic`. */
data class SchematicFile(
    val fileName: String?,
    val content: ByteArray,
) {
    /** The name a group is qualified with: the file without its extension. */
    val stem: String get() = fileName?.removeSuffix(".litematic").orEmpty()
}

/**
 * What arrived from the upload control — one or more files, and an optional name for the project.
 *
 * Several files, because Litematica saves a selection from **one** world: a build with a nether
 * side cannot be a single file, and Seam used to model it as either several unrelated projects or
 * one project missing part of its materials (MCO-414).
 */
data class SchematicUpload(
    val files: List<SchematicFile>,
    val providedName: String?,
) {
    val fileName: String? get() = files.firstOrNull()?.fileName
}

data class SchematicProject(
    val name: String,
    val requirements: Map<Item, Int>,
    val placedCounts: Map<String, Int> = emptyMap(),
    val regions: List<ResolvedRegion> = emptyList(),
    val containerCounts: Map<String, Int> = emptyMap(),
    /** The uploaded files' names, for the review's meta line (MCO-646). Review-time only. */
    val fileNames: List<String> = emptyList(),
)

/**
 * A schematic's material list, plus the cell counts that did not become amounts.
 *
 * [placedCounts] is keyed by item id and only carries fluids, whose amount is capped at one
 * reusable bucket (MCO-396). It exists so the review screen can say "1 water bucket, placed
 * 4,013×" — the gathering truth and the schematic's own number, neither one hiding the other.
 * It is review-time context only and is not persisted with the project.
 */
data class SchematicMaterials(
    val requirements: List<Pair<Item, Int>>,
    val placedCounts: Map<String, Int> = emptyMap(),
    val regions: List<ResolvedRegion> = emptyList(),
    /**
     * How much of each row is stock the build carries rather than blocks it places (MCO-322).
     *
     * Keyed by item id, and a **subset** of [requirements] — never a list of its own. Also
     * review-time context only: what you gather is the total, and nothing here changes it.
     * Stocked containers are normal and usually deliberate, so this marks rows, never filters
     * them.
     */
    val containerCounts: Map<String, Int> = emptyMap(),
)

/**
 * One subregion's resolved material list (MCO-398).
 *
 * Empty for a schematic with no regions in it. A **single** region is still reported — the
 * review screen is what decides that one group is not worth any group chrome, since
 * Litematica names a lone region after the schematic itself or leaves it "Unnamed".
 */
data class ResolvedRegion(
    val name: String,
    val requirements: List<Pair<Item, Int>>,
    val placedCounts: Map<String, Int> = emptyMap(),
    /** This region's share of [SchematicMaterials.containerCounts] (MCO-322). */
    val containerCounts: Map<String, Int> = emptyMap(),
    /**
     * The file this region came from, or null when the import was a single file (MCO-414).
     *
     * Null rather than "the only file" so a one-file import renders exactly as it did before
     * multi-file existed: the review screen qualifies a group by its file only when there is
     * another file to tell it apart from.
     */
    val sourceFile: String? = null,
)

/**
 * Step one of the import (MCO-303): parse the upload and show what it would create,
 * *before* creating it. Nothing is written here.
 *
 * The parsed list is not stored anywhere — the review page round-trips it as form fields
 * and [handleCreateProjectFromSchematic] builds the project from what comes back. That
 * keeps the flow free of draft rows to garbage-collect, at the cost of the list living
 * only in that one page (a reload re-posts the file, which is the honest behaviour).
 */
suspend fun ApplicationCall.handleReviewSchematic() {
    val user = this.getUser()
    val worldId = this.getWorldId()
    val multipart = receiveMultipart()

    val items = GetItemsInWorldVersionStep.process(worldId).getOrNull() ?: emptyList()

    handlePipeline(
        onSuccess = { project: SchematicProject ->
            respondHtml(
                importReviewPage(
                    user = user,
                    worldId = worldId,
                    worldName = getWorldName(worldId),
                    projectName = project.name,
                    requirements = project.requirements,
                    placedCounts = project.placedCounts,
                    regions = project.regions,
                    containerCounts = project.containerCounts,
                    warnings = computeImportWarnings(worldId, project.requirements),
                    stackSizes = stackSizesForWorld(worldId),
                    origin = ImportOrigin.Schematic(project.fileNames),
                )
            )
        }
    ) {
        val upload = ReceiveSchematicStep.run(multipart)
        val litematica = ParseSchematicStep.run(upload)
        MapSchematicToProjectStep(items, upload).run(litematica)
    }
}

/**
 * Step two: create the project from the **reviewed** list.
 *
 * Takes the review page's fields rather than the file. The list arrives as one
 * [ReviewedMaterialsCodec] payload carrying every row and whether the user struck it, so
 * exclusion is still just "build the rows you were told to keep".
 */
suspend fun ApplicationCall.handleCreateProjectFromSchematic() {
    val user = this.getUser()
    val worldId = this.getWorldId()
    val parameters = receiveParameters()
    val bus = this.eventBus

    val items = GetItemsInWorldVersionStep.process(worldId).getOrNull() ?: emptyList()

    handlePipeline(
        onSuccess = { projectId ->
            val target = Link.Worlds.world(worldId).project(projectId).to
            // The review page submits as a plain form (it is a page, not a fragment), so a
            // browser here needs a real redirect — an HX-Redirect header would be ignored
            // and leave a blank page.
            if (request.headers["HX-Request"] == "true") {
                clientRedirect(target)
            } else {
                response.headers.append("Location", target)
                respond(HttpStatusCode.SeeOther, "")
            }
        }
    ) {
        val project = ValidateReviewedMaterialsStep(items).run(parameters)
        val projectId = CreateProjectFromSchematicStep(worldId).run(project)
        CacheManager.onProjectCreated(worldId, projectId)
        // A schematic import is a new project like any other, and subscribers hear of it the
        // same way (MCO-620).
        bus.publish(
            ProjectCreated(
                worldId, user.id, Instant.now(), projectId, project.name,
                actorName = user.actorDisplayName(),
            )
        )
        projectId
    }
}

/**
 * Reads the review page's submission back into a [SchematicProject].
 *
 * The whole list arrives in one `materials` field (MCO-315); rows the user struck are carried
 * too and dropped here. Every id is re-checked against the world's catalog — the review page
 * is a form like any other, and what it sends is not trusted just because the server rendered
 * it a moment ago.
 */
internal data class ValidateReviewedMaterialsStep(val availableItems: List<Item>) :
    Step<Parameters, AppFailure, SchematicProject> {

    override suspend fun process(input: Parameters): Result<AppFailure, SchematicProject> {
        val name = input["name"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(
                AppFailure.customValidationError("name", "Give the project a name")
            )

        val rows = when (val decoded = ReviewedMaterialsCodec.decode(input[ReviewedMaterialsCodec.FIELD])) {
            is Result.Failure -> return Result.Failure(decoded.error)
            is Result.Success -> decoded.value
        }

        val byId = availableItems.associateBy { it.id }
        val errors = mutableListOf<ValidationFailure>()
        val requirements = mutableMapOf<Item, Int>()

        rows.forEach { row ->
            if (!row.included) return@forEach
            val item = byId[row.itemId]
            if (item == null) {
                errors.add(ValidationFailure.CustomValidation("materials", "Unknown item: ${row.itemId}"))
                return@forEach
            }
            // Summed, not assigned: with region groups (MCO-398) the same item legitimately
            // arrives once per region it appears in, and the last row would otherwise silently
            // replace the earlier ones — 200 oak planks in the shell erasing 500 in the frame.
            requirements[item] = (requirements[item] ?: 0) + row.amount
        }

        if (errors.isNotEmpty()) return Result.failure(AppFailure.ValidationError(errors))

        // Excluding every row leaves nothing to build — almost certainly a misclick, and a
        // project with no materials is indistinguishable from a blank one.
        if (requirements.isEmpty()) {
            return Result.failure(
                AppFailure.customValidationError("materials", "Keep at least one material to import")
            )
        }

        return Result.success(SchematicProject(name.take(100), requirements))
    }
}

object ReceiveSchematicStep : Step<MultiPartData, AppFailure, SchematicUpload> {

    /**
     * A sanity bound, not a product limit. The case this exists for is a build split by dimension,
     * which is two or three files; the cap is well above that and only stops a hand-rolled post
     * asking the server to parse an unbounded number of schematics. Related: MCO-421.
     */
    const val MAX_FILES = 12

    override suspend fun process(input: MultiPartData): Result<AppFailure, SchematicUpload> {
        var providedName: String? = null
        val read = input.readLitematicParts { field ->
            if (field.name == "name") providedName = field.value.takeIf { it.isNotBlank() }
        }
        val files = when (read) {
            LitematicParts.TooLarge -> return Result.failure(
                AppFailure.customValidationError(
                    "schematicFile",
                    UPLOAD_TOO_LARGE_MESSAGE,
                )
            )
            LitematicParts.TooMany -> return Result.failure(
                AppFailure.customValidationError("schematicFile", "Import at most $MAX_FILES files at once")
            )
            is LitematicParts.Read -> read.files
        }

        return when {
            files.isEmpty() -> Result.failure(
                AppFailure.customValidationError("schematicFile", "Provide a .litematic file")
            )
            // Named, because with several files "one of them is empty" is not actionable.
            files.any { it.content.isEmpty() } -> Result.failure(
                AppFailure.customValidationError(
                    "schematicFile",
                    files.filter { it.content.isEmpty() }
                        .joinToString(prefix = "Empty schematic file: ") { it.fileName ?: "unnamed" },
                )
            )
            else -> Result.success(SchematicUpload(files, providedName))
        }
    }
}

/** What [readLitematicParts] made of an upload. */
sealed interface LitematicParts {
    data class Read(val files: List<SchematicFile>) : LitematicParts
    data object TooLarge : LitematicParts
    data object TooMany : LitematicParts
}

/**
 * Every `.litematic` part of an upload, under one byte budget and [ReceiveSchematicStep.MAX_FILES].
 *
 * Every matching part, not the last one: the controls are `multiple`, so a build that spans
 * dimensions arrives as several parts under one field name (MCO-414). Other form fields go to
 * [onFormItem]; any other part is released unread.
 *
 * One budget for the whole upload rather than one per file, so a request cannot spend the limit
 * [ReceiveSchematicStep.MAX_FILES] times over (MCO-345). The route's body limit already bounds the
 * request as a whole; this one still holds wherever a route is missing it.
 *
 * Returns at the first part that breaks either bound, and leaves the rest of the body unread.
 * The answer is a refusal by then, and reading on would only spend the CPU the bound exists to
 * protect (MCO-421).
 */
suspend fun MultiPartData.readLitematicParts(
    onFormItem: (PartData.FormItem) -> Unit = {},
): LitematicParts {
    val files = mutableListOf<SchematicFile>()
    var remaining = MAX_SCHEMATIC_UPLOAD_BYTES

    while (true) {
        val part = readPart() ?: return LitematicParts.Read(files)
        try {
            when {
                part is PartData.FileItem && part.originalFileName?.endsWith(".litematic") == true -> {
                    if (files.size >= ReceiveSchematicStep.MAX_FILES) return LitematicParts.TooMany
                    // One byte past what is left of the budget, so an oversized file is detected
                    // without ever being held in full.
                    val bytes = part.provider().readRemaining(remaining + 1).readByteArray()
                    if (bytes.size > remaining) return LitematicParts.TooLarge
                    remaining -= bytes.size
                    files.add(SchematicFile(part.originalFileName, bytes))
                }
                part is PartData.FormItem -> onFormItem(part)
            }
        } finally {
            part.release()
        }
    }
}

/** A file and what was read out of it. */
data class ParsedSchematic(val fileName: String?, val litematica: Litematica) {
    val stem: String get() = fileName?.removeSuffix(".litematic").orEmpty()
}

private fun sumRequirementLists(lists: List<List<Pair<Item, Int>>>): List<Pair<Item, Int>> {
    val byItem = LinkedHashMap<Item, Int>()
    lists.forEach { list -> list.forEach { (item, amount) -> byItem[item] = (byItem[item] ?: 0) + amount } }
    return byItem.map { (item, amount) -> item to amount }
}

private fun sumPlacedCounts(maps: List<Map<String, Int>>): Map<String, Int> {
    val total = LinkedHashMap<String, Int>()
    maps.forEach { map -> map.forEach { (id, count) -> total[id] = (total[id] ?: 0) + count } }
    return total
}

/**
 * Resolves every uploaded file and presents them as one material list (MCO-414).
 *
 * A build that spans dimensions is several files, and the review screen already has the concept
 * that fits them: MCO-398's region groups. So a file contributes its regions as groups, tagged
 * with the file they came from, and the flat list is the sum across all of them. Two files are
 * more groups — not a new idea for the screen to explain.
 *
 * A file with no regions at all (test-constructed data; real Litematica files always have at
 * least one) becomes a single group named after the file, so it is still strikeable rather than
 * dissolving into the flat list.
 *
 * Fluids keep the "one bucket per section" reading from MCO-398: each region caps its own water
 * at one bucket and the sum runs over regions, so a pond spanning the overworld and nether halves
 * of a build asks for one bucket per half — one per section you actually go and build.
 */
data class MapSchematicFilesToMaterialsStep(
    val availableItems: List<Item>,
) : Step<List<ParsedSchematic>, AppFailure, SchematicMaterials> {

    override suspend fun process(input: List<ParsedSchematic>): Result<AppFailure, SchematicMaterials> {
        if (input.isEmpty()) {
            return Result.failure(
                AppFailure.customValidationError("schematicFile", "Provide a .litematic file")
            )
        }

        val single = input.size == 1
        val perFile = input.map { parsed ->
            when (val mapped = MapSchematicToMaterialsStep(availableItems).process(parsed.litematica)) {
                is Result.Failure -> return Result.Failure(mapped.error)
                is Result.Success -> parsed to mapped.value
            }
        }

        val regions = perFile.flatMap { (parsed, materials) ->
            when {
                // One file: leave the tag off entirely, so the screen renders exactly as it did
                // before multi-file existed rather than qualifying groups against nothing.
                single -> materials.regions
                materials.regions.isEmpty() -> listOf(
                    ResolvedRegion(
                        name = parsed.stem,
                        requirements = materials.requirements,
                        placedCounts = materials.placedCounts,
                        containerCounts = materials.containerCounts,
                        sourceFile = parsed.stem,
                    )
                )
                else -> materials.regions.map { it.copy(sourceFile = parsed.stem) }
            }
        }

        return Result.success(
            SchematicMaterials(
                requirements = sumRequirementLists(perFile.map { it.second.requirements }),
                placedCounts = sumPlacedCounts(perFile.map { it.second.placedCounts }),
                regions = regions,
                containerCounts = sumPlacedCounts(perFile.map { it.second.containerCounts }),
            )
        )
    }
}

object ParseSchematicStep : Step<SchematicUpload, AppFailure, List<ParsedSchematic>> {
    override suspend fun process(input: SchematicUpload): Result<AppFailure, List<ParsedSchematic>> {
        // Through the gate, like ParseLitematicaStep: decompression and tree-walking of
        // attacker-supplied bytes must not stall unrelated requests (MCO-345), nor run unbounded
        // in number or time (MCO-426).
        return when (val read = SchematicParseGate.shared.parse(input.files.map { it.content })) {
            // Named, since with several files "could not read the schematic file" leaves the user
            // guessing which one to re-export.
            is Result.Failure -> Result.failure(
                AppFailure.customValidationError(
                    "schematicFile",
                    read.error.failure.describe(input.files[read.error.index].fileName ?: "the schematic file"),
                )
            )
            is Result.Success -> Result.success(
                input.files.zip(read.value) { file, litematica -> ParsedSchematic(file.fileName, litematica) }
            )
        }
    }
}

/**
 * Resolves a parsed [Litematica]'s materials against the world version's item catalog.
 * Shared by the "create project from schematic" and "add resources from schematic" flows.
 */
data class MapSchematicToMaterialsStep(
    val availableItems: List<Item>,
) : Step<Litematica, AppFailure, SchematicMaterials> {
    override suspend fun process(input: Litematica): Result<AppFailure, SchematicMaterials> {
        if (input.items.isEmpty()) {
            return Result.failure(
                AppFailure.customValidationError("schematicFile", "The schematic contains no materials")
            )
        }

        val byId = availableItems.associateBy { it.id }

        // Per subregion where the file has them (MCO-398), so the review screen can offer a
        // decorative shell as one group to strike. A region contributing nothing after
        // resolution is dropped rather than shown as an empty group.
        val regions = input.regions.mapNotNull { region ->
            val resolved = resolve(region.items, byId)
            resolved.takeIf { it.requirements.isNotEmpty() }
                ?.let {
                    ResolvedRegion(
                        name = region.name,
                        requirements = it.requirements,
                        placedCounts = it.placedCounts,
                        containerCounts = containerCounts(region.containerItems, byId),
                    )
                }
        }

        // The flat list is the sum over regions, not a second resolution of the flattened
        // file — otherwise the two would disagree about fluids. Resolving per region caps
        // each region's water at one bucket, so a build whose pond spans two regions asks
        // for two: one per section you actually build. Resolving the flattened file would
        // say one, and the review screen (which totals the region rows) would say two.
        // One bucket per section is the honest reading, and both paths now give it.
        //
        // A `Litematica` with no regions at all — the idea path, and directly constructed
        // test data — still resolves the flattened map, which is the pre-MCO-398 behaviour.
        val flat = if (regions.isEmpty()) {
            resolve(input.items, byId)
        } else {
            PlacedMaterials(
                requirements = sumRequirements(regions.map { it.requirements }),
                placedCounts = regions.map { it.placedCounts }.reduce { acc, next ->
                    (acc.keys + next.keys).associateWith { (acc[it] ?: 0) + (next[it] ?: 0) }
                },
            )
        }

        // Same sum-over-regions rule as the flat list, for the same reason: the review screen
        // totals the region rows, so a container count derived any other way would disagree
        // with the rows it is annotating.
        val fromContainers = if (regions.isEmpty()) {
            containerCounts(input.containerItems, byId)
        } else {
            sumPlacedCounts(regions.map { it.containerCounts })
        }

        val requirements = flat.requirements

        if (requirements.isEmpty()) {
            return Result.failure(
                AppFailure.ValidationError(
                    listOf(
                        ValidationFailure.CustomValidation(
                            "schematicFile",
                            "No materials in this schematic exist in the world's Minecraft version"
                        )
                    )
                )
            )
        }

        return Result.success(
            SchematicMaterials(
                requirements = requirements,
                placedCounts = flat.placedCounts,
                regions = regions,
                containerCounts = fromContainers,
            )
        )
    }

    /**
     * The container half of a region, resolved to item ids (MCO-322).
     *
     * Run through the **same** resolution as the total rather than taken verbatim, because the
     * two have to agree about what a row *is*. A region that places farmland and stocks dirt
     * has one `dirt` row, and the container share of it is only meaningful if both halves
     * resolved `farmland` to `dirt` the same way. For real container contents this is close to
     * identity — a chest holds items, not block states — but "close to" is not a thing to build
     * a subset relationship on.
     */
    private fun containerCounts(containerItems: Map<String, Int>, byId: Map<String, Item>): Map<String, Int> {
        if (containerItems.isEmpty()) return emptyMap()
        return resolvePlacedCells(containerItems, byId)
            .requirements
            .associate { (item, amount) -> item.id to amount }
    }

    /**
     * One region's — or the whole file's — block counts, resolved to gathered items.
     *
     * The rules themselves live in `PlacedBlocks.kt`, shared with the idea door (MCO-308).
     * The only thing this door decides for itself is what to do with an id the version's
     * catalog does not have: drop it. A `.litematic` is often saved on a newer version than
     * the world it is being imported into, and one unrecognised id is not a reason to refuse
     * a file — the idea door, whose version range was already checked, reports it instead.
     */
    private fun resolve(counts: Map<String, Int>, byId: Map<String, Item>): PlacedMaterials =
        resolvePlacedCells(counts, byId)

    private fun sumRequirements(lists: List<List<Pair<Item, Int>>>): List<Pair<Item, Int>> =
        sumRequirementLists(lists)
}

private data class MapSchematicToProjectStep(
    val availableItems: List<Item>,
    val upload: SchematicUpload,
) : Step<List<ParsedSchematic>, AppFailure, SchematicProject> {
    override suspend fun process(input: List<ParsedSchematic>): Result<AppFailure, SchematicProject> {
        val materials = when (val mapped = MapSchematicFilesToMaterialsStep(availableItems).process(input)) {
            is Result.Failure -> return Result.Failure(mapped.error)
            is Result.Success -> mapped.value
        }

        // The first file names the project. With several files their internal names are things
        // like "Sorter (nether)" — a fragment of the build, not the build — so the name is a
        // starting point the user edits on the review screen, and picking the first is at least
        // predictable. Whatever they typed still wins.
        val first = input.first()
        val name = upload.providedName
            ?: first.litematica.name.takeIf { it.isNotBlank() && it != "Unnamed" }
            ?: first.stem.takeIf { it.isNotBlank() }
            ?: "Imported build"

        return Result.success(
            SchematicProject(
                name.take(100),
                materials.requirements.toMap(),
                materials.placedCounts,
                materials.regions,
                materials.containerCounts,
                upload.files.mapNotNull { it.fileName?.takeIf(String::isNotBlank) },
            )
        )
    }
}

private data class CreateProjectFromSchematicStep(val worldId: Int) : Step<SchematicProject, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: SchematicProject): Result<AppFailure.DatabaseError, Int> {
        return DatabaseSteps.transaction { connection ->
            object : Step<SchematicProject, AppFailure.DatabaseError, Int> {
                override suspend fun process(input: SchematicProject): Result<AppFailure.DatabaseError, Int> {
                    val projectIdResult = DatabaseSteps.update<SchematicProject>(
                        sql = SafeSQL.insert("""
                            INSERT INTO projects (world_id, name, description, state, location_x, location_y, location_z, location_dimension)
                            VALUES (?, ?, '', 'OPEN', NULL, NULL, NULL, NULL)
                            RETURNING id
                        """.trimIndent()),
                        parameterSetter = { statement, project ->
                            statement.setInt(1, worldId)
                            statement.setString(2, project.name)
                        },
                        transactionConnection = connection
                    ).process(input)

                    if (projectIdResult is Result.Failure) {
                        return Result.Failure(projectIdResult.error)
                    }

                    val projectId = projectIdResult.getOrNull()!!

                    val requirements = DatabaseSteps.batchUpdate<Pair<Item, Int>>(
                        SafeSQL.insert("""
                            INSERT INTO resource_gathering (project_id, name, required, item_id)
                            VALUES (?, ?, ?, ?)
                        """.trimIndent()),
                        parameterSetter = { statement, requirement ->
                            statement.setInt(1, projectId)
                            statement.setString(2, requirement.first.name)
                            statement.setInt(3, requirement.second)
                            statement.setString(4, requirement.first.id)
                        },
                        transactionConnection = connection
                    ).process(input.requirements.toList())

                    if (requirements is Result.Failure) {
                        return Result.Failure(requirements.error)
                    }

                    return Result.success(projectId)
                }
            }
        }.process(input)
    }
}
