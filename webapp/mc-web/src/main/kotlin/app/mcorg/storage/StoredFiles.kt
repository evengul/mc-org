package app.mcorg.storage

import app.mcorg.config.AppConfig
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.sql.ResultSet
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

private val logger = LoggerFactory.getLogger("StoredFiles")

/** One row of `stored_file`: what is known about a file whose bytes are in the [FileStore]. */
data class StoredFile(
    val id: UUID,
    val ownerId: Int?,
    val kind: FileKind,
    val contentType: String,
    val sizeBytes: Long,
    val sha256: String,
    val createdAt: Instant,
    /**
     * Whether the file may be offered at all. No default on purpose: every query that builds a
     * [StoredFile] has to read it, so a reported file cannot slip through a mapper that forgot.
     */
    val status: FileStatus,
) {
    /** Where the bytes are. Derived from [id] alone, so no user input ever reaches a key. */
    val key: String get() = keyFor(id)

    companion object {
        fun keyFor(id: UUID): String = "files/$id"
    }
}

/**
 * Whether a file is offered (MCO-780). A report hides a file at once; the operator then restores
 * it or removes it, which deletes the bytes and keeps the row.
 */
enum class FileStatus {
    OFFERED,
    HIDDEN,
    REMOVED,
}

/**
 * The process-wide [FileStore], built from [AppConfig.fileStorage] on first use. Tests swap in
 * their own with [useForTests].
 */
object FileStorage {
    @Volatile
    private var override: FileStore? = null

    private val configured: FileStore by lazy { S3FileStore(AppConfig.fileStorage) }

    val store: FileStore get() = override ?: configured

    fun useForTests(store: FileStore?) {
        override = store
    }

    /**
     * The URL a page puts in its HTML for [file], or null when the file is not offered: it was
     * reported, or removed. Every page shows a file through here, so a report takes the file off
     * every page without any of them knowing about reports. A null is drawn as no image, or as a
     * download that says the file was removed.
     *
     * Call it only from a route that has already decided the viewer may see what the file belongs
     * to: the URL itself checks nothing but its signature and its expiry. A URL handed out before
     * a report stays valid until it expires (documentation/file-storage.md).
     */
    fun signedUrl(file: StoredFile, now: Instant = Instant.now(), downloadAs: String? = null): String? =
        if (file.status == FileStatus.OFFERED) store.signedUrl(file.key, now, downloadAs) else null

    /**
     * The URL for a hidden file, so the operator can judge a report. The admin's report queue is
     * its only caller: anywhere else, a reported file must stay hidden. Null once the bytes are
     * removed.
     */
    fun signedUrlForReview(file: StoredFile, now: Instant = Instant.now()): String? =
        if (file.status == FileStatus.REMOVED) null else store.signedUrl(file.key, now, null)
}

/**
 * Stores an upload: checks it against [kind], puts the bytes, then records the row.
 *
 * Bytes first, row second. A failed insert deletes the bytes it just put; the opposite order
 * would leave a row pointing at nothing when the upload fails, which every reader would then
 * have to handle.
 *
 * [field] names the form field a refusal is reported against.
 */
class StoreFileStep(
    private val ownerId: Int,
    private val kind: FileKind,
    private val field: String,
    private val store: () -> FileStore = { FileStorage.store },
) : Step<ByteArray, AppFailure, StoredFile> {

    override suspend fun process(input: ByteArray): Result<AppFailure, StoredFile> {
        kind.refusalFor(input, field)?.let { return Result.failure(it) }
        val contentType = kind.detect(input) ?: error("refusalFor admits only bytes detect() recognises")

        val file = StoredFile(
            id = UUID.randomUUID(),
            ownerId = ownerId,
            kind = kind,
            contentType = contentType,
            sizeBytes = input.size.toLong(),
            sha256 = sha256(input),
            // Postgres keeps microseconds; the returned file must equal the row read back later.
            createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS),
            status = FileStatus.OFFERED,
        )

        try {
            store().put(file.key, input, contentType)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The SDK's messages carry request ids and the bucket, nothing a user wrote; the
            // class is still all that is needed to tell a timeout from a refusal.
            logger.error("Could not store a {} file: {}", kind, e.javaClass.name)
            return Result.failure(AppFailure.FileError(javaClass))
        }

        return insertRow.process(file).map { file }.recover { error ->
            deleteQuietly(store(), file.key)
            Result.failure(error)
        }
    }

    private companion object {
        val insertRow = DatabaseSteps.update<StoredFile>(
            SafeSQL.insert(
                """
                INSERT INTO stored_file (id, owner_id, kind, content_type, size_bytes, sha256, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """
            ),
            parameterSetter = { statement, file ->
                statement.setObject(1, file.id)
                statement.setInt(2, file.ownerId ?: error("a new file always has an owner"))
                statement.setString(3, file.kind.name)
                statement.setString(4, file.contentType)
                statement.setLong(5, file.sizeBytes)
                statement.setString(6, file.sha256)
                statement.setObject(7, java.sql.Timestamp.from(file.createdAt))
            },
        )

    }
}

/**
 * Why an upload of this kind is refused, or null when it is acceptable: empty, over [FileKind.maxBytes],
 * or bytes that are not this kind. [StoreFileStep] applies it; a caller that transforms the bytes
 * before storing them (design images are scaled first, MCO-645) applies it to the original, so the
 * check is the same one either way.
 */
fun FileKind.refusalFor(bytes: ByteArray, field: String): AppFailure? = when {
    bytes.isEmpty() -> AppFailure.customValidationError(field, "The file is empty.")
    bytes.size > maxBytes -> AppFailure.customValidationError(field, "That file is too large. The limit is ${maxBytes / (1024 * 1024)} MB.")
    detect(bytes) == null -> AppFailure.customValidationError(field, wrongTypeMessage())
    else -> null
}

private fun FileKind.wrongTypeMessage(): String = when (this) {
    FileKind.IMAGE -> "That file is not an image Seam can show. Use PNG, JPEG or WebP."
    FileKind.LITEMATIC -> "That file is not a Litematica schematic."
}

/** The row for a file, or [AppFailure.DatabaseError.NotFound]. */
object GetStoredFileStep : Step<UUID, AppFailure.DatabaseError, StoredFile> {
    private val select = DatabaseSteps.query<UUID, StoredFile?>(
        SafeSQL.select(
            """
            SELECT id, owner_id, kind, content_type, size_bytes, sha256, created_at, status
            FROM stored_file WHERE id = ?
            """
        ),
        parameterSetter = { statement, id -> statement.setObject(1, id) },
        resultMapper = { rs -> if (rs.next()) rs.toStoredFile() else null },
    )

    override suspend fun process(input: UUID): Result<AppFailure.DatabaseError, StoredFile> =
        select.process(input).flatMap { it?.let { file -> Result.success(file) } ?: Result.failure(AppFailure.DatabaseError.NotFound) }
}

/**
 * Deletes a file: its bytes, then its row. Bytes first, so a failure in between leaves a row whose
 * delete can be retried rather than bytes nothing points at. Deleting a file that is already gone
 * succeeds.
 */
class DeleteStoredFileStep(
    private val store: () -> FileStore = { FileStorage.store },
) : Step<UUID, AppFailure, Unit> {

    override suspend fun process(input: UUID): Result<AppFailure, Unit> {
        val key = StoredFile.keyFor(input)
        try {
            store().delete(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Could not delete a stored file's bytes: {}", e.javaClass.name)
            return Result.failure(AppFailure.FileError(javaClass))
        }
        return deleteRow.process(input).map { }
    }

    private companion object {
        val deleteRow = DatabaseSteps.update<UUID>(
            SafeSQL.delete("DELETE FROM stored_file WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setObject(1, id) },
        )
    }
}

/**
 * Maps a `stored_file` row. Public so that a feature joining its own table to `stored_file` builds
 * the file the same way, `status` included; select every column [StoredFile] has.
 */
fun ResultSet.toStoredFile() = StoredFile(
    id = getObject("id", UUID::class.java),
    ownerId = getInt("owner_id").takeUnless { wasNull() },
    kind = FileKind.valueOf(getString("kind")),
    contentType = getString("content_type"),
    sizeBytes = getLong("size_bytes"),
    sha256 = getString("sha256"),
    createdAt = getTimestamp("created_at").toInstant(),
    status = FileStatus.valueOf(getString("status")),
)

private suspend fun deleteQuietly(store: FileStore, key: String) {
    try {
        store.delete(key)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.error("Could not remove the bytes of a file whose row was not written: {}", e.javaClass.name)
    }
}

private fun sha256(bytes: ByteArray): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
