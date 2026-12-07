package app.mcorg.storage

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A round trip against a real R2 bucket: put, signed GET without credentials, delete. Off unless
 * `SEAM_R2_SMOKE=1`, so neither tier nor CI ever touches a real bucket. Run it by hand, with the
 * keys in your own shell, after creating or rotating a bucket's token:
 *
 * ```
 * SEAM_R2_SMOKE=1 FILE_STORAGE_ENDPOINT=https://<account>.r2.cloudflarestorage.com \
 *   FILE_STORAGE_BUCKET=seam-files FILE_STORAGE_ACCESS_KEY_ID=… FILE_STORAGE_SECRET_ACCESS_KEY=… \
 *   ./webapp/scripts/test.sh -- -pl mc-web -Dtest=R2SmokeTest -Dsurefire.failIfNoSpecifiedTests=false
 * ```
 *
 * It leaves nothing behind: the one object it writes, under `smoke/`, is deleted at the end.
 */
@EnabledIfEnvironmentVariable(named = "SEAM_R2_SMOKE", matches = "1")
class R2SmokeTest {

    private fun env(name: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() } ?: error("$name is not set")

    @Test
    fun `put, read through a signed URL, delete`() = runBlocking {
        val endpoint = env("FILE_STORAGE_ENDPOINT")
        assertTrue(endpoint.contains("r2.cloudflarestorage.com"), "not an R2 endpoint: $endpoint")
        val store = S3FileStore(
            FileStorageConfig(
                endpoint = endpoint,
                bucket = env("FILE_STORAGE_BUCKET"),
                region = System.getenv("FILE_STORAGE_REGION")?.takeIf { it.isNotBlank() } ?: "auto",
                accessKeyId = env("FILE_STORAGE_ACCESS_KEY_ID"),
                secretAccessKey = env("FILE_STORAGE_SECRET_ACCESS_KEY"),
            )
        )
        val key = "smoke/${UUID.randomUUID()}"
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(200 * 1024)
        val http = HttpClient.newHttpClient()

        try {
            val putStart = System.nanoTime()
            store.put(key, bytes, "image/png")
            println("PUT 200 KB: ${(System.nanoTime() - putStart) / 1_000_000} ms")

            val url = store.signedUrl(key, Instant.now())
            repeat(5) { i ->
                val start = System.nanoTime()
                val response = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
                println("signed GET #${i + 1}: ${response.statusCode()} in ${(System.nanoTime() - start) / 1_000_000} ms")
                assertEquals(200, response.statusCode())
                assertContentEquals(bytes, response.body())
                assertEquals("image/png", response.headers().firstValue("content-type").orElse(null))
                assertEquals(FileStore.CACHE_CONTROL, response.headers().firstValue("cache-control").orElse(null))
            }

            val unsigned = http.send(HttpRequest.newBuilder(URI.create(url.substringBefore('?'))).GET().build(), HttpResponse.BodyHandlers.discarding())
            println("unsigned GET: ${unsigned.statusCode()}")
            assertTrue(unsigned.statusCode() in 400..403, "an unsigned read must be refused, got ${unsigned.statusCode()}")
        } finally {
            store.delete(key)
        }
        assertNull(store.get(key))
        println("deleted; bucket is as it was")
    }
}
