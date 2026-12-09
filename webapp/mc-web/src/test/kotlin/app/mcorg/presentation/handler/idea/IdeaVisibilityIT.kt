package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.pipeline.idea.single.handlePublishIdeaToHub
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaEditorPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.presentation.plugins.IdeaPublisherPlugin
import app.mcorg.presentation.plugins.IdeaVisibilityPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * MCO-291: a private idea is a personal design, and putting one on the community hub is the
 * privileged step — replacing the old role gate on *creating* an idea.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class IdeaVisibilityIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM ideas"),
                parameterSetter = { _, _ -> }
            ).process(Unit)
        }
    }

    private fun ApplicationTestBuilder.installIdeaRoutes() {
        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                install(IdeaVisibilityPlugin)
                get { call.handleGetIdea() }
                route("/public") {
                    install(IdeaEditorPlugin)
                    install(IdeaPublisherPlugin)
                    patch { call.handlePublishIdeaToHub() }
                }
            }
        }
    }

    // --- Reading ---

    @Test
    fun `a stranger gets 404 for someone else's private design`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(IdeaVisibility.PRIVATE, owner)
        installIdeaRoutes()

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        // 404 rather than 403 — "exists but not yours" leaks every private design.
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `the owner can read their own private design`() = testApplication {
        val ideaId = createIdea(IdeaVisibility.PRIVATE, user)
        installIdeaRoutes()

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `anyone can read a public idea`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(IdeaVisibility.PUBLIC, owner)
        installIdeaRoutes()

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    // --- Publishing ---

    @Test
    fun `publishing without the role is forbidden`() = testApplication {
        val ideaId = createIdea(IdeaVisibility.PRIVATE, user)
        installIdeaRoutes()

        val response = client.patch("/designs/$ideaId/public") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
    }

    @Test
    fun `refusals reach the screen as alerts under HTMX`() = testApplication {
        // MCO-158. The publish toggle and the idea fragments are HTMX requests, and htmx swaps a
        // 4xx only when the response names a target; both refusals used to be bare text.
        val mine = createIdea(IdeaVisibility.PRIVATE, user)
        val theirs = createIdea(IdeaVisibility.PRIVATE, createExtraUser())
        installIdeaRoutes()

        val forbidden = client.patch("/designs/$mine/public") { addAuthCookie(this); header("HX-Request", "true") }
        // A non-publisher on someone else's private idea: the visibility gate answers, and the
        // publisher gate behind it must not answer a second time.
        val hidden = client.patch("/designs/$theirs/public") { addAuthCookie(this); header("HX-Request", "true") }

        assertEquals(HttpStatusCode.Forbidden, forbidden.status)
        assertContains(forbidden.bodyAsText(), "hx-swap-oob=\"afterbegin:#alert-container\"")
        assertContains(forbidden.bodyAsText(), "share designs with the community")

        assertEquals(HttpStatusCode.NotFound, hidden.status)
        assertContains(hidden.bodyAsText(), "hx-swap-oob=\"afterbegin:#alert-container\"")
        assertContains(hidden.bodyAsText(), "not-found-error")
    }

    @Test
    fun `the owner with the role can publish to the hub`() = testApplication {
        val publisher = createExtraUser("idea_reviewer")
        val ideaId = createIdea(IdeaVisibility.PRIVATE, publisher)
        installIdeaRoutes()

        val response = client.patch("/designs/$ideaId/public") { addAuthCookie(this, publisher) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(IdeaVisibility.PUBLIC, visibilityOf(ideaId))
    }

    @Test
    fun `the role does not let you publish someone else's design`() = testApplication {
        val owner = createExtraUser()
        val publisher = createExtraUser("idea_reviewer")
        val ideaId = createIdea(IdeaVisibility.PRIVATE, owner)
        installIdeaRoutes()

        // Stopped by the visibility gate before ownership is ever considered.
        val response = client.patch("/designs/$ideaId/public") { addAuthCookie(this, publisher) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
    }

    @Test
    fun `the role does not let you publish someone else's public-hub candidate`() = testApplication {
        // Same check, but on an idea the publisher is allowed to *see* — isolating the ownership
        // rule from the visibility rule.
        val owner = createExtraUser()
        val publisher = createExtraUser("idea_reviewer")
        val ideaId = createIdea(IdeaVisibility.PUBLIC, owner)
        installIdeaRoutes()

        val response = client.patch("/designs/$ideaId/public") { addAuthCookie(this, publisher) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `a design that uses more of an item than it makes cannot be shared, and says why (MCO-452)`() = testApplication {
        val publisher = createExtraUser("idea_reviewer")
        val ideaId = createIdea(IdeaVisibility.PRIVATE, publisher)
        runBlocking {
            val modeId = (DatabaseSteps.update<Int>(
                sql = SafeSQL.insert("INSERT INTO idea_production_modes (idea_id, name, position) VALUES (?, 'Default', 0) RETURNING id"),
                parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            ).process(ideaId) as Result.Success).value
            DatabaseSteps.update<Int>(
                sql = SafeSQL.insert(
                    "INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, 'minecraft:bone_meal', 100)"
                ),
                parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            ).process(modeId)
            DatabaseSteps.update<Int>(
                sql = SafeSQL.insert(
                    "INSERT INTO idea_production_uses (mode_id, item_id, rate_per_hour) VALUES (?, 'minecraft:bone_meal', 2400)"
                ),
                parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            ).process(modeId)
        }
        installIdeaRoutes()

        val response = client.patch("/designs/$ideaId/public") {
            addAuthCookie(this, publisher)
            header("HX-Request", "true")
        }

        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
        assertContains(response.bodyAsText(), SharingNeed.RATES.phrase)
    }

    private fun visibilityOf(ideaId: Int): IdeaVisibility = runBlocking {
        (GetIdeaStep.process(ideaId) as Result.Success).value.visibility
    }

    private fun createIdea(visibility: IdeaVisibility, owner: TokenProfile): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility, source_url
                ) VALUES (?, 'A design', ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, ?, 'https://discord.com/channels/1/2/3')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, "Design ${visibility.name}")
                stmt.setString(2, IdeaCategory.FARM.name)
                stmt.setString(
                    3,
                    """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""
                )
                stmt.setString(4, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    5,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(6, owner.id)
                stmt.setString(7, visibility.name)
            }
        ).process(Unit)
        val ideaId = (result as Result.Success).value
        // A material, so the design meets what sharing needs (MCO-640) and these tests isolate
        // the role, ownership and visibility rules.
        DatabaseSteps.update<Int>(
            sql = SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, 'minecraft:stone', 64)"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
        ).process(ideaId)
        ideaId
    }
}
