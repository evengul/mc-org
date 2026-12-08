package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.DesignFixtures
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.resources.GetIdeaProducersStep
import app.mcorg.pipeline.resources.IdeaProducerInput
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.config.CacheManager
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-774 — a private design shared with a world is readable and importable by that world's
 * members, and by nobody else: not a non-member, not a banned member, not a signed-out visitor.
 *
 * Driven through the real router, so the plugin chain production registers is what is pinned.
 *
 * The cast, fresh per test:
 * - **owner** made the design and owns world *Shared* (the design is shared with it) and *Other*.
 * - **member** is an admin of *Shared* and owns world *Theirs*, which the design is not shared with.
 * - **stranger** is in no world. **banned** has a banned row in *Shared*.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WorldSharedDesignIT : WithUser() {

    private val version = MinecraftVersion.Release(1, 21, 4)

    private lateinit var tag: String
    private lateinit var designName: String
    private lateinit var owner: TokenProfile
    private lateinit var member: TokenProfile
    private lateinit var stranger: TokenProfile
    private lateinit var banned: TokenProfile
    private var shared = 0
    private var other = 0
    private var theirs = 0
    private var design = 0

    @BeforeEach
    fun cast() {
        tag = UUID.randomUUID().toString().take(8)
        designName = "Witch Hut Farm $tag"
        owner = createExtraUser()
        member = createExtraUser()
        stranger = createExtraUser()
        banned = createExtraUser()
        shared = createWorld(owner, "Shared $tag")
        other = createWorld(owner, "Other $tag")
        theirs = createWorld(member, "Theirs $tag")
        addMember(shared, member, Role.ADMIN)
        addMember(shared, banned, Role.BANNED)
        design = DesignFixtures.design(designName, owner.id, visibility = IdeaVisibility.PRIVATE)
        share(design, shared)
        // Role checks are cached by user, world and level, and these rows are written behind
        // the app's back.
        CacheManager.worldMemberRole.invalidateAll()
    }

    // --- Reading ------------------------------------------------------------------------------

    @Test
    fun `a member of the world it is shared with can read it`() = testApplication {
        val response = app().get("/designs/$design") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), designName)
    }

    @Test
    fun `a signed-in non-member gets 404`() = testApplication {
        val response = app().get("/designs/$design") { addAuthCookie(this, stranger) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertFalse(response.bodyAsText().contains(designName))
    }

    @Test
    fun `a signed-out visitor gets 404, not a sign-in redirect`() = testApplication {
        val response = app().get("/designs/$design")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertFalse(response.bodyAsText().contains(designName))
    }

    /** A banned player keeps a world_members row; it is not membership. */
    @Test
    fun `a banned member of the world gets 404`() = testApplication {
        val response = app().get("/designs/$design") { addAuthCookie(this, banned) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `a member who leaves the world loses the design with it`() = testApplication {
        val client = app()
        removeMember(shared, member)
        CacheManager.worldMemberRole.invalidateAll()

        val response = client.get("/designs/$design") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `withdrawing the share closes it to members again`() = testApplication {
        val client = app()

        val withdrawn = client.delete("/designs/$design/shares/$shared") { addAuthCookie(this, owner); hx() }
        val read = client.get("/designs/$design") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.OK, withdrawn.status)
        assertEquals(HttpStatusCode.NotFound, read.status)
    }

    @Test
    fun `deleting the world deletes its shares`() {
        runBlocking {
            DatabaseSteps.update<Int>(SafeSQL.delete("DELETE FROM world WHERE id = ?"), { s, id -> s.setInt(1, id) }).process(shared)
        }

        assertEquals(emptySet(), sharesOf(design))
    }

    // --- The designs page ---------------------------------------------------------------------

    @Test
    fun `it sits on a member's Shared with your worlds shelf, naming the world`() = testApplication {
        val body = app().get("/designs") { addAuthCookie(this, member) }.bodyAsText()

        assertContains(body, "Shared with your worlds")
        assertContains(body, designName)
        assertContains(body, "Shared with Shared $tag")
    }

    @Test
    fun `nobody else sees it on the designs page, and search does not find it`() = testApplication {
        val client = app()

        val strangerPage = client.get("/designs") { addAuthCookie(this, stranger) }.bodyAsText()
        val visitorPage = client.get("/designs").bodyAsText()
        val strangerSearch = client.get("/designs?query=$tag") { addAuthCookie(this, stranger) }.bodyAsText()

        assertFalse(strangerPage.contains(designName), "listed for a non-member")
        assertFalse(strangerPage.contains("Shared with your worlds"), "an empty shelf is drawn")
        assertFalse(visitorPage.contains(designName), "listed signed out")
        assertFalse(strangerSearch.contains(designName), "found by search for a non-member")
    }

    @Test
    fun `its creator's own shelf says which worlds it is shared with`() = testApplication {
        val body = app().get("/designs") { addAuthCookie(this, owner) }.bodyAsText()

        assertContains(body, "design-row__vis--worlds\">Shared with Shared $tag")
        assertFalse(body.contains("Shared with your worlds"), "the creator's own design on the worlds shelf")
    }

    // --- Sharing and withdrawing --------------------------------------------------------------

    @Test
    fun `the creator can share with another world of theirs and withdraw it`() = testApplication {
        val client = app()

        val shareResponse = client.put("/designs/$design/shares/$other") { addAuthCookie(this, owner); hx() }
        assertEquals(HttpStatusCode.OK, shareResponse.status)
        assertEquals(setOf(shared, other), sharesOf(design))
        assertContains(shareResponse.bodyAsText(), "Stop sharing with Other $tag")

        val again = client.put("/designs/$design/shares/$other") { addAuthCookie(this, owner); hx() }
        assertEquals(HttpStatusCode.OK, again.status, "sharing twice is not an error")

        val withdraw = client.delete("/designs/$design/shares/$other") { addAuthCookie(this, owner); hx() }
        assertEquals(HttpStatusCode.OK, withdraw.status)
        assertEquals(setOf(shared), sharesOf(design))
    }

    @Test
    fun `the creator cannot share with a world they are not in`() = testApplication {
        val response = app().put("/designs/$design/shares/$theirs") { addAuthCookie(this, owner); hx() }

        // The row first: the insert re-checks membership, so it holds even past the plugin.
        assertEquals(setOf(shared), sharesOf(design))
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `a member who can read it cannot share it onward or withdraw it`() = testApplication {
        val client = app()

        val onward = client.put("/designs/$design/shares/$theirs") { addAuthCookie(this, member); hx() }
        val withdraw = client.delete("/designs/$design/shares/$shared") { addAuthCookie(this, member); hx() }

        assertEquals(HttpStatusCode.Forbidden, onward.status)
        assertEquals(HttpStatusCode.Forbidden, withdraw.status)
        assertEquals(setOf(shared), sharesOf(design))
    }

    @Test
    fun `a stranger's share request is a 404, not a 403`() = testApplication {
        val response = app().put("/designs/$design/shares/$shared") { addAuthCookie(this, stranger); hx() }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `a creator who left the world can still withdraw its share`() = testApplication {
        val client = app()
        share(design, theirs)
        // The owner was never in Theirs; the row stands for a share made before leaving.

        val response = client.delete("/designs/$design/shares/$theirs") { addAuthCookie(this, owner); hx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(setOf(shared), sharesOf(design))
    }

    @Test
    fun `the creator's design page lists their worlds with the action each needs`() = testApplication {
        val body = app().get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText()

        assertContains(body, "Stop sharing with Shared $tag")
        assertContains(body, "Share with Other $tag")
        assertContains(body, "Shared with Shared $tag")
    }

    @Test
    fun `a member's design page offers no sharing controls`() = testApplication {
        val body = app().get("/designs/$design") { addAuthCookie(this, member) }.bodyAsText()

        assertFalse(body.contains("design-world-shares"), "sharing controls drawn for a reader")
    }

    // --- Importing ----------------------------------------------------------------------------

    @Test
    fun `a member may import it into the world it is shared with`() = testApplication {
        val response = app().get("/designs/$design/import/review?worldId=$shared") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `a member may not import it into another world they run`() = testApplication {
        val response = app().get("/designs/$design/import/review?worldId=$theirs") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `the design page offers a member only the worlds it is shared with`() = testApplication {
        val body = app().get("/designs/$design") { addAuthCookie(this, member) }.bodyAsText()

        assertContains(body, "value=\"$shared\"")
        assertFalse(body.contains("value=\"$theirs\""), "a world the import would refuse is offered")
        assertContains(body, "Lists the worlds you run that it is shared with")
    }

    @Test
    fun `its creator may import it into any world they run`() = testApplication {
        val response = app().get("/designs/$design/import/review?worldId=$other") { addAuthCookie(this, owner) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    // --- A project imported from it -----------------------------------------------------------

    @Test
    fun `a project imported from it in the shared world carries the share, and loses it on withdrawal`() {
        val project = createProjectFromIdea(shared, design)

        assertTrue(importedIdeaShared(project))

        runBlocking {
            DatabaseSteps.update<Unit>(
                SafeSQL.delete("DELETE FROM idea_shares WHERE idea_id = ? AND world_id = ?"),
                { s, _ -> s.setInt(1, design); s.setInt(2, shared) },
            ).process(Unit)
        }
        assertFalse(importedIdeaShared(project))
    }

    @Test
    fun `a project imported from it shows members the link to the design`() = testApplication {
        val project = createProjectFromIdea(shared, design)

        val body = app().get("/worlds/$shared/projects/$project") { addAuthCookie(this, member) }.bodyAsText()

        assertContains(body, "href=\"/designs/$design\"")
    }

    @Test
    fun `a project imported into a world it is not shared with carries no share`() {
        val project = createProjectFromIdea(theirs, design)

        assertFalse(importedIdeaShared(project))
    }

    // --- Farm suggestions ---------------------------------------------------------------------

    @Test
    fun `it is suggested in the world it is shared with and not in the member's other world`() {
        DesignFixtures.mode(design, "Default", 0, mapOf("minecraft:redstone" to 1000))

        fun producers(worldId: Int) = runBlocking {
            (GetIdeaProducersStep.process(
                IdeaProducerInput(listOf("minecraft:redstone"), viewerId = member.id, worldId = worldId, worldVersion = version)
            ) as Result.Success).value.map { it.ideaId }
        }

        assertTrue(design in producers(shared))
        assertFalse(design in producers(theirs))
    }

    // --- Helpers ------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app(): HttpClient {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        return createClient { followRedirects = false }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.hx() = header("HX-Request", "true")

    private fun createWorld(by: TokenProfile, name: String): Int = runBlocking {
        (CreateWorldStep(by).process(CreateWorldInput(name = name, description = "test", version = version)) as Result.Success).value
    }

    private fun addMember(worldId: Int, who: TokenProfile, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
            { s, _ -> s.setInt(1, who.id); s.setInt(2, worldId); s.setString(3, who.minecraftUsername); s.setInt(4, role.level) },
        ).process(Unit)
    }

    private fun removeMember(worldId: Int, who: TokenProfile) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.delete("DELETE FROM world_members WHERE user_id = ? AND world_id = ?"),
            { s, _ -> s.setInt(1, who.id); s.setInt(2, worldId) },
        ).process(Unit)
    }

    private fun share(ideaId: Int, worldId: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO idea_shares (idea_id, world_id) VALUES (?, ?)"),
            { s, _ -> s.setInt(1, ideaId); s.setInt(2, worldId) },
        ).process(Unit)
    }

    private fun sharesOf(ideaId: Int): Set<Int> = runBlocking {
        (DatabaseSteps.query<Int, Set<Int>>(
            SafeSQL.select("SELECT world_id FROM idea_shares WHERE idea_id = ?"),
            { s, id -> s.setInt(1, id) },
            { rs -> buildSet { while (rs.next()) add(rs.getInt(1)) } },
        ).process(ideaId) as Result.Success).value
    }

    private fun createProjectFromIdea(worldId: Int, ideaId: Int): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension, project_idea_id) " +
                    "VALUES (?, ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD', ?) RETURNING id"
            ),
            { s, _ -> s.setString(1, "From design $tag"); s.setInt(2, worldId); s.setInt(3, ideaId) },
        ).process(Unit) as Result.Success).value
    }

    private fun importedIdeaShared(projectId: Int): Boolean = runBlocking {
        (GetProjectByIdStep.process(projectId) as Result.Success).value.importedFromIdea!!.sharedWithWorld
    }
}
