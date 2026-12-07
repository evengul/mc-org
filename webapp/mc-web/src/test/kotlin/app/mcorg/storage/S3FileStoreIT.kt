package app.mcorg.storage

import app.mcorg.test.storage.GarageContainer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The S3 adapter against a real S3 implementation. A browser reads files only through a signed
 * URL, so the signature is what these tests are mostly about: a plain HTTP client with no
 * credentials, as the browser has none.
 */
@Tag("database")
class S3FileStoreIT {
    private val store = S3FileStore(GarageContainer.config)
    private val http = HttpClient.newHttpClient()

    private fun fetch(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    private fun key() = "files/${UUID.randomUUID()}"

    @Test
    fun `put then get returns the same bytes`() = runBlocking {
        val key = key()
        val bytes = byteArrayOf(1, 2, 3, 4)
        store.put(key, bytes, "image/png")
        assertContentEquals(bytes, store.get(key))
    }

    @Test
    fun `a signed URL reads the file without credentials, under the stored type`() = runBlocking {
        val key = key()
        val bytes = "hello".toByteArray()
        store.put(key, bytes, "image/png")

        val response = fetch(store.signedUrl(key, Instant.now()))

        assertEquals(200, response.statusCode())
        assertContentEquals(bytes, response.body())
        assertEquals("image/png", response.headers().firstValue("content-type").orElse(null))
        assertEquals(FileStore.CACHE_CONTROL, response.headers().firstValue("cache-control").orElse(null))
    }

    @Test
    fun `the same hour gives the same URL, so the browser cache holds`() {
        val key = key()
        val a = store.signedUrl(key, Instant.parse("2026-12-07T10:05:00Z"))
        val b = store.signedUrl(key, Instant.parse("2026-12-07T10:55:00Z"))
        val c = store.signedUrl(key, Instant.parse("2026-12-07T11:00:00Z"))
        assertEquals(a, b)
        assertNotEquals(a, c)
    }

    @Test
    fun `an expired URL is refused`() = runBlocking {
        val key = key()
        store.put(key, byteArrayOf(1), "image/png")
        val response = fetch(store.signedUrl(key, Instant.now().minus(FileStore.SIGNED_URL_LIFETIME).minusSeconds(3600)))
        // S3 answers 403; Garage answers 400, and so does R2 to an unsigned read (R2SmokeTest).
        // Either way the bytes stay in the bucket.
        assertTrue(response.statusCode() in setOf(400, 403), "got ${response.statusCode()}")
    }

    @Test
    fun `a URL for one key cannot be edited to read another`() = runBlocking {
        val mine = key()
        val theirs = key()
        store.put(mine, byteArrayOf(1), "image/png")
        store.put(theirs, byteArrayOf(2), "image/png")
        val forged = store.signedUrl(mine, Instant.now()).replace(mine, theirs)
        assertEquals(403, fetch(forged).statusCode())
    }

    @Test
    fun `an unsigned URL is refused`() = runBlocking {
        val key = key()
        store.put(key, byteArrayOf(1), "image/png")
        assertEquals(403, fetch(store.signedUrl(key, Instant.now()).substringBefore('?')).statusCode())
    }

    @Test
    fun `downloadAs makes the browser save the file under that name`() = runBlocking {
        val key = key()
        store.put(key, byteArrayOf(1), "application/octet-stream")
        val response = fetch(store.signedUrl(key, Instant.now(), downloadAs = "my farm.litematic"))
        assertEquals(200, response.statusCode())
        assertEquals(
            "attachment; filename=\"my_farm.litematic\"",
            response.headers().firstValue("content-disposition").orElse(null),
        )
    }

    @Test
    fun `delete removes the bytes`() = runBlocking {
        val key = key()
        store.put(key, byteArrayOf(1), "image/png")
        store.delete(key)
        assertNull(store.get(key))
        assertEquals(404, fetch(store.signedUrl(key, Instant.now())).statusCode())
    }

    @Test
    fun `deleting a key that holds nothing is not an error`() = runBlocking {
        store.delete(key())
    }
}
