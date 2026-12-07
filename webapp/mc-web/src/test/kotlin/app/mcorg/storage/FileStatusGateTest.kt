package app.mcorg.storage

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MCO-780: `signedUrl` is the one way a file reaches HTML, so it is where a report takes effect.
 * Pinned here without a database or a bucket, since the decision reads nothing but the row.
 */
class FileStatusGateTest {
    private object SigningOnly : FileStore {
        override suspend fun put(key: String, bytes: ByteArray, contentType: String) = error("not used")
        override suspend fun get(key: String): ByteArray? = error("not used")
        override suspend fun delete(key: String) = error("not used")
        override fun signedUrl(key: String, now: Instant, downloadAs: String?) = "signed:$key"
    }

    private fun file(status: FileStatus) = StoredFile(
        id = UUID.randomUUID(),
        ownerId = 1,
        kind = FileKind.IMAGE,
        contentType = "image/png",
        sizeBytes = 1,
        sha256 = "0".repeat(64),
        createdAt = Instant.EPOCH,
        status = status,
    )

    @BeforeEach
    fun sign() = FileStorage.useForTests(SigningOnly)

    @AfterEach
    fun reset() = FileStorage.useForTests(null)

    @Test
    fun `an offered file is signed`() {
        val file = file(FileStatus.OFFERED)
        assertEquals("signed:${file.key}", FileStorage.signedUrl(file))
    }

    @Test
    fun `a hidden or removed file is offered nowhere`() {
        assertNull(FileStorage.signedUrl(file(FileStatus.HIDDEN)))
        assertNull(FileStorage.signedUrl(file(FileStatus.REMOVED)))
        assertNull(FileStorage.signedUrl(file(FileStatus.HIDDEN), downloadAs = "a.litematic"))
    }

    @Test
    fun `the review queue can still see a hidden file, but not a removed one`() {
        val hidden = file(FileStatus.HIDDEN)
        assertEquals("signed:${hidden.key}", FileStorage.signedUrlForReview(hidden))
        assertNull(FileStorage.signedUrlForReview(file(FileStatus.REMOVED)))
    }
}
