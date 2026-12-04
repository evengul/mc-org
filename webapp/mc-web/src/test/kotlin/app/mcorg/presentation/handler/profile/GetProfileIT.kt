package app.mcorg.presentation.handler.profile

import app.mcorg.presentation.handler.ProfileHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import kotlinx.coroutines.runBlocking
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class GetProfileIT : WithUser() {

    @Test
    fun `Get profile page`() = testApplication {
        val client = setup()

        val response = client.get("/profile") {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), user.minecraftUsername)
    }

    @Test
    fun `Profile links the admin page for a superadmin`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val body = client.get("/profile") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "href=\"/admin\"")
    }

    @Test
    fun `Profile does not link the admin page for anyone else`() = testApplication {
        val client = setup()

        val body = client.get("/profile") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("href=\"/admin\""), "a plain user's profile links /admin")
    }

    @Test
    fun `Profile ends in Delete account with a sentence naming the worlds that would go`() = testApplication {
        val client = setup()
        val lonely = createExtraUser()
        val worldName = "Lonely ${System.nanoTime()}"
        runBlocking {
            CreateWorldStep(lonely).process(
                CreateWorldInput(name = worldName, description = "", version = MinecraftVersion.fromString("1.21.4"))
            )
        }

        val body = client.get("/profile") { addAuthCookie(this, lonely) }.bodyAsText()

        assertContains(body, ">Delete account<")
        assertContains(body, "Your designs and comments go with it.")
        assertContains(body, "Your world $worldName goes with it, as you are its only member.")
        assertFalse(body.contains("Danger Zone"))
        assertFalse(body.contains("cannot be undone"))
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            with(ProfileHandler()) {
                profileRoutes()
            }
        }
        return createClient {
            followRedirects = false
        }
    }
}
