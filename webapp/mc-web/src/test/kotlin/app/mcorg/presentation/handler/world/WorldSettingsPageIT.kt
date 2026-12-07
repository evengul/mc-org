package app.mcorg.presentation.handler.world

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.pipeline.world.commonsteps.GetWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * World settings as MCO-731 draws it: an index of the sections, one Save for General, and members
 * and invitations in one section.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WorldSettingsPageIT : WithUser() {

    // ---- the page ----------------------------------------------------------------------

    @Test
    fun `the owner's page has the index, five sections and Delete world last`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()

        val body = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()

        listOf("general", "members", "discord", "server", "delete").forEach {
            assertContains(body, "data-settings-index-link=\"$it\"")
            assertContains(body, "id=\"$it\"")
        }
        val order = listOf("id=\"general\"", "id=\"members\"", "id=\"discord\"", "id=\"server\"", "id=\"delete\"")
            .map { body.indexOf(it) }
        assertEquals(order.sorted(), order, "sections are in the page's order")
        assertContains(body, ">Delete world<")
    }

    @Test
    fun `an admin's index has no Delete world`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        val admin = createExtraUser()
        addWorldMember(admin.id, worldId, Role.ADMIN)

        val body = client.get("/worlds/$worldId/settings") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "data-settings-index-link=\"server\"")
        assertFalse(body.contains("data-settings-index-link=\"delete\""))
    }

    @Test
    fun `nothing saves on a keystroke and nothing is a letter avatar`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()

        val body = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("input changed"), "a field still triggers on input")
        assertFalse(body.contains("class=\"avatar"), "a letter avatar is still drawn")
        assertContains(body, "data-dirty-flag")
        assertContains(body, ">Unsaved changes<")
        assertContains(body, ">Save<")
        assertFalse(body.contains("Pending ("), "the Pending/History pills are gone")
    }

    // ---- General: one Save -------------------------------------------------------------

    @Test
    fun `Save writes every General field with one request and answers Saved`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()

        val response = client.patch("/worlds/$worldId/settings/general") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=Renamed+World&description=Now+described&farmScaleThreshold=5000&preferredWoodSpecies=oak")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Saved")
        assertContains(body, "value=\"Renamed World\"")
        val world = storedWorld(worldId)
        assertEquals("Renamed World", world.name)
        assertEquals("Now described", world.description)
        assertEquals(5000, world.farmScaleThreshold)
        assertEquals("oak", world.preferredWoodSpecies)
    }

    /** MCO-484, D2: both kinds of duper are suggested until a box is unticked, and an unticked box is not posted. */
    @Test
    fun `Designs Seam suggests starts with both boxes ticked, and Save stores what is ticked`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        assertTrue(storedWorld(worldId).suggestTntDupers)
        assertTrue(storedWorld(worldId).suggestBlockDupers)

        val response = client.patch("/worlds/$worldId/settings/general") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=Settings+World&description=&farmScaleThreshold=1728&preferredWoodSpecies=&suggestTntDupers=on")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Designs Seam suggests")
        assertTrue(Regex("""<input[^>]*name="suggestTntDupers"[^>]*checked""").containsMatchIn(body))
        assertFalse(Regex("""<input[^>]*name="suggestBlockDupers"[^>]*checked""").containsMatchIn(body))
        val world = storedWorld(worldId)
        assertTrue(world.suggestTntDupers)
        assertFalse(world.suggestBlockDupers)
    }

    @Test
    fun `Save reports every wrong field at once and writes none of them`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        val before = storedWorld(worldId)

        val response = client.patch("/worlds/$worldId/settings/general") {
            addAuthCookie(this)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=ab&description=fine&farmScaleThreshold=0&preferredWoodSpecies=")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "data-error-for='name'")
        assertContains(body, "data-error-for='farmScaleThreshold'")
        val after = storedWorld(worldId)
        assertEquals(before.name, after.name)
        assertEquals(before.description, after.description)
        assertEquals(before.farmScaleThreshold, after.farmScaleThreshold)
    }

    @Test
    fun `a member without admin rights cannot Save`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        val member = createExtraUser()
        addWorldMember(member.id, worldId, Role.MEMBER)

        val response = client.patch("/worlds/$worldId/settings/general") {
            addAuthCookie(this, member)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=Hijacked&description=&farmScaleThreshold=100&preferredWoodSpecies=")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("Settings World", storedWorld(worldId).name)
    }

    // ---- Members and invitations -------------------------------------------------------

    @Test
    fun `a sent invitation is a row among the members and cancelling it moves it into the history count`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        val invitee = createExtraUser()

        val sent = client.post("/worlds/$worldId/settings/members/invitations") {
            addAuthCookie(this)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("toUsername=${invitee.minecraftUsername}&role=MEMBER")
        }
        assertEquals(HttpStatusCode.OK, sent.status)
        val row = sent.bodyAsText()
        assertContains(row, "person-row")
        assertContains(row, invitee.minecraftUsername)
        assertContains(row, "Member · invited just now · runs out in")
        assertContains(row, "Cancel invitation")
        val inviteId = Regex("""id="invite-(\d+)"""").find(row)!!.groupValues[1]

        val page = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, "id=\"invite-$inviteId\"")
        assertContains(page, "No past invitations")

        val cancelled = client.delete("/worlds/$worldId/settings/members/invitations/$inviteId") {
            addAuthCookie(this)
            header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, cancelled.status)
        assertContains(cancelled.bodyAsText(), "1 past invitation")

        val after = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()
        assertFalse(after.contains("id=\"invite-$inviteId\""), "a cancelled invitation is no longer a row")
        assertContains(after, "1 past invitation")

        val history = client.get("/worlds/$worldId/settings?status=history") {
            addAuthCookie(this)
            header("HX-Request", "true")
        }.bodyAsText()
        assertContains(history, invitee.minecraftUsername)
        assertContains(history, "Cancelled")
    }

    @Test
    fun `a role change answers Saved and a member row has no avatar`() = testApplication {
        val client = setupRoutes()
        val worldId = createWorld()
        val member = createExtraUser()
        addWorldMember(member.id, worldId, Role.MEMBER)

        val page = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, "id=\"member-${member.id}-role-status\"")
        assertContains(page, "You · joined")
        assertContains(page, "Joined ")

        val response = client.patch("/worlds/$worldId/settings/members/${member.id}/role") {
            addAuthCookie(this)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("role=ADMIN")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("Saved", response.bodyAsText())
    }

    // ---- fixtures ----------------------------------------------------------------------

    private fun ApplicationTestBuilder.setupRoutes(): HttpClient {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
        return createClient { followRedirects = false }
    }

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = "Settings World", description = "", version = MinecraftVersion.fromString("1.21.4"))
        )
        (result as Result.Success).value
    }

    private fun storedWorld(worldId: Int): World = runBlocking {
        (GetWorldStep.process(worldId) as Result.Success).value
    }

    private fun addWorldMember(userId: Int, worldId: Int, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, userId)
                stmt.setInt(2, worldId)
                stmt.setString(3, "member-$userId")
                stmt.setInt(4, role.level)
            }
        ).process(Unit)
        CacheManager.onMemberAdded(userId, worldId)
        CacheManager.worldMemberRole.asMap().keys
            .filter { it.startsWith("$userId:$worldId:") }
            .forEach { CacheManager.worldMemberRole.invalidate(it) }
    }
}
