package app.mcorg.pipeline.auth

import app.mcorg.pipeline.auth.commonsteps.AUTH_TIME_CLAIM
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.presentation.security.SessionPolicy
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import app.mcorg.test.fixtures.TestDataFactory
import app.mcorg.pipeline.TestUtils
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.security.JwtHelper
import com.auth0.jwt.JWT
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

/**
 * Comprehensive test suite for CreateTokenStep covering JWT token creation.
 * Tests the complete TokenProfile-to-JWT conversion pipeline including validation and error scenarios.
 */
class CreateTokenStepTest {

    @Test
    fun `should successfully create JWT token with valid TokenProfile`() {
        // Arrange
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 123,
            uuid = "550e8400-e29b-41d4-a716-446655440000",
            minecraftUsername = "TestPlayer",
            displayName = "Test User",
            roles = listOf("member")
        )

        // Act
        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        // Assert
        assertNotNull(result)
        assertTrue(result.isNotBlank(), "JWT token should not be blank")

        // Verify JWT structure
        val decodedJWT = JWT.decode(result)
        assertEquals(ISSUER, decodedJWT.issuer)
        assertEquals(JwtHelper.AUDIENCE, decodedJWT.audience.first())
        assertEquals(123, decodedJWT.getClaim("sub").asInt())
        assertEquals("TestPlayer", decodedJWT.getClaim("minecraft_username").asString())
        assertEquals("550e8400-e29b-41d4-a716-446655440000", decodedJWT.getClaim("minecraft_uuid").asString())
        assertEquals("Test User", decodedJWT.getClaim("display_name").asString())
        assertEquals(listOf("member"), decodedJWT.getClaim("roles").asList(String::class.java))
        assertNotNull(decodedJWT.expiresAt)
    }

    @Test
    fun `should create valid JWT token with empty roles list`() {
        // Arrange
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 456,
            roles = emptyList()
        )

        // Act
        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        // Assert
        val decodedJWT = JWT.decode(result)
        assertEquals(456, decodedJWT.getClaim("sub").asInt())
        assertEquals(emptyList<String>(), decodedJWT.getClaim("roles").asList(String::class.java))
    }

    @Test
    fun `should create valid JWT token with multiple roles`() {
        // Arrange
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 789,
            roles = listOf("admin", "moderator", "premium")
        )
        // Act
        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        // Assert
        val decodedJWT = JWT.decode(result)
        assertEquals(789, decodedJWT.getClaim("sub").asInt())
        assertEquals(listOf("admin", "moderator", "premium"), decodedJWT.getClaim("roles").asList(String::class.java))
    }

    @Test
    fun `should create JWT token with special characters in display name`() {
        // Arrange
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 101,
            displayName = "Test User @#$%^&*()",
            minecraftUsername = "Player_123"
        )

        // Act
        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        // Assert
        val decodedJWT = JWT.decode(result)
        assertEquals("Test User @#$%^&*()", decodedJWT.getClaim("display_name").asString())
        assertEquals("Player_123", decodedJWT.getClaim("minecraft_username").asString())
    }

    @Test
    fun `should create JWT token with activeWorldId claim when present`() {
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 200,
            activeWorldId = 42
        )

        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        val decodedJWT = JWT.decode(result)
        assertEquals(42, decodedJWT.getClaim("active_world_id").asInt())
    }

    @Test
    fun `should create JWT token without activeWorldId claim when null`() {
        val tokenProfile = TestDataFactory.createTestTokenProfile(
            id = 201,
            activeWorldId = null
        )

        val result = TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile)

        val decodedJWT = JWT.decode(result)
        assertTrue(decodedJWT.getClaim("active_world_id").isMissing, "active_world_id claim should be absent")
    }

    @Test
    fun `a fresh sign-in expires after the idle timeout and records when it happened`() {
        val tokenProfile = TestDataFactory.createTestTokenProfile()
        val before = Instant.now().truncatedTo(ChronoUnit.SECONDS)

        val decoded = JWT.decode(TestUtils.executeAndAssertSuccess(CreateTokenStep, tokenProfile))
        val after = Instant.now()

        val issuedAt = decoded.issuedAtAsInstant
        assertTrue(!issuedAt.isBefore(before) && !issuedAt.isAfter(after), "iat is now")
        assertEquals(issuedAt, decoded.getClaim(AUTH_TIME_CLAIM).asDate().toInstant(), "a sign-in's auth_time is its iat")
        assertEquals(issuedAt.plus(SessionPolicy.IDLE_TIMEOUT), decoded.expiresAtAsInstant)
    }

    @Test
    fun `a re-mint keeps auth_time and never expires past the absolute cap`() {
        val now = Instant.parse("2026-12-08T12:00:00Z")
        val authTime = now.minus(Duration.ofDays(29))

        val minted = CreateTokenStep.mint(TestDataFactory.createTestTokenProfile(), authTime, now).getOrNull()!!
        val decoded = JWT.decode(minted.token)

        assertEquals(authTime, decoded.getClaim(AUTH_TIME_CLAIM).asDate().toInstant())
        assertEquals(now, decoded.issuedAtAsInstant)
        assertEquals(authTime.plus(SessionPolicy.ABSOLUTE_CAP), decoded.expiresAtAsInstant, "one day left, not seven")
        assertEquals(decoded.expiresAtAsInstant, minted.expiresAt, "the cookie expires with the token")
    }
}
