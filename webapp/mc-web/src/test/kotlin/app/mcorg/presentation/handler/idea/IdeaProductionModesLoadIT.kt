package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetIdeaProductionModesStep
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.presentation.plugins.IdeaVisibilityPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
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
import kotlin.test.assertFalse

/**
 * MCO-420 — a design's page reads what it makes like every other part of the page. Most designs
 * make nothing, so a read that failed must not render as the empty section an author would take
 * to mean their rates were never saved.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class IdeaProductionModesLoadIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM ideas"),
                parameterSetter = { _, _ -> }
            ).process(Unit)
        }
    }

    private fun ApplicationTestBuilder.installIdeaRoute(
        loadProductionModes: (Int) -> Step<Unit, AppFailure.DatabaseError, List<IdeaProductionMode>> =
            ::GetIdeaProductionModesStep,
    ) {
        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                install(IdeaVisibilityPlugin)
                get { call.handleGetIdea(loadProductionModes) }
            }
        }
    }

    @Test
    fun `a failed read of what a design makes fails the page`() = testApplication {
        val ideaId = createIdea()
        installIdeaRoute { _ ->
            Step { Result.failure(AppFailure.DatabaseError.ConnectionError) }
        }

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        val body = response.bodyAsText()
        assertFalse(
            "Bamboo farm" in body || "A design" in body,
            "the page must not render as if the design made nothing",
        )
    }

    @Test
    fun `a design that makes nothing renders without a Produces section or an error`() = testApplication {
        val ideaId = createIdea()
        installIdeaRoute()

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "A design")
        assertFalse("idea-detail__productions" in body, "a design with no modes has no Produces section")
    }

    @Test
    fun `a design that makes something renders its Produces section`() = testApplication {
        // The control for the test above: without it, a section that never renders would pass.
        val ideaId = createIdea()
        addMode(ideaId, "minecraft:bamboo", 1200)
        installIdeaRoute()

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "idea-detail__productions")
    }

    private fun addMode(ideaId: Int, itemId: String, ratePerHour: Int) = runBlocking {
        val modeId = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position) VALUES (?, 'Default', 0) RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, ideaId) }
        ).process(Unit) as Result.Success).value

        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, modeId)
                stmt.setString(2, itemId)
                stmt.setInt(3, ratePerHour)
            }
        ).process(Unit)
    }

    private fun createIdea(): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility
                ) VALUES ('Bamboo farm', 'A design', ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, 'PUBLIC')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, IdeaCategory.FARM.name)
                stmt.setString(
                    2,
                    """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""
                )
                stmt.setString(3, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    4,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(5, user.id)
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
