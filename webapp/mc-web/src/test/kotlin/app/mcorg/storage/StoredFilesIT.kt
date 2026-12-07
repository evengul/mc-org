package app.mcorg.storage

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Storing and deleting a file end to end: the row in Postgres, the bytes in Garage.
 *
 * Who may *see* a file is not tested here, because nothing here decides it: a file is only ever
 * reachable through a URL a page signs after its own route checked the design's visibility. Those
 * routes, and their tests, arrive with the features that show files (MCO-441, MCO-455).
 */
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class StoredFilesIT : WithUser() {
    private val store = S3FileStore(GarageContainer.config)

    private fun storeAs(kind: FileKind, bytes: ByteArray, store: FileStore = this.store) = runBlocking {
        StoreFileStep(ownerId = user.id, kind = kind, field = "file", store = { store }).process(bytes)
    }

    private fun Result<AppFailure, StoredFile>.stored(): StoredFile = when (this) {
        is Result.Success -> value
        is Result.Failure -> fail("expected the file to be stored, got $error")
    }

    private fun Result<AppFailure, StoredFile>.refusal(): String {
        val error = assertIs<Result.Failure<AppFailure>>(this).error
        val failure = assertIs<AppFailure.ValidationError>(error).errors.single()
        return assertIs<ValidationFailure.CustomValidation>(failure).message
    }

    @Test
    fun `an image is stored with the type its bytes prove, its size and its checksum`() = runBlocking {
        val bytes = png(1024)
        val file = storeAs(FileKind.IMAGE, bytes).stored()

        assertEquals("image/png", file.contentType)
        assertEquals(1024L, file.sizeBytes)
        assertEquals(sha256(bytes), file.sha256)
        assertEquals(user.id, file.ownerId)

        assertEquals(file, GetStoredFileStep.process(file.id).getOrNull())
        assertContentEquals(bytes, store.get(file.key))
    }

    @Test
    fun `a litematic is stored`() {
        val file = storeAs(FileKind.LITEMATIC, litematic()).stored()
        assertEquals(FileKind.LITEMATIC, file.kind)
    }

    @Test
    fun `an oversized upload is refused and nothing is stored`() {
        val recording = RecordingStore(store)
        val message = storeAs(FileKind.IMAGE, png(FileKind.IMAGE.maxBytes.toInt() + 1), recording).refusal()
        assertTrue(message.contains("too large"), message)
        assertTrue(recording.puts.isEmpty())
    }

    @Test
    fun `a file whose bytes are not the kind is refused, whatever its name or header said`() {
        // A browser would have sent this with `Content-Type: image/png` and a .png name; neither
        // reaches the step, which sees only the bytes.
        val html = "<html><script>alert(1)</script></html>".toByteArray()
        assertTrue(storeAs(FileKind.IMAGE, html).refusal().contains("PNG, JPEG or WebP"))

        // A PNG is not a schematic, and a gzip of something other than NBT is not either.
        assertTrue(storeAs(FileKind.LITEMATIC, png(64)).refusal().contains("Litematica"))
        assertTrue(storeAs(FileKind.LITEMATIC, gzip("not nbt".toByteArray())).refusal().contains("Litematica"))
    }

    @Test
    fun `an empty upload is refused`() {
        assertTrue(storeAs(FileKind.IMAGE, ByteArray(0)).refusal().contains("empty"))
    }

    @Test
    fun `delete removes the bytes and the row`() = runBlocking {
        val file = storeAs(FileKind.IMAGE, png(64)).stored()

        val deleted = DeleteStoredFileStep { store }.process(file.id)

        assertIs<Result.Success<Unit>>(deleted)
        assertNull(store.get(file.key))
        assertEquals(AppFailure.DatabaseError.NotFound, GetStoredFileStep.process(file.id).errorOrNull())
    }

    @Test
    fun `deleting a file that is already gone succeeds`() = runBlocking {
        assertIs<Result.Success<Unit>>(DeleteStoredFileStep { store }.process(UUID.randomUUID()))
    }

    @Test
    fun `when the bucket refuses the bytes, no row is written`() = runBlocking {
        val before = countRows()
        val result = storeAs(FileKind.IMAGE, png(64), FailingStore)
        assertIs<AppFailure.FileError>(assertIs<Result.Failure<AppFailure>>(result).error)
        assertEquals(before, countRows())
    }

    private fun countRows(): Int = java.sql.DriverManager.getConnection(
        DatabaseTestExtension.getJdbcUrl(), DatabaseTestExtension.getUsername(), DatabaseTestExtension.getPassword()
    ).use { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT count(*) FROM stored_file").use { rs -> rs.next(); rs.getInt(1) }
        }
    }

    private class RecordingStore(private val inner: FileStore) : FileStore by inner {
        val puts = mutableListOf<String>()
        override suspend fun put(key: String, bytes: ByteArray, contentType: String) {
            puts += key
            inner.put(key, bytes, contentType)
        }
    }

    private object FailingStore : FileStore {
        override suspend fun put(key: String, bytes: ByteArray, contentType: String) = throw IllegalStateException("bucket down")
        override suspend fun get(key: String): ByteArray? = null
        override suspend fun delete(key: String) {}
        override fun signedUrl(key: String, now: java.time.Instant, downloadAs: String?) = ""
    }

    private companion object {
        fun png(size: Int): ByteArray =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(size - 8)

        fun gzip(bytes: ByteArray): ByteArray =
            ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

        /** The smallest NBT a schematic could be: an empty, unnamed root compound. */
        fun litematic(): ByteArray = gzip(byteArrayOf(0x0A, 0x00, 0x00, 0x00))

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
