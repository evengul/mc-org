package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Env
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import app.mcorg.domain.Test as TestEnv
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.router.authRouter
import app.mcorg.presentation.utils.getUser
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-406 — the demo gate is deny-by-default in Production and absent in TEST and Local.
 *
 * The probe routes are not app routes on purpose: they stand for a route nobody has told the gate
 * about, which is the case the old method check got wrong. `/probe/create-world` is a
 * state-changing GET, and the tests read the database back rather than trusting the status code.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DemoUserPluginIT : WithUser() {

    /** Surefire reuses one JVM across the database tier, so a leaked Production env poisons later classes (MCO-379). */
    @AfterEach
    fun restoreEnv() {
        AppConfig.env = Local
    }

    private fun ApplicationTestBuilder.probeApp() {
        routing {
            install(AuthPlugin)
            install(DemoUserPlugin)
            route("/auth") { authRouter() }
            get("/probe/read") { call.respondText("read") }
            get("/probe/create-world") {
                val name = call.request.queryParameters["name"]!!
                CreateWorldStep(call.getUser()).process(
                    CreateWorldInput(name, "", MinecraftVersion.fromString("1.21.4"))
                )
                call.respondText("created")
            }
        }
    }

    private fun worldsNamed(name: String): Int = runBlocking {
        (DatabaseSteps.query<String, Int>(
            sql = SafeSQL.select("SELECT count(*) FROM world WHERE name = ?"),
            parameterSetter = { st, n -> st.setString(1, n) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(name) as Result.Success).value
    }

    private fun uniqueName() = "demo-gate-" + UUID.randomUUID().toString().take(8)

    private fun ApplicationTestBuilder.createWorldAs(user: TokenProfile, env: Env, name: String) = runBlocking {
        AppConfig.env = env
        client.get("/probe/create-world?name=$name") { addAuthCookie(this, user) }
    }

    @Test
    fun `a state-changing GET from a demo user in production is refused and writes nothing`() = testApplication {
        probeApp()
        val demo = createExtraUser("demo_user")
        val name = uniqueName()

        val response = createWorldAs(demo, Production, name)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(0, worldsNamed(name))
    }

    @Test
    fun `the same GET from a regular user in production writes, so the probe does write`() = testApplication {
        probeApp()
        val name = uniqueName()

        val response = createWorldAs(createExtraUser(), Production, name)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, worldsNamed(name))
    }

    @Test
    fun `a demo user in production is refused a plain read on a route nobody allowed`() = testApplication {
        probeApp()
        val demo = createExtraUser("demo_user")
        AppConfig.env = Production

        val response = client.get("/probe/read") { addAuthCookie(this, demo) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `a demo user in production can still sign out, and the cookie is cleared`() = testApplication {
        probeApp()
        val demo = createExtraUser("demo_user")
        AppConfig.env = Production
        val client = createClient { followRedirects = false }

        val response = client.get("/auth/sign-out") { addAuthCookie(this, demo) }

        assertEquals(HttpStatusCode.Found, response.status)
        val cleared = response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
            .any { it.startsWith("$AUTH_COOKIE=") }
        assertTrue(cleared, "sign-out should rewrite the auth cookie: ${response.headers.getAll(HttpHeaders.SetCookie)}")
    }

    @Test
    fun `a demo user on a preview (TEST) can still write, since demo sign-in is the preview's only door`() = testApplication {
        probeApp()
        val name = uniqueName()

        val response = createWorldAs(createExtraUser("demo_user"), TestEnv, name)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, worldsNamed(name))
    }

    @Test
    fun `a demo user in Local can still write, since worktree verification drives writes as one`() = testApplication {
        probeApp()
        val name = uniqueName()

        val response = createWorldAs(createExtraUser("demo_user"), Local, name)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, worldsNamed(name))
    }
}
