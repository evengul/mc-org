package app.mcorg.storage

import app.mcorg.logging.redacted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Where the bytes of uploaded files live (MCO-776). Keyed by an opaque key the app derives from a
 * `stored_file.id`; nothing here ever builds a key from user input.
 *
 * The app never serves the bytes itself. Production has one call thread (MCO-602), so a browser
 * reads a file straight from the bucket through [signedUrl], which a page puts in its HTML after
 * its own route has decided the viewer may see it. See documentation/file-storage.md.
 */
interface FileStore {
    suspend fun put(key: String, bytes: ByteArray, contentType: String)

    /** The bytes under [key], or null when there are none. */
    suspend fun get(key: String): ByteArray?

    /** Removes the bytes under [key]. Deleting a key that holds nothing is not an error. */
    suspend fun delete(key: String)

    /**
     * A URL that reads [key] without credentials until it expires.
     *
     * The URL is signed as of the start of the hour [now] falls in, not as of [now], so every
     * render in that hour hands out the same URL and the browser's cache holds across page loads.
     * It stays valid for [SIGNED_URL_LIFETIME] from there: at least an hour after any render.
     *
     * [downloadAs] makes the browser save the file under that name instead of showing it.
     */
    fun signedUrl(key: String, now: Instant, downloadAs: String? = null): String

    companion object {
        val SIGNED_URL_LIFETIME: Duration = Duration.ofHours(2)

        /**
         * How long a browser keeps a file. A cached copy can outlast the URL it came from by up to
         * an hour; it holds bytes the viewer was already allowed to see, so that is harmless.
         */
        const val CACHE_CONTROL = "private, max-age=3600"
    }
}

/**
 * Connection details for an S3-compatible bucket: R2 in production, Garage everywhere else.
 * [region] is `auto` for R2 and `garage` for Garage.
 */
data class FileStorageConfig(
    val endpoint: String,
    val bucket: String,
    val region: String,
    val accessKeyId: String,
    val secretAccessKey: String,
) {
    override fun toString(): String =
        "FileStorageConfig(endpoint=$endpoint, bucket=$bucket, region=$region, " +
            "accessKeyId=${redacted(accessKeyId)}, secretAccessKey=${redacted(secretAccessKey)})"
}

/**
 * [FileStore] over the S3 API. Path-style addressing (`<endpoint>/<bucket>/<key>`), which both R2
 * and Garage accept and which needs no wildcard DNS for a local bucket.
 */
class S3FileStore(private val config: FileStorageConfig) : FileStore {
    private val endpoint = config.endpoint.trimEnd('/')

    private val credentials: AwsCredentialsIdentity =
        AwsBasicCredentials.create(config.accessKeyId, config.secretAccessKey)

    private val client: S3Client = S3Client.builder()
        .endpointOverride(URI.create(endpoint))
        .region(Region.of(config.region))
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(config.accessKeyId, config.secretAccessKey)))
        .forcePathStyle(true)
        // The SDK's default sends a CRC trailer on every upload, which S3-compatible stores have
        // refused in some versions. A checksum only where the operation requires one.
        .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
        .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
        .httpClient(UrlConnectionHttpClient.create())
        .build()

    private val signer = AwsV4HttpSigner.create()

    override suspend fun put(key: String, bytes: ByteArray, contentType: String) {
        withContext(Dispatchers.IO) {
            client.putObject(
                { it.bucket(config.bucket).key(key).contentType(contentType).cacheControl(FileStore.CACHE_CONTROL) },
                RequestBody.fromBytes(bytes),
            )
        }
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            client.getObjectAsBytes { it.bucket(config.bucket).key(key) }.asByteArray()
        } catch (_: NoSuchKeyException) {
            null
        }
    }

    override suspend fun delete(key: String) {
        withContext(Dispatchers.IO) {
            client.deleteObject { it.bucket(config.bucket).key(key) }
        }
    }

    override fun signedUrl(key: String, now: Instant, downloadAs: String?): String {
        val signedAt = now.truncatedTo(ChronoUnit.HOURS)
        val request = SdkHttpRequest.builder()
            .method(SdkHttpMethod.GET)
            .uri(URI.create("$endpoint/${config.bucket}/$key"))
            .apply {
                if (downloadAs != null) {
                    appendRawQueryParameter("response-content-disposition", "attachment; filename=\"${safeFileName(downloadAs)}\"")
                }
            }
            .build()

        val signed = signer.sign { r ->
            r.identity(credentials)
                .request(request)
                .putProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME, "s3")
                .putProperty(AwsV4HttpSigner.REGION_NAME, config.region)
                .putProperty(AwsV4FamilyHttpSigner.AUTH_LOCATION, AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
                .putProperty(AwsV4FamilyHttpSigner.EXPIRATION_DURATION, FileStore.SIGNED_URL_LIFETIME)
                .putProperty(AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED, false)
                .putProperty(AwsV4FamilyHttpSigner.DOUBLE_URL_ENCODE, false)
                .putProperty(AwsV4FamilyHttpSigner.NORMALIZE_PATH, false)
                .putProperty(HttpSigner.SIGNING_CLOCK, Clock.fixed(signedAt, ZoneOffset.UTC))
        }
        return signed.request().uri.toString()
    }

    private companion object {
        /** A name for `Content-Disposition`, reduced to characters that need no quoting or escaping. */
        fun safeFileName(name: String): String =
            name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifEmpty { "file" }
    }
}
