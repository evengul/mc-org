package app.mcorg.pipeline.idea.images

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.logging.redacted
import app.mcorg.storage.DeleteStoredFileStep
import app.mcorg.storage.FileKind
import app.mcorg.storage.FileStatus
import app.mcorg.storage.FileStorage
import app.mcorg.storage.FileStore
import app.mcorg.storage.StoreFileStep
import app.mcorg.storage.StoredFile
import app.mcorg.storage.toStoredFile
import app.mcorg.storage.refusalFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.sql.Types
import java.util.UUID

private val logger = LoggerFactory.getLogger("DesignImages")

/** How many images one design can carry, headpiece included. */
const val MAX_DESIGN_IMAGES = 8

/** The upload's form field, and the field its refusals are reported against. */
const val DESIGN_IMAGE_FIELD = "image"

/**
 * One of a design's images (MCO-645). The design's images in [position] order are its headpiece
 * (the first) and then its gallery.
 *
 * Both sizes are full [StoredFile]s, status included (MCO-780), and the URLs are only ever built
 * through [FileStorage.signedUrl] from them. An image is shown only while **both** its files are
 * offered: a report names one file, the page size beside the image, and must take the card's
 * thumbnail of the same picture down with it.
 */
data class DesignImage(
    val id: Int,
    val position: Int,
    val page: StoredFile,
    val pageWidth: Int,
    val pageHeight: Int,
    val card: StoredFile,
    /** Where the image stays in view when it is cut to fit, 0–100 down it; null keeps the middle (MCO-782). */
    val focalY: Int? = null,
    /** What the image shows, under it and as its alt text (MCO-843); null is no caption. */
    val caption: String? = null,
    /**
     * The name of the way this image shows, or null for "All ways" (MCO-843). A name because a
     * way's id does not survive a save; see V2_117_0.
     */
    val wayName: String? = null,
) {
    // The caption and the way's name are text the author typed (mc-web CLAUDE.md, secret-bearing types).
    override fun toString(): String =
        "DesignImage(id=$id, position=$position, page=$page, pageWidth=$pageWidth, pageHeight=$pageHeight, " +
            "card=$card, focalY=$focalY, caption=${redacted(caption)}, wayName=${redacted(wayName)})"

    val pageFileId: UUID get() = page.id
    val cardFileId: UUID get() = card.id

    /** Neither size has been reported or removed. */
    val offered: Boolean get() = page.status == FileStatus.OFFERED && card.status == FileStatus.OFFERED

    /** The page size's URL, or null when the image is not offered. Call only after the route's visibility check. */
    fun pageUrl(): String? = if (offered) FileStorage.signedUrl(page) else null

    /** The card size's URL, or null when the image is not offered. Call only after the route's visibility check. */
    fun cardUrl(): String? = if (offered) FileStorage.signedUrl(card) else null
}

/** A design's images, headpiece first. Hidden ones included: the editor has to see them to remove them. */
object GetDesignImagesStep : Step<Int, AppFailure.DatabaseError, List<DesignImage>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<DesignImage>> =
        GetDesignsImagesStep.process(listOf(input)).map { it[input].orEmpty() }
}

/** The images of each design in [input], headpiece first; a design with none is absent. */
object GetDesignsImagesStep : Step<List<Int>, AppFailure.DatabaseError, Map<Int, List<DesignImage>>> {
    private data class Row(
        val ideaId: Int, val id: Int, val position: Int, val page: UUID, val width: Int, val height: Int, val card: UUID,
        val focalY: Int?, val caption: String?, val wayName: String?,
    ) {
        override fun toString(): String = "Row(ideaId=$ideaId, id=$id, caption=${redacted(caption)}, wayName=${redacted(wayName)})"
    }

    private val rows = DatabaseSteps.query<List<Int>, List<Row>>(
        SafeSQL.select(
            """
            SELECT idea_id, id, position, page_file_id, page_width, page_height, card_file_id, focal_y, caption, way_name
            FROM idea_image WHERE idea_id = ANY(?) ORDER BY idea_id, position
            """
        ),
        parameterSetter = { statement, ids -> statement.setArray(1, statement.connection.createArrayOf("integer", ids.toTypedArray())) },
        resultMapper = { rs ->
            buildList {
                while (rs.next()) add(
                    Row(
                        ideaId = rs.getInt("idea_id"),
                        id = rs.getInt("id"),
                        position = rs.getInt("position"),
                        page = rs.getObject("page_file_id", UUID::class.java),
                        width = rs.getInt("page_width"),
                        height = rs.getInt("page_height"),
                        card = rs.getObject("card_file_id", UUID::class.java),
                        focalY = rs.getInt("focal_y").takeUnless { rs.wasNull() },
                        caption = rs.getString("caption"),
                        wayName = rs.getString("way_name"),
                    )
                )
            }
        },
    )

    // Every column StoredFile has, mapped by storage's own mapper (MCO-780: status is never optional).
    private val files = DatabaseSteps.query<List<UUID>, Map<UUID, StoredFile>>(
        SafeSQL.select(
            """
            SELECT id, owner_id, kind, content_type, size_bytes, sha256, created_at, status
            FROM stored_file WHERE id = ANY(?)
            """
        ),
        parameterSetter = { statement, ids -> statement.setArray(1, statement.connection.createArrayOf("uuid", ids.toTypedArray())) },
        resultMapper = { rs -> buildMap { while (rs.next()) rs.toStoredFile().let { put(it.id, it) } } },
    )

    override suspend fun process(input: List<Int>): Result<AppFailure.DatabaseError, Map<Int, List<DesignImage>>> {
        if (input.isEmpty()) return Result.success(emptyMap())
        val found = when (val r = rows.process(input)) {
            is Result.Failure -> return r
            is Result.Success -> r.value
        }
        if (found.isEmpty()) return Result.success(emptyMap())
        return files.process(found.flatMap { listOf(it.page, it.card) }).map { byId ->
            // RESTRICT on both references means every file is there; a row missing one is skipped
            // rather than drawn with half an image.
            found.mapNotNull { row ->
                val page = byId[row.page] ?: return@mapNotNull null
                val card = byId[row.card] ?: return@mapNotNull null
                row.ideaId to DesignImage(row.id, row.position, page, row.width, row.height, card, row.focalY, row.caption, row.wayName)
            }.groupBy({ it.first }, { it.second })
        }
    }
}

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
 * Sets where image [Focus.imageId] of design [ideaId] stays in view when it is cut to fit
 * (MCO-782), or with a null [Focus.focalY] puts it back in the middle.
 *
 * The page size needs nothing: the page positions it with the point. The card's square was cut
 * when the image arrived, so it is cut again here from the stored page size, off the call thread,
 * and stored as a **new** file: the old card's URL is cached by browsers for an hour, and a new key
 * is what makes the card change at once. The old card is deleted after the row points at the new
 * one, and it is the card the update replaced that goes, read under the row's lock, so two quick
 * taps can neither delete the card in use nor leave one behind.
 *
 * A reported image is refused like a missing one: it is shown to nobody, so there is nothing to
 * place.
 */
class SetDesignImageFocusStep(
    private val ideaId: Int,
    private val editorId: Int,
    private val store: () -> FileStore = { FileStorage.store },
) : Step<SetDesignImageFocusStep.Focus, AppFailure, Unit> {
    data class Focus(val imageId: Int, val focalY: Int?)

    override suspend fun process(input: Focus): Result<AppFailure, Unit> {
        // 50 is the middle, which is what no point means: stored as no point, so the form does not
        // offer "Back to the middle" for an image already there.
        val focalY = input.focalY?.coerceIn(0, 100)?.takeUnless { it == 50 }
        val image = when (val read = GetDesignImagesStep.process(ideaId)) {
            is Result.Failure -> return read
            is Result.Success -> read.value.firstOrNull { it.id == input.imageId && it.offered }
                ?: return Result.failure(AppFailure.DatabaseError.NotFound)
        }
        if (image.focalY == focalY) return Result.success(Unit)

        val pageBytes = try {
            store().get(image.page.key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Could not read a design image's page size to cut its card again: {}", e.javaClass.name)
            null
        } ?: return Result.failure(AppFailure.FileError(javaClass))

        val rendition = withContext(ImageScalingDispatcher) { DesignImageScaler.recutCard(pageBytes, focalY) }
            ?: return Result.failure(AppFailure.FileError(javaClass))

        // The card keeps the owner the image was uploaded by, whoever moves its point.
        val card = when (val stored = StoreFileStep(image.card.ownerId ?: editorId, FileKind.IMAGE, DESIGN_IMAGE_FIELD, store).process(rendition.bytes)) {
            is Result.Failure -> return stored
            is Result.Success -> stored.value
        }

        val replaced = when (val updated = update.process(NewFocus(ideaId, image.id, focalY, card.id))) {
            is Result.Failure -> {
                deleteFilesQuietly(listOf(card.id), store, what = "a card cut for a focal point that was not stored")
                return updated
            }
            is Result.Success -> updated.value ?: run {
                // Removed between the read and the update.
                deleteFilesQuietly(listOf(card.id), store, what = "a card cut for a focal point that was not stored")
                return Result.failure(AppFailure.DatabaseError.NotFound)
            }
        }
        // The point is stored and the row shows the new card. An old card left behind is a file
        // nothing shows, for a cleanup to find, not a failure of the change the editor made.
        deleteFilesQuietly(listOf(replaced), store, what = "the card a design image's new focal point replaced")
        return Result.success(Unit)
    }

    private data class NewFocus(val ideaId: Int, val imageId: Int, val focalY: Int?, val card: UUID)

    private companion object {
        // UPDATE ... RETURNING gives the new values; the card it replaced comes from the locked
        // read of the same row in FROM.
        val update = DatabaseSteps.query<NewFocus, UUID?>(
            SafeSQL.update(
                """
                UPDATE idea_image AS image
                SET focal_y = ?, card_file_id = ?
                FROM (SELECT id, card_file_id FROM idea_image WHERE id = ? AND idea_id = ? FOR UPDATE) AS before
                WHERE image.id = before.id
                RETURNING before.card_file_id
                """
            ),
            parameterSetter = { statement, focus ->
                if (focus.focalY == null) statement.setNull(1, Types.SMALLINT) else statement.setInt(1, focus.focalY)
                statement.setObject(2, focus.card)
                statement.setInt(3, focus.imageId)
                statement.setInt(4, focus.ideaId)
            },
            resultMapper = { rs -> if (rs.next()) rs.getObject(1, UUID::class.java) else null },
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

private suspend fun deleteFilesQuietly(
    files: List<UUID>,
    store: () -> FileStore,
    what: String = "the stored sizes of a design image that was not added",
) {
    if (deleteFiles(files, store) is Result.Failure) {
        logger.error("Could not remove {}", what)
    }
}

/** How long a caption can be: a line under a picture, not a description (MCO-843). */
const val MAX_IMAGE_CAPTION_LENGTH = 60

/** The form field an image's caption is typed in, and its refusals are reported against. */
fun imageCaptionField(imageId: Int) = "image-caption-$imageId"

/** The form field an image's way is chosen in. */
fun imageWayField(imageId: Int) = "image-way-$imageId"

/**
 * Sets what image [Details.imageId] of design [ideaId] shows and which way it belongs to
 * (MCO-843). A blank caption is none; a null way is "All ways".
 *
 * A way is accepted only when it is one of the design's stored ways and the design has more than
 * one, the only case the form offers the choice in. Anything else finds nothing, like an image id
 * from another design.
 */
class SetDesignImageDetailsStep(private val ideaId: Int) : Step<SetDesignImageDetailsStep.Details, AppFailure, Unit> {
    data class Details(val imageId: Int, val caption: String?, val wayName: String?) {
        override fun toString(): String = "Details(imageId=$imageId, caption=${redacted(caption)}, wayName=${redacted(wayName)})"
    }

    override suspend fun process(input: Details): Result<AppFailure, Unit> {
        val caption = input.caption?.trim()?.ifEmpty { null }
        if (caption != null && caption.length > MAX_IMAGE_CAPTION_LENGTH) {
            return Result.failure(
                AppFailure.customValidationError(imageCaptionField(input.imageId), "Keep it to $MAX_IMAGE_CAPTION_LENGTH characters.")
            )
        }
        val details = input.copy(caption = caption, wayName = input.wayName?.ifBlank { null })
        return when (val updated = update.process(ideaId to details)) {
            is Result.Failure -> updated
            is Result.Success -> if (updated.value == 0) Result.failure(AppFailure.DatabaseError.NotFound) else Result.success(Unit)
        }
    }

    private companion object {
        val update = DatabaseSteps.update<Pair<Int, Details>>(
            SafeSQL.update(
                """
                UPDATE idea_image SET caption = ?, way_name = ?
                WHERE id = ? AND idea_id = ?
                  AND (CAST(? AS TEXT) IS NULL OR (
                      ? IN (SELECT name FROM idea_production_modes WHERE idea_id = ?)
                      AND (SELECT COUNT(*) FROM idea_production_modes WHERE idea_id = ?) > 1
                  ))
                """
            ),
            parameterSetter = { statement, (ideaId, details) ->
                statement.setString(1, details.caption)
                statement.setString(2, details.wayName)
                statement.setInt(3, details.imageId)
                statement.setInt(4, ideaId)
                statement.setString(5, details.wayName)
                statement.setString(6, details.wayName)
                statement.setInt(7, ideaId)
                statement.setInt(8, ideaId)
            },
        )
    }
}

/**
 * Gives image [Carry.to] the caption and way of image [Carry.from], both design [Carry.ideaId]'s:
 * a replaced image's caption says what the slot shows, so the picture that takes its place keeps it
 * (MCO-843).
 */
object CarryDesignImageDetailsStep : Step<CarryDesignImageDetailsStep.Carry, AppFailure.DatabaseError, Unit> {
    data class Carry(val ideaId: Int, val from: Int, val to: Int)

    override suspend fun process(input: Carry): Result<AppFailure.DatabaseError, Unit> =
        update.process(input).map { }

    private val update = DatabaseSteps.update<Carry>(
        SafeSQL.update(
            """
            UPDATE idea_image AS target SET caption = source.caption, way_name = source.way_name
            FROM idea_image AS source
            WHERE target.id = ? AND target.idea_id = ? AND source.id = ? AND source.idea_id = ?
            """
        ),
        parameterSetter = { statement, carry ->
            statement.setInt(1, carry.to)
            statement.setInt(2, carry.ideaId)
            statement.setInt(3, carry.from)
            statement.setInt(4, carry.ideaId)
        },
    )
}

/**
 * Puts design [ideaId]'s images back on "All ways" where their way is gone: removed, renamed, or the
 * design is down to one way, where there is nothing to tell apart (MCO-843). Run in the save's
 * transaction, right after the ways are written.
 */
suspend fun releaseImagesOfRemovedWays(ideaId: Int, connection: TransactionConnection): Result<AppFailure.DatabaseError, Unit> =
    DatabaseSteps.update<Int>(
        SafeSQL.update(
            """
            UPDATE idea_image SET way_name = NULL
            WHERE idea_id = ? AND way_name IS NOT NULL
              AND (way_name NOT IN (SELECT name FROM idea_production_modes WHERE idea_id = ?)
                   OR (SELECT COUNT(*) FROM idea_production_modes WHERE idea_id = ?) < 2)
            """
        ),
        parameterSetter = { statement, id ->
            statement.setInt(1, id)
            statement.setInt(2, id)
            statement.setInt(3, id)
        },
        transactionConnection = connection,
    ).process(ideaId).map { }

/** The names of design [input]'s ways, in their order: what an image can be tied to (MCO-843). */
object GetDesignWayNamesStep : Step<Int, AppFailure.DatabaseError, List<String>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<String>> = query.process(input)

    private val query = DatabaseSteps.query<Int, List<String>>(
        SafeSQL.select("SELECT name FROM idea_production_modes WHERE idea_id = ? ORDER BY position"),
        parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
        resultMapper = { rs -> buildList { while (rs.next()) add(rs.getString(1)) } },
    )
}
