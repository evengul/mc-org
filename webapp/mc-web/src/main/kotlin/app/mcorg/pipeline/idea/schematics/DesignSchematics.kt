package app.mcorg.pipeline.idea.schematics

import app.mcorg.logging.redacted
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.images.deleteFiles
import app.mcorg.storage.FileKind
import app.mcorg.storage.FileStatus
import app.mcorg.storage.FileStorage
import app.mcorg.storage.FileStore
import app.mcorg.storage.StoreFileStep
import app.mcorg.storage.StoredFile
import app.mcorg.storage.toStoredFile
import io.ktor.http.Parameters
import org.slf4j.LoggerFactory
import java.util.UUID

/*
 * A design's .litematic files (MCO-455), kept and offered for download.
 *
 * A dropped file is stored at once, while the form parses it for its materials, because a new
 * design has nowhere else to hold it until Save. The form then carries the file's id, and Save
 * links the files it still lists to the design. Who may download them is who may see the design:
 * the page route's IdeaVisibilityPlugin decides that before the page signs any URL.
 *
 * Where they came from is the design's Source, a field every design has (owner, 2026-12-08), not
 * something each file records. See V2_108_0 for the rule (the source decides, not the credit).
 */

private val logger = LoggerFactory.getLogger("DesignSchematics")

/** How many files one design keeps: two uploads at the per-upload cap. */
const val MAX_DESIGN_SCHEMATICS = 24

/**
 * How many dropped files one player may hold that no saved design links, within a day. The upload
 * route is open to every signed-in player, so this is what bounds what one account can leave in
 * the bucket.
 */
const val MAX_UNSAVED_SCHEMATICS = 48

/** The form's repeated field: one kept file's id, in the order the files are listed. */
const val DESIGN_FILE_PARAM = "designFile"
fun designFileNameParam(id: UUID) = "designFileName[$id]"
fun designFileVariantParam(id: UUID) = "designFileVariant[$id]"

/** The design's Source: one link to the post it came from (owner, 2026-12-08). */
const val SOURCE_PARAM = "source"

/** Ticked when the maker offers the file at the source link, so Seam keeps the link and not the file. */
const val FILES_AT_SOURCE_PARAM = "filesAtSource"

/** Ticked when the source post offers a world download too (MCO-838). Seam only says so; it never hosts one. */
const val WORLD_DOWNLOAD_AT_SOURCE_PARAM = "worldDownloadAtSource"

/**
 * A file as the form lists it: dropped and not yet saved, or already the design's. [variant] is the
 * name of the build-time variant it was dropped for (MCO-463), null for the base list.
 */
data class DesignFormFile(
    val fileId: UUID,
    val name: String,
    val variant: String?,
    /** The variant's position in the form that posted it, kept so a refused save shows the file back under the same block. */
    val variantIndex: String? = null,
    /** Reported and hidden (MCO-780): its owner still sees it listed, and can remove it. */
    val hidden: Boolean = false,
) {
    override fun toString() = "DesignFormFile(fileId=$fileId, name=${redacted(name)}, variant=${redacted(variant)}, variantIndex=$variantIndex, hidden=$hidden)"
}

/** One of a design's kept files, as its page offers it. */
data class DesignSchematic(val file: StoredFile, val name: String, val variant: String?) {
    override fun toString() = "DesignSchematic(file=${file.id}, name=${redacted(name)}, variant=${redacted(variant)})"

    /** The download URL, or null when the file was reported or removed. Call only after the route's visibility check. */
    fun downloadUrl(): String? = FileStorage.signedUrl(file, downloadAs = name)
}

/**
 * A design's kept files, in order, and where the design came from. [creatorName] is the Minecraft
 * name of whoever created it, which is what "I did" credits.
 */
data class DesignSchematics(
    val files: List<DesignSchematic>,
    val sourceUrl: String?,
    val filesAtSource: Boolean,
    val creatorName: String?,
    /** The box as saved, Source or not; [worldDownloadOffered] is what the page shows. */
    val worldDownloadAtSource: Boolean = false,
) {
    override fun toString() = "DesignSchematics(files=$files, sourceUrl=${redacted(sourceUrl)}, filesAtSource=$filesAtSource, worldDownloadAtSource=$worldDownloadAtSource)"

    /** The source post offers a world download. Without a Source there is nowhere to point, so nothing is said. */
    val worldDownloadOffered: Boolean get() = worldDownloadAtSource && sourceUrl != null

    /** The maker offers the file at the source, and Seam keeps only that link. */
    val offeredAtSource: Boolean get() = filesAtSource && sourceUrl != null

    fun formFiles(): List<DesignFormFile> =
        files.map { DesignFormFile(it.file.id, it.name, it.variant, hidden = it.file.status != FileStatus.OFFERED) }

    companion object {
        val NONE = DesignSchematics(emptyList(), null, filesAtSource = false, creatorName = null)
    }
}

/**
 * What the uploader called a file, made safe to save under: the browser saves the download as this
 * name, so path separators and control characters go, and it always ends in `.litematic`.
 */
fun schematicFileName(raw: String?): String {
    val base = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .filter { it.isLetterOrDigit() || it in " ._-()+" }
        .trim().trimStart('.')
        .removeSuffix(".litematic").trim()
        .take(100)
    return "${base.ifEmpty { "schematic" }}.litematic"
}

// --- The form ----------------------------------------------------------------------------------

/**
 * The files the form lists, in order, as it posted them. A variant's index is resolved to that
 * variant's name in the same post, since the index is positional and means nothing after Save.
 * Ids that are not ids are dropped; whether the poster may keep a file is [SaveDesignSchematicsStep]'s
 * question.
 */
fun parseDesignFormFiles(params: Parameters): List<DesignFormFile> =
    params.getAll(DESIGN_FILE_PARAM).orEmpty()
        .mapNotNull { runCatching { UUID.fromString(it.trim()) }.getOrNull() }
        .distinct()
        .map { id ->
            val index = params[designFileVariantParam(id)]?.trim()?.takeIf { it.isNotEmpty() && it.length < 4 && it.all(Char::isDigit) }
            val variant = index?.let { params["productionMode[$it][name]"]?.trim()?.takeIf { name -> name.isNotEmpty() }?.take(120) }
            DesignFormFile(id, schematicFileName(params[designFileNameParam(id)]), variant, variantIndex = index)
        }

/**
 * The files of a whole form as posted, less those of a way it did not post (MCO-805). Remove this
 * way disables the way's inputs until Save, so a removed way posts nothing, while every way that is
 * there posts its kind. Kept, a removed way's file would read as the base list's. Only for a post
 * of the whole form: a materials summary posts one list and the files, and no ways.
 */
fun parseDesignFormFilesOfPostedWays(params: Parameters): List<DesignFormFile> =
    parseDesignFormFiles(params).filter { file ->
        file.variantIndex == null || params["productionMode[${file.variantIndex}][kind]"] != null
    }

/** The Source link as posted, trimmed; null when left empty. Checked by [designFilesFailures]. */
fun parseSourceUrl(params: Parameters): String? = params[SOURCE_PARAM]?.trim()?.takeIf { it.isNotEmpty() }

fun parseFilesAtSource(params: Parameters): Boolean = !params[FILES_AT_SOURCE_PARAM].isNullOrBlank()

fun parseWorldDownloadAtSource(params: Parameters): Boolean = !params[WORLD_DOWNLOAD_AT_SOURCE_PARAM].isNullOrBlank()

/**
 * What stops a save about the source and the files (MCO-455). Leaving the source empty never does:
 * sharing is what needs it (SharingNeeds.kt). What does is a source that is not a web link, and
 * saying the maker offers the file at the source without giving the source, which would otherwise
 * re-host a file that was only offered behind a link.
 */
fun designFilesFailures(params: Parameters): List<ValidationFailure> {
    val source = parseSourceUrl(params)
    return buildList {
        when {
            source == null -> if (parseFilesAtSource(params)) {
                add(ValidationFailure.CustomValidation(SOURCE_PARAM, "Give the link where the maker offers the file."))
            }
            !isWebLink(source) -> add(ValidationFailure.CustomValidation(SOURCE_PARAM, "That isn't a web link. It starts with https://."))
            source.length > 2000 -> add(ValidationFailure.CustomValidation(SOURCE_PARAM, "That link is too long."))
        }
        if (parseDesignFormFiles(params).size > MAX_DESIGN_SCHEMATICS) {
            add(ValidationFailure.CustomValidation(DESIGN_FILE_PARAM, "A design keeps at most $MAX_DESIGN_SCHEMATICS files. Remove some."))
        }
    }
}

private fun isWebLink(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

// --- Dropping a file ---------------------------------------------------------------------------

/** One dropped file: what the uploader called it, and its bytes. */
data class DroppedSchematic(val fileName: String?, val bytes: ByteArray) {
    override fun toString() = "DroppedSchematic(fileName=${redacted(fileName)}, bytes=${bytes.size})"
    override fun equals(other: Any?) = other is DroppedSchematic && other.fileName == fileName && other.bytes.contentEquals(bytes)
    override fun hashCode() = 31 * (fileName?.hashCode() ?: 0) + bytes.contentHashCode()
}

/**
 * Stores dropped files for the form to list until Save links them. The upload has parsed them
 * already, so a file that is not a schematic never reaches here; [StoreFileStep] checks the bytes
 * once more. One that fails to store takes the others of the same drop with it.
 *
 * Sweeps first: the drops older than a day that no design links are files whose design was never
 * saved. Done here rather than on a timer, so an idle app never wakes the database for it.
 */
class StageSchematicsStep(
    private val ownerId: Int,
    private val store: () -> FileStore = { FileStorage.store },
) : Step<List<DroppedSchematic>, AppFailure, List<DesignFormFile>> {

    override suspend fun process(input: List<DroppedSchematic>): Result<AppFailure, List<DesignFormFile>> {
        SweepUnsavedSchematicsStep(store).process(Unit)

        when (val held = countUnsaved.process(ownerId)) {
            is Result.Failure -> return held
            is Result.Success -> if (held.value + input.size > MAX_UNSAVED_SCHEMATICS) return Result.failure(
                AppFailure.customValidationError(
                    "litematicFile",
                    "You have dropped many files that are not in a saved design yet. Save the design you are working on, then add more.",
                )
            )
        }

        val storeStep = StoreFileStep(ownerId, FileKind.LITEMATIC, "litematicFile", store)
        val stored = mutableListOf<DesignFormFile>()
        for (dropped in input) {
            when (val file = storeStep.process(dropped.bytes)) {
                is Result.Success -> stored += DesignFormFile(file.value.id, schematicFileName(dropped.fileName), variant = null)
                is Result.Failure -> {
                    if (deleteFiles(stored.map { it.fileId }, store) is Result.Failure) {
                        logger.error("Could not remove the stored files of a drop that failed")
                    }
                    return file
                }
            }
        }
        return Result.success(stored)
    }

    private companion object {
        val countUnsaved = DatabaseSteps.query<Int, Int>(
            SafeSQL.select(
                """
                SELECT COUNT(*) FROM stored_file sf
                WHERE sf.owner_id = ? AND sf.kind = 'LITEMATIC' AND sf.created_at > now() - interval '1 day'
                  AND NOT EXISTS (SELECT 1 FROM idea_litematic il WHERE il.file_id = sf.id)
                """
            ),
            parameterSetter = { statement, owner -> statement.setInt(1, owner) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        )
    }
}

/**
 * Deletes dropped schematics that no design links a day after they were dropped: bytes, then row.
 * Best effort and bounded per run; whatever is left, the next upload sweeps.
 */
class SweepUnsavedSchematicsStep(
    private val store: () -> FileStore = { FileStorage.store },
) : Step<Unit, AppFailure, Int> {
    override suspend fun process(input: Unit): Result<AppFailure, Int> {
        val ids = when (val found = abandoned.process(Unit)) {
            is Result.Failure -> {
                logger.error("Could not look for dropped schematics to sweep")
                return found
            }
            is Result.Success -> found.value
        }
        if (ids.isEmpty()) return Result.success(0)
        if (deleteFiles(ids, store) is Result.Failure) logger.error("Could not sweep every dropped schematic")
        return Result.success(ids.size)
    }

    private companion object {
        val abandoned = DatabaseSteps.query<Unit, List<UUID>>(
            SafeSQL.select(
                """
                SELECT sf.id FROM stored_file sf
                WHERE sf.kind = 'LITEMATIC' AND sf.created_at < now() - interval '1 day'
                  AND NOT EXISTS (SELECT 1 FROM idea_litematic il WHERE il.file_id = sf.id)
                ORDER BY sf.created_at
                LIMIT 50
                """
            ),
            parameterSetter = { _, _ -> },
            resultMapper = { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } },
        )
    }
}

// --- Reading -----------------------------------------------------------------------------------

/** Design [input]'s kept files, in order, reported ones included, and where they came from. */
object GetDesignSchematicsStep : Step<Int, AppFailure.DatabaseError, DesignSchematics> {
    private val files = DatabaseSteps.query<Int, List<DesignSchematic>>(
        // Every column StoredFile has, mapped by storage's own mapper (MCO-780: status is never optional).
        SafeSQL.select(
            """
            SELECT sf.id, sf.owner_id, sf.kind, sf.content_type, sf.size_bytes, sf.sha256, sf.created_at, sf.status,
                   il.file_name, il.variant
            FROM idea_litematic il JOIN stored_file sf ON sf.id = il.file_id
            WHERE il.idea_id = ?
            ORDER BY il.position, il.id
            """
        ),
        parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
        resultMapper = { rs ->
            buildList {
                while (rs.next()) add(DesignSchematic(rs.toStoredFile(), rs.getString("file_name"), rs.getString("variant")))
            }
        },
    )

    private data class Provenance(val sourceUrl: String?, val filesAtSource: Boolean, val creatorName: String?, val worldDownloadAtSource: Boolean)

    private val provenance = DatabaseSteps.query<Int, Provenance>(
        SafeSQL.select(
            """
            SELECT i.source_url, i.files_at_source, i.world_download_at_source,
                   (SELECT mp.username FROM minecraft_profiles mp WHERE mp.user_id = i.created_by LIMIT 1) AS creator_name
            FROM ideas i WHERE i.id = ?
            """
        ),
        parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
        resultMapper = { rs ->
            if (!rs.next()) Provenance(null, false, null, false)
            else Provenance(
                rs.getString("source_url"),
                rs.getBoolean("files_at_source"),
                rs.getString("creator_name"),
                rs.getBoolean("world_download_at_source"),
            )
        },
    )

    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, DesignSchematics> =
        files.process(input).flatMap { list ->
            provenance.process(input).map { DesignSchematics(list, it.sourceUrl, it.filesAtSource, it.creatorName, it.worldDownloadAtSource) }
        }
}

/** Every stored file behind design [input]'s schematics, read before the design is deleted. */
object GetDesignSchematicFilesStep : Step<Int, AppFailure.DatabaseError, List<UUID>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<UUID>> =
        GetDesignSchematicsStep.process(input).map { schematics -> schematics.files.map { it.file.id } }
}

// --- Saving ------------------------------------------------------------------------------------

data class SaveDesignSchematicsInput(
    val ideaId: Int,
    val userId: Int,
    val files: List<DesignFormFile>,
    val sourceUrl: String?,
    val filesAtSource: Boolean,
    val worldDownloadAtSource: Boolean = false,
) {
    override fun toString() = "SaveDesignSchematicsInput(ideaId=$ideaId, userId=$userId, files=$files, sourceUrl=${redacted(sourceUrl)}, filesAtSource=$filesAtSource, worldDownloadAtSource=$worldDownloadAtSource)"

    /** The maker offers the file at the source: keep the link, none of the files. */
    val keepsNoFile: Boolean get() = filesAtSource && sourceUrl != null
}

/**
 * Makes design [SaveDesignSchematicsInput.ideaId]'s files the ones the form listed, and records
 * its source. Runs after the design itself is saved.
 *
 * A listed id is kept only when it is a schematic the saver dropped and no design links yet, or
 * one this design already has: a forged id finds nothing. Files the design had and the form no
 * longer lists are deleted, after the rows. A design whose maker offers the file at the source keeps
 * no file at all: the dropped ones were only read for their materials, and are deleted too.
 */
class SaveDesignSchematicsStep(
    private val store: () -> FileStore = { FileStorage.store },
) : Step<SaveDesignSchematicsInput, AppFailure, Unit> {

    override suspend fun process(input: SaveDesignSchematicsInput): Result<AppFailure, Unit> {
        val toDelete = when (val saved = DatabaseSteps.transaction { connection -> saveIn(connection) }.process(input)) {
            is Result.Failure -> return saved
            is Result.Success -> saved.value
        }
        // The design is saved either way; a file left behind is one nothing links, which the sweep finds.
        if (toDelete.isNotEmpty() && deleteFiles(toDelete, store) is Result.Failure) {
            logger.error("Could not delete every file design {} no longer keeps", input.ideaId)
        }
        return Result.success(Unit)
    }

    private data class Allowed(val id: UUID, val linked: Boolean)

    private fun saveIn(connection: TransactionConnection) = object : Step<SaveDesignSchematicsInput, AppFailure.DatabaseError, List<UUID>> {
        override suspend fun process(input: SaveDesignSchematicsInput): Result<AppFailure.DatabaseError, List<UUID>> {
            val listed = input.files.distinctBy { it.fileId }
            val allowed = if (listed.isEmpty()) emptyList() else when (val read = allowed(connection).process(input to listed.map { it.fileId })) {
                is Result.Failure -> return read
                is Result.Success -> read.value
            }
            val allowedIds = allowed.associateBy { it.id }
            val keep = if (input.keepsNoFile) emptyList()
                else listed.filter { it.fileId in allowedIds }.take(MAX_DESIGN_SCHEMATICS)
            val keepIds = keep.map { it.fileId }.toSet()

            val unlinked = when (val removed = removeOthers(connection).process(input.ideaId to keepIds.toList())) {
                is Result.Failure -> return removed
                is Result.Success -> removed.value
            }
            if (keep.isNotEmpty()) {
                val written = upsert(connection).process(keep.mapIndexed { position, file -> Triple(input.ideaId, position, file) })
                if (written is Result.Failure) return written
            }
            val sourced = writeSource(connection).process(input)
            if (sourced is Result.Failure) return sourced

            // Dropped files the save did not keep (offered at the source) go the same way as removed ones.
            val droppedNotKept = allowed.filter { !it.linked && it.id !in keepIds }.map { it.id }
            return Result.success(unlinked + droppedNotKept)
        }
    }

    private fun allowed(connection: TransactionConnection) = DatabaseSteps.query<Pair<SaveDesignSchematicsInput, List<UUID>>, List<Allowed>>(
        SafeSQL.select(
            """
            SELECT sf.id, il.id IS NOT NULL AS linked
            FROM stored_file sf LEFT JOIN idea_litematic il ON il.file_id = sf.id
            WHERE sf.id = ANY(?) AND sf.kind = 'LITEMATIC'
              AND ((il.id IS NULL AND sf.owner_id = ?) OR il.idea_id = ?)
            """
        ),
        parameterSetter = { statement, (input, ids) ->
            statement.setArray(1, statement.connection.createArrayOf("uuid", ids.toTypedArray()))
            statement.setInt(2, input.userId)
            statement.setInt(3, input.ideaId)
        },
        resultMapper = { rs -> buildList { while (rs.next()) add(Allowed(rs.getObject(1, UUID::class.java), rs.getBoolean(2))) } },
        transactionConnection = connection,
    )

    private fun removeOthers(connection: TransactionConnection) = DatabaseSteps.query<Pair<Int, List<UUID>>, List<UUID>>(
        SafeSQL.delete("DELETE FROM idea_litematic WHERE idea_id = ? AND NOT (file_id = ANY(?)) RETURNING file_id"),
        parameterSetter = { statement, (ideaId, keep) ->
            statement.setInt(1, ideaId)
            statement.setArray(2, statement.connection.createArrayOf("uuid", keep.toTypedArray()))
        },
        resultMapper = { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } },
        transactionConnection = connection,
    )

    // A file already linked to another design never reaches here (allowed()), and the WHERE keeps
    // the update to this design's own row should that ever change.
    private fun upsert(connection: TransactionConnection) = DatabaseSteps.batchUpdate<Triple<Int, Int, DesignFormFile>>(
        SafeSQL.insert(
            """
            INSERT INTO idea_litematic (idea_id, file_id, position, file_name, variant)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (file_id) DO UPDATE
                SET position = EXCLUDED.position, file_name = EXCLUDED.file_name, variant = EXCLUDED.variant
                WHERE idea_litematic.idea_id = EXCLUDED.idea_id
            """
        ),
        parameterSetter = { statement, (ideaId, position, file) ->
            statement.setInt(1, ideaId)
            statement.setObject(2, file.fileId)
            statement.setInt(3, position)
            statement.setString(4, file.name)
            statement.setString(5, file.variant)
        },
        transactionConnection = connection,
    )

    private fun writeSource(connection: TransactionConnection) = DatabaseSteps.update<SaveDesignSchematicsInput>(
        SafeSQL.update("UPDATE ideas SET source_url = ?, files_at_source = ?, world_download_at_source = ? WHERE id = ?"),
        parameterSetter = { statement, input ->
            statement.setString(1, input.sourceUrl)
            statement.setBoolean(2, input.keepsNoFile)
            // Kept as ticked even without a Source, so adding the link later needs no second tick.
            statement.setBoolean(3, input.worldDownloadAtSource)
            statement.setInt(4, input.ideaId)
        },
        transactionConnection = connection,
    )
}
