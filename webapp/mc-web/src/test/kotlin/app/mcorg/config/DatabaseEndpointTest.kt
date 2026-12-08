package app.mcorg.config

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** MCO-348. The pool's startup line names the host and whether it is Neon's pooler. */
class DatabaseEndpointTest {
    private val pooled =
        "jdbc:postgresql://ep-withered-truth-a2d65fv7-pooler.eu-central-1.aws.neon.tech/mcorg?sslmode=require"
    private val direct =
        "jdbc:postgresql://ep-withered-truth-a2d65fv7.eu-central-1.aws.neon.tech/mcorg?sslmode=require"

    @Test
    fun `the host of a Neon URL`() =
        assertEquals("ep-withered-truth-a2d65fv7-pooler.eu-central-1.aws.neon.tech", jdbcHost(pooled))

    @Test
    fun `the host keeps its port`() =
        assertEquals("localhost:5432", jdbcHost("jdbc:postgresql://localhost:5432/postgres"))

    @Test
    fun `a host with no path`() = assertEquals("db.example", jdbcHost("jdbc:postgresql://db.example?ssl=true"))

    @Test
    fun `the pooler endpoint is pooled`() = assertTrue(isNeonPooler(jdbcHost(pooled)))

    @Test
    fun `the direct endpoint is direct`() = assertFalse(isNeonPooler(jdbcHost(direct)))

    @Test
    fun `localhost is direct`() = assertFalse(isNeonPooler(jdbcHost("jdbc:postgresql://localhost:5432/postgres")))

    @Test
    fun `-pooler elsewhere in the host is not the endpoint id`() =
        assertFalse(isNeonPooler("ep-x.eu-central-1-pooler.example"))
}
