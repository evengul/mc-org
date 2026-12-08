package app.mcorg.pipeline.idea.createfragments

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetItemDisplayNamesStep
import app.mcorg.pipeline.project.LitematicParts
import app.mcorg.pipeline.project.ParsedSchematic
import app.mcorg.pipeline.project.ReceiveSchematicStep
import app.mcorg.pipeline.project.SchematicParseGate
import app.mcorg.pipeline.project.readLitematicParts
import app.mcorg.pipeline.idea.schematics.DroppedSchematic
import app.mcorg.pipeline.idea.schematics.StageSchematicsStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.createwizard.designFilesAddedPartial
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.templated.idea.createwizard.MaterialListScope
import app.mcorg.presentation.templated.idea.createwizard.draftMaterialListHtml
import app.mcorg.presentation.templated.idea.createwizard.litematicReviewOob
import app.mcorg.domain.idea.unnamedWayName
import app.mcorg.logging.redacted
import app.mcorg.presentation.templated.idea.createwizard.litematicReviewSlotClearedOob
import app.mcorg.presentation.plugins.UPLOAD_TOO_LARGE_MESSAGE
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart

/**
 * Parses uploaded `.litematic` files into material rows for the create form.
 *
 * ## Whose list is being filled
 *
 * `?mode=<index>` names a **build-time** variant's own list (MCO-463) — the 4-module farm is its
 * own download, so it gets its own upload and its own rows. Without the parameter the rows fill the
 * idea's single base list, which is every idea that has no build-time variants and the only shape
 * that existed before MCO-463.
 *
 * The index is positional and re-assigned on every save (see `buildStageJson`), so it is carried
 * through here rather than interpreted: this handler only needs to know which block asked.
 *
 * ## One file, or several
 *
 * One file goes straight into the list, as it always has. Several open a review by section first
 * (MCO-448), and the list comes back as it was posted until that review is accepted
 * ([handleAcceptLitematicReview]).
 *
 * The files are kept too (MCO-455): stored now, listed under the materials, and linked to the
 * design by its Save.
 *
 * Either way the response is the **whole** list, merged with what the form posted: appending
 * rows gave a second upload that shared an item with the first a duplicate row, and one of the
 * two quantities was lost on save.
 */
suspend fun ApplicationCall.handleParseLitematica() {
    val scope = listScope()
    val ownerId = getUser().id
    val input = receiveMultipart()

    handlePipeline(
        onSuccess = { (upload, files, kept) ->
            val listed = upload.listed
            // The files themselves join the form's list of kept files (MCO-455), whichever list
            // their materials went into.
            // Tagged with the way they were dropped on, as a saved file is listed (MCO-804).
            val keptPartial = designFilesAddedPartial(kept.map { it.copy(variant = upload.wayName) }, scope.modeIndex)
            if (files.size == 1) {
                val merged = mergeMaterialRows(listed, files.single().litematica.items)
                respondHtml(listResponse(scope, merged) + keptPartial)
            } else {
                val sections = reviewSections(files)
                val ids = listed.keys + sections.flatMap { it.items.keys }
                // Display only: a failed lookup leaves tidied ids, never a failed upload (MCO-445).
                val names = GetItemDisplayNamesStep.process(ids).getOrNull().orEmpty()
                respondHtml(
                    draftMaterialListHtml(scope, listed, names) +
                        litematicReviewOob(scope, sections, files.size, names, upload.wayName) +
                        keptPartial
                )
            }
        }
    ) {
        val upload = GetContentStep(scope).run(input)
        val parsed = ParseLitematicaStep.run(upload.files)
        // Stored only once they parse: a file that is not a schematic is refused, never kept.
        val kept = StageSchematicsStep(ownerId).run(upload.files.map { (name, bytes) -> DroppedSchematic(name, bytes) })
        Triple(upload, parsed, kept)
    }
}

/**
 * "Add" on a several-file review: the ticked rows of the ticked sections, summed into the list
 * the form posted, and the review closed (MCO-448).
 *
 * The request carries no file worth reading — the file input may still hold the upload, and it
 * rides along with the form — so file parts are released unread.
 */
suspend fun ApplicationCall.handleAcceptLitematicReview() {
    val scope = listScope()
    val listed = LinkedHashMap<String, Int>()
    val sections = mutableSetOf<Int>()
    val rows = mutableListOf<Triple<Int, String, Int>>()

    val input = receiveMultipart()
    while (true) {
        val part = input.readPart() ?: break
        try {
            if (part !is PartData.FormItem) continue
            val field = part.name ?: continue
            val value = part.value.trim()
            when {
                field == scope.reviewSectionField -> value.toIntOrNull()?.let { sections.add(it) }
                else -> {
                    val amount = value.toIntOrNull()?.takeIf { it > 0 } ?: continue
                    scope.reviewRowOf(field)?.let { (section, itemId) -> rows.add(Triple(section, itemId, amount)) }
                    scope.itemIdOf(field)?.let { itemId -> listed[itemId] = addQuantities(listed[itemId] ?: 0, amount) }
                }
            }
        } finally {
            part.release()
        }
    }

    val merged = mergeMaterialRows(listed, acceptedReviewItems(sections, rows))
    respondHtml(listResponse(scope, merged) + litematicReviewSlotClearedOob(scope))
}

/**
 * Whatever the block put in its URL, reduced to digits. The value ends up in a field name, so a
 * hand-edited `?mode=x"><script>` must not reach the markup — and a non-numeric index would not
 * match a mode block on parse anyway.
 */
private fun ApplicationCall.listScope() = MaterialListScope(
    request.queryParameters["mode"]?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
)

private suspend fun listResponse(scope: MaterialListScope, rows: Map<String, Int>): String {
    // Display only: a failed lookup leaves tidied ids, never a failed upload (MCO-445).
    val names = GetItemDisplayNamesStep.process(rows.keys).getOrNull().orEmpty()
    // A variant's summary line follows by itself: `refreshModeMaterials` runs on the swap's settle.
    return draftMaterialListHtml(scope, rows, names)
}

/**
 * The list the form already holds plus what the upload adds, summed per item.
 *
 * Summed, not replaced: a second file uploaded after the first is the other half of the same
 * build (the nether side, say), so an item in both is needed in both (MCO-448).
 */
internal fun mergeMaterialRows(listed: Map<String, Int>, uploaded: Map<String, Int>): Map<String, Int> {
    val merged = LinkedHashMap(listed)
    uploaded.forEach { (id, count) -> merged[id] = addQuantities(merged[id] ?: 0, count) }
    return merged
}

/** The uploaded files, and the rows of the list the upload is going into as the form posted them. */
internal data class LitematicUpload(
    val files: List<Pair<String?, ByteArray>>,
    val listed: Map<String, Int>,
    /** The way the files were dropped on, as its review's Add names it (board WR1). Null for one list. */
    val wayName: String? = null,
) {
    override fun toString() = "LitematicUpload(files=${files.size}, listed=${listed.size}, wayName=${redacted(wayName)})"
}

/**
 * Every `.litematic` in the upload (MCO-414).
 *
 * Several, for the same reason the project import takes several: Litematica saves a selection
 * from one world, so a design with a nether side is more than one file and capturing only one of
 * them would record a material list for part of the build.
 */
private data class GetContentStep(val scope: MaterialListScope) : Step<MultiPartData, AppFailure, LitematicUpload> {
    override suspend fun process(input: MultiPartData): Result<AppFailure, LitematicUpload> {
        // The whole form rides along, so only this list's own fields are read. A field named twice
        // is summed rather than one copy winning: that is the state this request exists to undo.
        val listed = LinkedHashMap<String, Int>()
        var wayName: String? = null
        var wayPosition: Int? = null
        val read = input.readLitematicParts { part ->
            scope.modeIndex?.let { index ->
                when (part.name) {
                    "productionMode[$index][name]" -> wayName = part.value.trim().take(120).ifEmpty { null }
                    "productionMode[$index][position]" -> wayPosition = part.value.trim().toIntOrNull()
                }
            }
            val itemId = scope.itemIdOf(part.name ?: return@readLitematicParts) ?: return@readLitematicParts
            val count = part.value.trim().toIntOrNull()?.takeIf { it > 0 } ?: return@readLitematicParts
            listed[itemId] = addQuantities(listed[itemId] ?: 0, count)
        }
        val files = when (read) {
            LitematicParts.TooLarge -> return Result.failure(
                AppFailure.customValidationError(
                    "litematicFile",
                    UPLOAD_TOO_LARGE_MESSAGE,
                )
            )
            LitematicParts.TooMany -> return Result.failure(
                AppFailure.customValidationError(
                    "litematicFile",
                    "Import at most ${ReceiveSchematicStep.MAX_FILES} files at once",
                )
            )
            is LitematicParts.Read -> read.files.map { it.fileName to it.content }
        }

        return when {
            files.isEmpty() -> Result.failure(
                AppFailure.customValidationError("litematicFile", "Litematica file not provided")
            )
            // This used to build the failure and then fall through to success, so an empty file
            // was read as a schematic with no materials rather than rejected.
            files.any { it.second.isEmpty() } -> Result.failure(
                AppFailure.customValidationError("litematicFile", "Litematica file is empty")
            )
            else -> Result.success(
                LitematicUpload(
                    files, listed,
                    // An unnamed way is named as the form shows it, and as it will be saved (MCO-804).
                    wayName = scope.modeIndex?.let { wayName ?: wayPosition?.let { unnamedWayName(it + 1) } },
                )
            )
        }
    }
}

/** Parses each file, keeping its name: a several-file review names its sections by file. */
private object ParseLitematicaStep :
    Step<List<Pair<String?, ByteArray>>, AppFailure, List<ParsedSchematic>> {

    override suspend fun process(
        input: List<Pair<String?, ByteArray>>,
    ): Result<AppFailure, List<ParsedSchematic>> {
        // Decompressing and walking an NBT tree is CPU- and allocation-heavy work on
        // attacker-supplied input, so it goes through the gate: off the call thread (MCO-345),
        // a bounded number at once and for a bounded time (MCO-426).
        return when (val read = SchematicParseGate.shared.parse(input.map { it.second })) {
            is Result.Failure -> Result.failure(
                AppFailure.customValidationError(
                    "litematicFile",
                    read.error.failure.describe(input[read.error.index].first ?: "Litematica file"),
                )
            )
            is Result.Success -> Result.success(
                input.zip(read.value) { (fileName, _), litematica -> ParsedSchematic(fileName, litematica) }
            )
        }
    }
}
