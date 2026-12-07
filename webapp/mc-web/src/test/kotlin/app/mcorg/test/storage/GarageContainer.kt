package app.mcorg.test.storage

import app.mcorg.storage.FileStorageConfig
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile

/**
 * A single-node Garage for the database test tier (MCO-776): the same S3 code path production
 * runs against R2, without touching any real bucket.
 *
 * `--single-node --default-bucket` (Garage ≥ 2.3) lays out the cluster and creates the bucket and
 * its key from the three `GARAGE_DEFAULT_*` variables, so the container is usable once port 3900
 * answers. One container per JVM; every test uses fresh random keys, so nothing needs clearing.
 */
object GarageContainer {
    private const val ACCESS_KEY = "GK000000000000000000000000"
    private const val SECRET_KEY = "0000000000000000000000000000000000000000000000000000000000000000"
    private const val BUCKET = "seam-test"

    private val container: GenericContainer<*> by lazy {
        GenericContainer(DockerImageName.parse("dxflrs/garage:v2.6.0"))
            .withCopyFileToContainer(MountableFile.forClasspathResource("garage/garage.toml"), "/etc/garage.toml")
            .withEnv("GARAGE_DEFAULT_ACCESS_KEY", ACCESS_KEY)
            .withEnv("GARAGE_DEFAULT_SECRET_KEY", SECRET_KEY)
            .withEnv("GARAGE_DEFAULT_BUCKET", BUCKET)
            .withCommand("/garage", "server", "--single-node", "--default-bucket")
            .withExposedPorts(3900)
            // Any HTTP answer means the S3 API is up; an anonymous request is refused with 403.
            .waitingFor(Wait.forHttp("/").forPort(3900).forStatusCodeMatching { it in 200..499 })
            .also { it.start() }
    }

    val config: FileStorageConfig
        get() = FileStorageConfig(
            endpoint = "http://${container.host}:${container.getMappedPort(3900)}",
            bucket = BUCKET,
            region = "garage",
            accessKeyId = ACCESS_KEY,
            secretAccessKey = SECRET_KEY,
        )
}
