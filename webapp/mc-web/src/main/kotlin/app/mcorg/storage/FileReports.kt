package app.mcorg.storage

import app.mcorg.logging.redacted
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.util.UUID

private val logger = LoggerFactory.getLogger("FileReports")

/** Why someone reported a file (MCO-780). The labels are what the report form shows. */
enum class FileReportReason(val label: String) {
    NOT_MY_CONSENT("I made this and didn't agree to it being shared"),
    PAID_CONTENT("It was paid content"),
    HARMFUL("It is offensive or harmful"),
    OTHER("Something else"),
}

/** The longest contact a report keeps; the column's CHECK says the same. */
const val FILE_REPORT_CONTACT_MAX = 200

data class ReportFileInput(
    val fileId: UUID,
    val reason: FileReportReason,
    val contact: String?,
    val reporterUserId: Int?,
) {
    /** [contact] is someone's personal data, maybe from someone without an account. */
    override fun toString(): String =
        "ReportFileInput(fileId=$fileId, reason=$reason, contact=${contact?.let(::redacted)}, reporterUserId=$reporterUserId)"
}

/**
 * Records a report and hides the file, in one statement, so a report never lands without hiding
 * what it is about. A file already hidden gets the report added to its queue entry; a removed or
 * unknown file is [AppFailure.DatabaseError.NotFound], which the form reads as "no longer offered".
 */
object ReportFileStep : Step<ReportFileInput, AppFailure.DatabaseError, Unit> {
    private val report = DatabaseSteps.query<ReportFileInput, Int>(
        SafeSQL.with(
            """
            WITH target AS (
                SELECT id FROM stored_file WHERE id = ? AND status <> 'REMOVED'
            ), hidden AS (
                UPDATE stored_file SET status = 'HIDDEN'
                WHERE id IN (SELECT id FROM target) AND status = 'OFFERED'
                RETURNING id
            ), reported AS (
                INSERT INTO file_report (stored_file_id, reason, contact, reporter_user_id)
                SELECT id, ?, ?, ? FROM target
                RETURNING id
            )
            SELECT (SELECT count(*) FROM reported) AS reported
            """
        ),
        parameterSetter = { statement, input ->
            statement.setObject(1, input.fileId)
            statement.setString(2, input.reason.name)
            statement.setString(3, input.contact)
            if (input.reporterUserId != null) statement.setInt(4, input.reporterUserId) else statement.setNull(4, Types.INTEGER)
        },
        resultMapper = { rs -> if (rs.next()) rs.getInt("reported") else 0 },
    )

    override suspend fun process(input: ReportFileInput): Result<AppFailure.DatabaseError, Unit> =
        report.process(input).flatMap { reported ->
            if (reported > 0) Result.success(Unit) else Result.failure(AppFailure.DatabaseError.NotFound)
        }
}

/** One open report, with the file it is about, for the admin's queue. */
data class OpenFileReport(
    val id: Int,
    val file: StoredFile,
    val reason: FileReportReason,
    val contact: String?,
    val reporterUsername: String?,
    val createdAt: Instant,
) {
    override fun toString(): String =
        "OpenFileReport(id=$id, fileId=${file.id}, reason=$reason, contact=${contact?.let(::redacted)}, createdAt=$createdAt)"
}

/** Every report not yet resolved, oldest first: the order they should be dealt with. */
object GetOpenFileReportsStep : Step<Unit, AppFailure.DatabaseError, List<OpenFileReport>> {
    private val select = DatabaseSteps.query<Unit, List<OpenFileReport>>(
        SafeSQL.select(
            """
            SELECT r.id AS report_id, r.reason, r.contact, r.created_at AS reported_at,
                   p.username AS reporter_username,
                   f.id, f.owner_id, f.kind, f.content_type, f.size_bytes, f.sha256, f.created_at, f.status
            FROM file_report r
            JOIN stored_file f ON f.id = r.stored_file_id
            LEFT JOIN minecraft_profiles p ON p.user_id = r.reporter_user_id
            WHERE r.resolution IS NULL
            ORDER BY r.created_at, r.id
            """
        ),
        resultMapper = { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        OpenFileReport(
                            id = rs.getInt("report_id"),
                            file = rs.toStoredFile(),
                            reason = FileReportReason.valueOf(rs.getString("reason")),
                            contact = rs.getString("contact"),
                            reporterUsername = rs.getString("reporter_username"),
                            createdAt = rs.getTimestamp("reported_at").toInstant(),
                        )
                    )
                }
            }
        },
    )

    override suspend fun process(input: Unit) = select.process(input)
}

/**
 * Offers a reported file again and closes its open reports. Closing a report clears its contact:
 * once the operator has decided, there is nothing left to reach the reporter about.
 */
object RestoreReportedFileStep : Step<UUID, AppFailure.DatabaseError, Unit> {
    private val restore = DatabaseSteps.query<UUID, Int>(
        SafeSQL.with(
            """
            WITH restored AS (
                UPDATE stored_file SET status = 'OFFERED'
                WHERE id = ? AND status = 'HIDDEN'
                RETURNING id
            ), resolved AS (
                UPDATE file_report SET resolution = 'RESTORED', resolved_at = ?, contact = NULL
                WHERE stored_file_id IN (SELECT id FROM restored) AND resolution IS NULL
                RETURNING id
            )
            SELECT (SELECT count(*) FROM restored) AS restored
            """
        ),
        parameterSetter = { statement, id ->
            statement.setObject(1, id)
            statement.setTimestamp(2, Timestamp.from(Instant.now()))
        },
        resultMapper = { rs -> if (rs.next()) rs.getInt("restored") else 0 },
    )

    override suspend fun process(input: UUID): Result<AppFailure.DatabaseError, Unit> =
        restore.process(input).flatMap { if (it > 0) Result.success(Unit) else Result.failure(AppFailure.DatabaseError.NotFound) }
}

/**
 * Removes a file for good: deletes its bytes, then marks the row REMOVED and closes its reports.
 * The row stays, so whatever linked the file (a design) keeps its credit and source and can say the
 * file was removed. Bytes first, as in [DeleteStoredFileStep]: a failure in between leaves a hidden
 * file whose removal can be retried, never a row that claims bytes are gone while they are not.
 */
class RemoveReportedFileStep(
    private val store: () -> FileStore = { FileStorage.store },
) : Step<UUID, AppFailure, Unit> {

    override suspend fun process(input: UUID): Result<AppFailure, Unit> {
        try {
            store().delete(StoredFile.keyFor(input))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Could not delete a reported file's bytes: {}", e.javaClass.name)
            return Result.failure(AppFailure.FileError(javaClass))
        }
        return markRemoved.process(input).flatMap {
            if (it > 0) Result.success(Unit) else Result.failure(AppFailure.DatabaseError.NotFound)
        }
    }

    private companion object {
        val markRemoved = DatabaseSteps.query<UUID, Int>(
            SafeSQL.with(
                """
                WITH removed AS (
                    UPDATE stored_file SET status = 'REMOVED'
                    WHERE id = ?
                    RETURNING id
                ), resolved AS (
                    UPDATE file_report SET resolution = 'REMOVED', resolved_at = ?, contact = NULL
                    WHERE stored_file_id IN (SELECT id FROM removed) AND resolution IS NULL
                    RETURNING id
                )
                SELECT (SELECT count(*) FROM removed) AS removed
                """
            ),
            parameterSetter = { statement, id ->
                statement.setObject(1, id)
                statement.setTimestamp(2, Timestamp.from(Instant.now()))
            },
            resultMapper = { rs -> if (rs.next()) rs.getInt("removed") else 0 },
        )
    }
}
