package app.mcorg.pipeline.idea.images

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.storage.DeleteStoredFileStep
import app.mcorg.storage.FileKind
import app.mcorg.storage.FileStorage
import app.mcorg.storage.FileStore
import app.mcorg.storage.StoreFileStep
import app.mcorg.storage.refusalFor
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.sql.ResultSet
import java.util.UUID

private val logger = LoggerFactory.getLogger("DesignImages")

/** How many images one design can carry, headpiece included. */
const val MAX_DESIGN_IMAGES = 8

/** The upload's form field, and the field its refusals are reported against. */
const val DESIGN_IMAGE_FIELD = "image"

/**
 * One of a design's images (MCO-645). The design's images in [position] order are its headpiece
 * (the first) and then its gallery.
 */
data class DesignImage(
    val id: Int,
    val position: Int,
    val pageFileId: UUID,
    val pageWidth: Int,
    val pageHeight: Int,
    val cardFileId: UUID,
)

/** A design's images, headpiece first. */
object GetDesignImagesStep : Step<Int, AppFailure.DatabaseError, List<DesignImage>> {
    private val select = DatabaseSteps.query<Int, List<DesignImage>>(
        SafeSQL.select(
            """
            SELECT id, position, page_file_id, page_width, page_height, card_file_id
            FROM idea_image WHERE idea_id = ? ORDER BY position
            """
        ),
        parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
        resultMapper = { rs -> buildList { while (rs.next()) add(rs.toDesignImage()) } },
    )

    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<DesignImage>> = select.process(input)
}

private fun ResultSet.toDesignImage() = DesignImage(
    id = getInt("id"),
    position = getInt("position"),
    pageFileId = getObject("page_file_id", UUID::class.java),
    pageWidth = getInt("page_width"),
    pageHeight = getInt("page_height"),
    cardFileId = getObject("card_file_id", UUID::class.java),
)

/**
 * Adds an upload to the end of design [ideaId]'s images: checked, scaled to its two sizes off the
 * call thread, both sizes stored, then the row. It is the headpiece when the design had none.
 *
 * The type and size check is `FileKind.IMAGE`'s (MCO-776), applied to the upload before anything
 * decodes it. Returns the new image's id.
 */
class AddDesignImageStep(
    private val ideaId: Int,
    private val ownerId: Int,
    private val store: () -> FileStore = { FileStorage.store },
    /**
     * True when this upload replaces an image the caller removes right after: the design may hold
     * one over the cap for that moment, or a full design could never have its headpiece replaced.
     */
    private val replacing: Boolean = false,
) : Step<ByteArray, AppFailure, Int> {
    private val cap = MAX_DESIGN_IMAGES + if (replacing) 1 else 0

    override suspend fun process(input: ByteArray): Result<AppFailure, Int> {
        FileKind.IMAGE.refusalFor(input, DESIGN_IMAGE_FIELD)?.let { return Result.failure(it) }

        // Checked before the CPU work, and again by the insert, which is what holds under a race.
        when (val count = countImages.process(ideaId)) {
            is Result.Failure -> return count
            is Result.Success -> if (count.value >= cap) return Result.failure(tooMany())
        }

        val scaled = when (val outcome = withContext(ImageScalingDispatcher) { DesignImageScaler.scale(input) }) {
            is DesignImageScaler.Outcome.Scaled -> outcome.image
            DesignImageScaler.Outcome.Unreadable -> return Result.failure(
                AppFailure.customValidationError(DESIGN_IMAGE_FIELD, "Seam couldn't read that image. Save it again as a PNG and try once more.")
            )
            DesignImageScaler.Outcome.TooManyPixels -> return Result.failure(
                AppFailure.customValidationError(DESIGN_IMAGE_FIELD, "That image has too many pixels. Scale it down and try again.")
            )
        }

        val storeStep = StoreFileStep(ownerId, FileKind.IMAGE, DESIGN_IMAGE_FIELD, store)
        val page = when (val stored = storeStep.process(scaled.page.bytes)) {
            is Result.Failure -> return stored
            is Result.Success -> stored.value
        }
        val card = when (val stored = storeStep.process(scaled.card.bytes)) {
            is Result.Failure -> {
                deleteFilesQuietly(listOf(page.id), store)
                return stored
            }
            is Result.Success -> stored.value
        }

        val row = NewImage(ideaId, page.id, scaled.page.width, scaled.page.height, card.id, cap)
        return when (val inserted = insert.process(row)) {
            is Result.Success -> inserted
            is Result.Failure -> {
                deleteFilesQuietly(listOf(page.id, card.id), store)
                // No row back means the design reached the cap between the count and the insert.
                Result.failure(if (inserted.error == AppFailure.DatabaseError.NoIdReturned) tooMany() else inserted.error)
            }
        }
    }

    private data class NewImage(val ideaId: Int, val page: UUID, val width: Int, val height: Int, val card: UUID, val cap: Int)

    private companion object {
        fun tooMany() = AppFailure.customValidationError(
            DESIGN_IMAGE_FIELD,
            "A design can have $MAX_DESIGN_IMAGES images. Remove one to add another.",
        )

        val countImages = DatabaseSteps.query<Int, Int>(
            SafeSQL.select("SELECT COUNT(*) FROM idea_image WHERE idea_id = ?"),
            parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        )

        // An aggregate with HAVING and no GROUP BY yields one row or none, so a design at the cap
        // inserts nothing and the step sees NoIdReturned.
        val insert = DatabaseSteps.update<NewImage>(
            SafeSQL.insert(
                """
                INSERT INTO idea_image (idea_id, position, page_file_id, page_width, page_height, card_file_id)
                SELECT ?, COALESCE(MAX(position) + 1, 0), ?, ?, ?, ?
                FROM idea_image WHERE idea_id = ?
                HAVING COUNT(*) < ?
                RETURNING id
                """
            ),
            parameterSetter = { statement, image ->
                statement.setInt(1, image.ideaId)
                statement.setObject(2, image.page)
                statement.setInt(3, image.width)
                statement.setInt(4, image.height)
                statement.setObject(5, image.card)
                statement.setInt(6, image.ideaId)
                statement.setInt(7, image.cap)
            },
        )
    }
}

/**
 * Removes image [Removal.imageId] from design [Removal.ideaId], then deletes both its stored files:
 * the takedown path. The row goes first, so a file whose delete fails is one nothing shows any more,
 * left for a cleanup to find, never a broken image on a page.
 */
class RemoveDesignImageStep(
    private val store: () -> FileStore = { FileStorage.store },
) : Step<RemoveDesignImageStep.Removal, AppFailure, Unit> {
    data class Removal(val ideaId: Int, val imageId: Int)

    override suspend fun process(input: Removal): Result<AppFailure, Unit> {
        val files = when (val deleted = deleteRow.process(input)) {
            is Result.Failure -> return deleted
            is Result.Success -> deleted.value ?: return Result.failure(AppFailure.DatabaseError.NotFound)
        }
        return deleteFiles(files, store)
    }

    private companion object {
        val deleteRow = DatabaseSteps.query<Removal, List<UUID>?>(
            SafeSQL.delete("DELETE FROM idea_image WHERE id = ? AND idea_id = ? RETURNING page_file_id, card_file_id"),
            parameterSetter = { statement, removal ->
                statement.setInt(1, removal.imageId)
                statement.setInt(2, removal.ideaId)
            },
            resultMapper = { rs ->
                if (rs.next()) listOf(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java)) else null
            },
        )
    }
}

/**
 * Moves image [Placement.imageId] to [Placement.index] in design [Placement.ideaId]'s order, the others
 * keeping theirs around it. Index 0 makes it the headpiece. Positions are rewritten 0..n-1 in one
 * transaction, which the deferred unique constraint allows.
 */
object PlaceDesignImageStep : Step<PlaceDesignImageStep.Placement, AppFailure.DatabaseError, Unit> {
    data class Placement(val ideaId: Int, val imageId: Int, val index: Int)

    override suspend fun process(input: Placement): Result<AppFailure.DatabaseError, Unit> =
        DatabaseSteps.transaction { connection -> placeIn(connection) }.process(input)

    private fun placeIn(connection: TransactionConnection) = object : Step<Placement, AppFailure.DatabaseError, Unit> {
        override suspend fun process(input: Placement): Result<AppFailure.DatabaseError, Unit> {
            val ids = when (val read = selectIds(connection).process(input.ideaId)) {
                is Result.Failure -> return read
                is Result.Success -> read.value
            }
            if (input.imageId !in ids) return Result.failure(AppFailure.DatabaseError.NotFound)
            val reordered = ids.toMutableList().apply {
                remove(input.imageId)
                add(input.index.coerceIn(0, size), input.imageId)
            }
            if (reordered == ids) return Result.success(Unit)
            return writePositions(connection).process(reordered.withIndex().map { it.index to it.value })
        }
    }

    private fun selectIds(connection: TransactionConnection) = DatabaseSteps.query<Int, List<Int>>(
        SafeSQL.select("SELECT id FROM idea_image WHERE idea_id = ? ORDER BY position FOR UPDATE"),
        parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
        resultMapper = { rs -> buildList { while (rs.next()) add(rs.getInt(1)) } },
        transactionConnection = connection,
    )

    private fun writePositions(connection: TransactionConnection) = DatabaseSteps.batchUpdate<Pair<Int, Int>>(
        SafeSQL.update("UPDATE idea_image SET position = ? WHERE id = ?"),
        parameterSetter = { statement, (position, id) ->
            statement.setInt(1, position)
            statement.setInt(2, id)
        },
        transactionConnection = connection,
    )
}

/**
 * Every stored file behind design [ideaId]'s images, read before the design is deleted: the
 * delete cascades to the image rows and would lose the ids. [deleteFiles] removes them after.
 */
object GetDesignImageFilesStep : Step<Int, AppFailure.DatabaseError, List<UUID>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<UUID>> =
        GetDesignImagesStep.process(input).map { images -> images.flatMap { listOf(it.pageFileId, it.cardFileId) } }
}

/** Deletes [files], bytes then rows, each on its own; the first failure is returned after all were tried. */
suspend fun deleteFiles(files: List<UUID>, store: () -> FileStore = { FileStorage.store }): Result<AppFailure, Unit> {
    val delete = DeleteStoredFileStep(store)
    var failure: AppFailure? = null
    files.forEach { id ->
        val result = delete.process(id)
        if (result is Result.Failure && failure == null) failure = result.error
    }
    return failure?.let { Result.failure(it) } ?: Result.success(Unit)
}

private suspend fun deleteFilesQuietly(files: List<UUID>, store: () -> FileStore) {
    if (deleteFiles(files, store) is Result.Failure) {
        logger.error("Could not remove the stored sizes of a design image that was not added")
    }
}
