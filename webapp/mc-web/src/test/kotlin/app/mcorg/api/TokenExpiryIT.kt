package app.mcorg.api

import app.mcorg.config.Database
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every bearer token has a lifetime, and use slides it (MCO-273, MCO-556).
 *
 * The properties that matter are the ones that fail silently: a token past its lifetime must open
 * nothing, an install in use must never reach its lifetime, and the bump must not bring a dead
 * token back. Expiry is set by hand here rather than waited for: the lifetime is a quarter.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class TokenExpiryIT : WithUser() {

    private val lifetime: Duration = Duration.ofDays(ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS.toLong())

    // ── Player tokens (MCO-273) ────────────────────────────────────────────────

    @Test
    fun `a player token is minted with the idle lifetime`() {
        val token = issuePlayerToken()
        assertAboutLifetimeFromNow(expiresAt(TokenTable.API, token))
    }

    @Test
    fun `a player token past its lifetime is refused`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val token = issuePlayerToken()
        assertEquals(HttpStatusCode.OK, worlds(token).status, "live before it is aged")

        setExpiresAt(TokenTable.API, token, Instant.now().minusSeconds(60))

        val response = worlds(token)
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertTrue(response.bodyAsText().contains("invalid_token"), "the mod re-links on this code")
    }

    @Test
    fun `using a player token slides its expiry`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val token = issuePlayerToken()
        setExpiresAt(TokenTable.API, token, Instant.now().plus(Duration.ofDays(1)))

        assertEquals(HttpStatusCode.OK, worlds(token).status)

        assertAboutLifetimeFromNow(expiresAt(TokenTable.API, token))
    }

    @Test
    fun `the bump does not resurrect an expired player token`() {
        val token = issuePlayerToken()
        val past = Instant.now().minusSeconds(60)
        setExpiresAt(TokenTable.API, token, past)

        runBlocking { TouchApiTokenStep.process(ApiCrypto.sha256Hex(token)) }

        assertTrue(expiresAt(TokenTable.API, token) < Instant.now(), "an expired token stays expired")
    }

    // ── Reporter tokens (MCO-556) ──────────────────────────────────────────────

    @Test
    fun `a reporter token is minted with the idle lifetime`() {
        val worldId = createWorld("expiry-reporter-mint")
        val minted = runBlocking {
            CreateReporterTokenStep.process(
                CreateReporterTokenInput(worldId, ApiCrypto.sha256Hex(ApiCrypto.newToken()), "srv", user.id)
            ) as Result.Success
        }.value
        assertAboutLifetimeFromNow(minted.expiresAt)
    }

    @Test
    fun `a reporter mint from the previous build still works during the deploy window`() {
        // prod.yml migrates before it releases the image, and the previous build's mint leaves
        // expires_at out. The column's DEFAULT is what keeps "Generate token" working meanwhile.
        val worldId = createWorld("expiry-reporter-old-mint")
        val token = ApiCrypto.newToken()
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "INSERT INTO reporter_token (world_id, token_hash, name, created_by) VALUES (?, ?, ?, ?)"
            ).use { st ->
                st.setInt(1, worldId)
                st.setString(2, ApiCrypto.sha256Hex(token))
                st.setString(3, "old build")
                st.setInt(4, user.id)
                assertEquals(1, st.executeUpdate())
            }
        }
        assertAboutLifetimeFromNow(expiresAt(TokenTable.REPORTER, token))
    }

    @Test
    fun `a reporter token past its lifetime opens neither reporter endpoint`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("expiry-reporter-dead")
        val token = mintReporterToken(worldId)
        assertEquals(HttpStatusCode.OK, reporterTags(token).status, "live before it is aged")
        assertEquals(HttpStatusCode.OK, emptyPush(token).status, "live before it is aged")

        setExpiresAt(TokenTable.REPORTER, token, Instant.now().minusSeconds(60))

        assertEquals(HttpStatusCode.Unauthorized, reporterTags(token).status)
        assertEquals(HttpStatusCode.Unauthorized, emptyPush(token).status)
    }

    @Test
    fun `a reporter's push slides its expiry`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("expiry-reporter-slide")
        val token = mintReporterToken(worldId)
        setExpiresAt(TokenTable.REPORTER, token, Instant.now().plus(Duration.ofDays(1)))

        // An empty push is the reporter's heartbeat; that is what keeps a quiet server alive.
        assertEquals(HttpStatusCode.OK, emptyPush(token).status)

        assertAboutLifetimeFromNow(expiresAt(TokenTable.REPORTER, token))
    }

    @Test
    fun `reading tags alone does not slide a reporter's expiry`() = testApplication {
        // The slide rides on the push, which is the heartbeat. Pinned so that moving it is a
        // decision: a reporter that only reads would otherwise live forever without reporting.
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("expiry-reporter-read")
        val token = mintReporterToken(worldId)
        val soon = Instant.now().plus(Duration.ofDays(1))
        setExpiresAt(TokenTable.REPORTER, token, soon)

        assertEquals(HttpStatusCode.OK, reporterTags(token).status)

        assertTrue(expiresAt(TokenTable.REPORTER, token) < Instant.now().plus(Duration.ofDays(2)))
    }

    @Test
    fun `an expired reporter token leaves the world's live list`() {
        val worldId = createWorld("expiry-reporter-list")
        val live = mintReporterToken(worldId)
        val dead = mintReporterToken(worldId)
        setExpiresAt(TokenTable.REPORTER, dead, Instant.now().minusSeconds(60))

        val listed = runBlocking { ListReporterTokensStep.process(worldId) as Result.Success }.value

        assertEquals(1, listed.size, "only the live token is listed")
        assertEquals(expiresAt(TokenTable.REPORTER, live).epochSecond, listed.single().expiresAt.epochSecond)
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private fun assertAboutLifetimeFromNow(expiresAt: Instant) {
        val expected = Instant.now().plus(lifetime)
        val drift = Duration.between(expiresAt, expected).abs()
        assertTrue(drift < Duration.ofMinutes(5), "expected about $expected, was $expiresAt")
    }

    private suspend fun ApplicationTestBuilder.worlds(token: String): HttpResponse =
        client.get("/api/v1/worlds") { header("Authorization", "Bearer $token") }

    private suspend fun ApplicationTestBuilder.reporterTags(token: String): HttpResponse =
        client.get("/api/v1/reporter/tags") { header("Authorization", "Bearer $token") }

    private suspend fun ApplicationTestBuilder.emptyPush(token: String): HttpResponse =
        client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"swept_at":"2026-09-08T10:00:00Z","containers":[]}""")
        }

    private fun issuePlayerToken(): String = runBlocking {
        val token = ApiCrypto.newToken()
        CreateApiTokenStep.process(CreateApiTokenInput(user.id, ApiCrypto.sha256Hex(token), "test"))
        token
    }

    private fun mintReporterToken(worldId: Int): String = runBlocking {
        val token = ApiCrypto.newToken()
        CreateReporterTokenStep.process(
            CreateReporterTokenInput(worldId, ApiCrypto.sha256Hex(token), "test reporter", user.id)
        )
        token
    }

    private fun createWorld(name: String): Int = runBlocking {
        (CreateWorldStep(user).process(
            CreateWorldInput("$name-${System.nanoTime()}", "test", MinecraftVersion.fromString("1.21.4"))
        ) as Result.Success).value
    }

    private enum class TokenTable(val update: String, val select: String) {
        API(
            "UPDATE api_token SET expires_at = ? WHERE token_hash = ?",
            "SELECT expires_at FROM api_token WHERE token_hash = ?",
        ),
        REPORTER(
            "UPDATE reporter_token SET expires_at = ? WHERE token_hash = ?",
            "SELECT expires_at FROM reporter_token WHERE token_hash = ?",
        ),
    }

    private fun setExpiresAt(table: TokenTable, token: String, at: Instant) {
        Database.getConnection().use { conn ->
            conn.prepareStatement(table.update).use { st ->
                st.setObject(1, OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                st.setString(2, ApiCrypto.sha256Hex(token))
                assertEquals(1, st.executeUpdate())
            }
        }
    }

    private fun expiresAt(table: TokenTable, token: String): Instant =
        Database.getConnection().use { conn ->
            conn.prepareStatement(table.select).use { st ->
                st.setString(1, ApiCrypto.sha256Hex(token))
                st.executeQuery().use { rs ->
                    check(rs.next()) { "no ${table.name} token row" }
                    rs.getTimestamp("expires_at").toInstant()
                }
            }
        }
}
