package app.mcorg.test

import app.mcorg.domain.model.user.MinecraftProfile
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.pipeline.auth.commonsteps.CreateUserIfNotExistsStep
import app.mcorg.presentation.consts.AUTH_COOKIE
import io.ktor.client.request.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.fail
import java.util.*
import java.util.concurrent.ConcurrentHashMap

open class WithUser {
    protected val user: TokenProfile by lazy {
        runBlocking {
            when (val result = CreateUserIfNotExistsStep.process(
                MinecraftProfile(
                    "uuid", "mcname"
                )
            )) {
                is Result.Failure -> fail("Could not create test user: $result")
                is Result.Success -> result.value
            }
        }
    }

    protected fun createExtraUser(vararg roles: String) = runBlocking {
        val createdUser = when (val result = CreateUserIfNotExistsStep.process(
            MinecraftProfile(
                UUID.randomUUID().toString(),
                // 14 characters (a Minecraft name is at most 16) from a UUID: the old 4-digit suffix collided
                // by chance (about 1 in 9000 per pair of users), which flaked invitation-by-username tests.
                "mc" + UUID.randomUUID().toString().replace("-", "").take(12)
            )
        )) {
            is Result.Failure -> fail("Could not create extra test user: $result")
            is Result.Success -> result.value
        }

        roles.forEach { addRole(createdUser.id, it) }

        return@runBlocking createdUser.copy(roles = roles.toList())
    }

    /**
     * Signed tokens by profile. Signing is an RSA private-key operation, and a test class sends
     * dozens of requests as the same handful of users; re-signing for each one showed up in the
     * database tier's profile. Keyed by the whole profile, so a changed role or active world signs anew.
     */
    private val tokens = ConcurrentHashMap<TokenProfile, String>()

    protected fun addAuthCookie(httpRequestBuilder: HttpRequestBuilder, user: TokenProfile = this.user) {
        val jwt = tokens.computeIfAbsent(user) { runBlocking { CreateTokenStep.process(it).getOrNull()!! } }
        httpRequestBuilder.cookie(AUTH_COOKIE, jwt)
    }

    protected fun addRole(userId: Int, role: String) = runBlocking {
        val sql = SafeSQL.insert(
            """
                INSERT INTO global_user_roles (user_id, role) VALUES (?, ?)
            """.trimIndent()
        )
        DatabaseSteps.update<Unit>(
            sql = sql,
            parameterSetter = { statement, _ -> statement.setInt(1, userId); statement.setString(2, role) }
        ).process(Unit)
    }
}
