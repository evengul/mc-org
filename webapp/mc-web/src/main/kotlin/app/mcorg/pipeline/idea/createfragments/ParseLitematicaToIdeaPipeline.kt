package app.mcorg.pipeline.idea.createfragments

import app.mcorg.domain.model.minecraft.Litematica
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetItemDisplayNamesStep
import app.mcorg.pipeline.project.LitematicParts
import app.mcorg.pipeline.project.ReceiveSchematicStep
import app.mcorg.pipeline.project.SchematicParseGate
import app.mcorg.pipeline.project.readLitematicParts
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.templated.idea.createwizard.MaterialListScope
import app.mcorg.presentation.templated.idea.createwizard.draftMaterialListHtml
import app.mcorg.presentation.templated.idea.createwizard.materialsSummary
import kotlinx.html.id
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import app.mcorg.presentation.plugins.UPLOAD_TOO_LARGE_MESSAGE
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.content.MultiPartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart

/**
 * Parses uploaded `.litematic` files into material rows for the create form.
 *
 * ## Whose list is being filled
 *
 * `?mode=<index>` names a **build-time** variant's own list (MCO-463) \u2014 the 4-module farm is its
 * own download, so it gets its own upload and its own rows. Without the parameter the rows fill the
 * idea's single base list, which is every idea that has no build-time variants and the only shape
 * that existed before MCO-463.
 *
 * The index is positional and re-assigned on every save (see `buildStageJson`), so it is carried
 * through here rather than interpreted: this handler only needs to know which block asked.
 */
suspend fun ApplicationCall.handleParseLitematica() {
    // Whatever the block put in its URL, reduced to digits. The value ends up in a field name, so
    // a hand-edited `?mode=x"><script>` must not reach the markup — and a non-numeric index would
    // not match a mode block on parse anyway.
    val modeIndex = request.queryParameters["mode"]
        ?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
    val scope = MaterialListScope(modeIndex)
    val input = receiveMultipart()

    handlePipeline(
        onSuccess = { (listed, litematica) ->
            val merged = mergeMaterialRows(listed, litematica.items)
            // Display only: a failed lookup leaves tidied ids, never a failed upload (MCO-445).
            val names = GetItemDisplayNamesStep.process(merged.keys).getOrNull().orEmpty()
            respondHtml(draftMaterialListHtml(scope, merged, names) + modeSummaryOob(modeIndex, merged))
        }
    ) {
        val upload = GetContentStep(scope).run(input)
        val parsed = ParseLitematicaStep.run(upload.files)
        upload.listed to parsed.second
    }
}

/**
 * The list the form already holds plus what the upload adds, summed per item.
 *
 * Summed, not replaced: a second file uploaded after the first is the other half of the same
 * build (the nether side, say), so an item in both is needed in both (MCO-448).
 */
internal fun mergeMaterialRows(listed: Map<String, Int>, uploaded: Map<String, Int>): Map<String, Int> {
    val merged = LinkedHashMap(listed)
    uploaded.forEach { (id, count) -> merged[id] = (merged[id] ?: 0) + count }
    return merged
}

/**
 * A variant's collapsed summary line, which names its largest row, kept in step with the list
 * the upload just replaced.
 */
private fun modeSummaryOob(modeIndex: String?, rows: Map<String, Int>): String {
    if (modeIndex == null) return ""
    return createHTML().span("production-mode__materials-count") {
        id = "mode-materials-summary-$modeIndex"
        hxOutOfBands("true")
        +materialsSummary(rows)
    }
}

/** The uploaded files, and the rows of the list the upload is going into as the form posted them. */
private data class LitematicUpload(
    val files: List<Pair<String?, ByteArray>>,
    val listed: Map<String, Int>,
)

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
        val read = input.readLitematicParts { part ->
            val itemId = scope.itemIdOf(part.name ?: return@readLitematicParts) ?: return@readLitematicParts
            val count = part.value.trim().toIntOrNull()?.takeIf { it > 0 } ?: return@readLitematicParts
            listed[itemId] = (listed[itemId] ?: 0) + count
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
            else -> Result.success(LitematicUpload(files, listed))
        }
    }
}

/**
 * Parses each file and presents them as one material list.
 *
 * Summed per item, not concatenated: the form keeps one row per id, carrying the quantity in a
 * hidden field keyed by that id — so two rows for the same item would mean the second silently
 * replacing the first rather than adding to it.
 */
private object ParseLitematicaStep :
    Step<List<Pair<String?, ByteArray>>, AppFailure, Pair<String?, Litematica>> {

    override suspend fun process(
        input: List<Pair<String?, ByteArray>>,
    ): Result<AppFailure, Pair<String?, Litematica>> {
        // Decompressing and walking an NBT tree is CPU- and allocation-heavy work on
        // attacker-supplied input, so it goes through the gate: off the call thread (MCO-345),
        // a bounded number at once and for a bounded time (MCO-426).
        val parsed = when (val read = SchematicParseGate.shared.parse(input.map { it.second })) {
            is Result.Failure -> return Result.failure(
                AppFailure.customValidationError(
                    "litematicFile",
                    read.error.failure.describe(input[read.error.index].first ?: "Litematica file"),
                )
            )
            is Result.Success -> read.value
        }

        val first = parsed.first()
        if (parsed.size == 1) return Result.success(input.first().first to first)

        val items = LinkedHashMap<String, Int>()
        parsed.forEach { file -> file.items.forEach { (id, count) -> items[id] = (items[id] ?: 0) + count } }

        return Result.success(
            input.first().first to first.copy(
                items = items,
                regions = parsed.flatMap { it.regions },
            )
        )
    }
}
