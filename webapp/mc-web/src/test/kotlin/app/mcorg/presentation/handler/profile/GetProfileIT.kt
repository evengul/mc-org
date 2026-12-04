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

    @Test
    fun `Profile is headed by the username and lists each world with counts and role`() = testApplication {
        val client = setup()
        val player = createExtraUser()
        val worldName = "Listed ${System.nanoTime()}"
        runBlocking {
            CreateWorldStep(player).process(
                CreateWorldInput(name = worldName, description = "", version = MinecraftVersion.fromString("1.21.4"))
            )
        }

        val body = client.get("/profile") { addAuthCookie(this, player) }.bodyAsText()

        assertContains(body, player.minecraftUsername)
        assertFalse(body.contains("'s Profile"))
        assertContains(body, ">Your worlds<")
        assertContains(body, worldName)
        assertContains(body, "0 projects · 1 member")
        assertContains(body, ">Owner<")
        assertContains(body, ">Sign out<")
        assertContains(body, ">Sign out on this device<")
        assertFalse(body.contains("Sign out of your account on this device"), "the explaining subtitle is gone")
        val order = listOf(">Your worlds<", ">Sign out on this device<", ">Delete account<").map { body.indexOf(it) }
        assertEquals(order.sorted(), order, "worlds, then sign out, then Delete account last")
    }

    @Test
    fun `A world the player is banned from is not listed and not named in the deletion sentence`() = testApplication {
        val client = setup()
        val owner = createExtraUser()
        val banned = createExtraUser()
        val worldName = "Banned From ${System.nanoTime()}"
        val worldId = runBlocking {
            (CreateWorldStep(owner).process(
                CreateWorldInput(name = worldName, description = "", version = MinecraftVersion.fromString("1.21.4"))
            ) as app.mcorg.pipeline.Result.Success).value
        }
        runBlocking {
            app.mcorg.pipeline.DatabaseSteps.update<Unit>(
                app.mcorg.pipeline.SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
                parameterSetter = { stmt, _ ->
                    stmt.setInt(1, banned.id)
                    stmt.setInt(2, worldId)
                    stmt.setString(3, "banned-${banned.id}")
                    stmt.setInt(4, app.mcorg.domain.model.user.Role.BANNED.level)
                }
            ).process(Unit)
        }

        val body = client.get("/profile") { addAuthCookie(this, banned) }.bodyAsText()

        assertFalse(body.contains(worldName), "a banned world is listed")
        assertContains(body, "You are not in any world yet.")
    }

    @Test
    fun `A user in no world is told so and pointed at Worlds`() = testApplication {
        val client = setup()
        val player = createExtraUser()

        val body = client.get("/profile") { addAuthCookie(this, player) }.bodyAsText()

        assertContains(body, "You are not in any world yet.")
        assertContains(body, "href=\"/worlds\"")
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
