package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.resources.handleGetPlanFold
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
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
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * An "N more" fold's chips are fetched when it opens, not drawn with the page (MCO-819): the work
 * section's strip and a farm's "Show all" in Collect, against a real plan.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class PlanFoldIT : WithUser() {

    private val version = MinecraftVersion.Release(1, 88, 0)

    /** Thirty one-off blocks to gather, behind one big pile: more than the strip's 24 chips. */
    private val gathered = (1..30).map { Item("minecraft:fold_block_$it", "Fold Block $it (Block)") }

    /** Fourteen things one farm makes, behind one big line: more than a block's 8 chips. */
    private val farmed = (1..14).map { Item("minecraft:fold_drop_$it", "Fold Drop $it (Item)") }

    private val big = Item("minecraft:stone", "Stone (Block)")
    private val bigDrop = Item("minecraft:rotten_flesh", "Rotten Flesh (Item)")
    private val items = gathered + farmed + big + bigDrop

    private var worldId = 0
    private var farmId = 0
    private var projectId = 0

    @BeforeAll
    fun setup() {
        val stored = runBlocking {
            StoreMinecraftDataStep.process(
                ServerData(
                    version = version,
                    items = items,
                    sources = items.map { item ->
                        ResourceSource(
                            type = ResourceSource.SourceType.LootTypes.BLOCK,
                            filename = "blocks/${item.id.substringAfter(':')}.json",
                            producedItems = listOf(item to ResourceQuantity.ItemQuantity(1)),
                        )
                    },
                )
            )
        }
        assertIs<Result.Success<*>>(stored)

        worldId = runBlocking {
            (CreateWorldStep(user).process(CreateWorldInput(name = "PlanFold IT World", description = "test", version = version))
                as Result.Success).value
        }

        farmId = insertProject("Mob farm", "DONE")
        (farmed + bigDrop).forEach { produce(farmId, it, 1_000) }

        projectId = insertProject("Wall", "OPEN")
        need(projectId, big, 50_000)
        gathered.forEach { need(projectId, it, 1) }
        need(projectId, bigDrop, 20_000)
        farmed.forEach { need(projectId, it, 1) }
    }

    @AfterAll
    fun teardown() = runBlocking {
        DatabaseSteps.update<Int>(
            SafeSQL.delete("DELETE FROM world WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
        ).process(worldId)
        Unit
    }

    @Test
    fun `the page leaves a fold's chips out, and opening it brings back the rest`() = testApplication {
        setupRoutes()
        val page = get("/worlds/$worldId/projects/$projectId")

        val folds = Regex("""hx-get="(/worlds/$worldId/projects/$projectId/plan/fold/[^"]+)"""").findAll(page)
            .map { it.groupValues[1] }.toList()
        assertTrue(folds.any { it.endsWith("/fold/strip-gather") }, "the Gather strip folds: $folds")
        assertTrue(folds.any { it.endsWith("/fold/farm-$farmId-all") }, "the farm's block folds: $folds")

        val opened = folds.flatMap { chipIds(get(it)) }
        val all = chipIds(page) + opened

        assertEquals(all.distinct(), all, "no chip is both on the page and in a fold, or in two folds")
        // A few of the one-offs are rows rather than chips (ActivitySectionLayout's lead); those
        // are on the page and in no fold.
        val rows = Regex("""<div[^>]*\bid="(plan-activity-[^"]+)"""").findAll(page).map { it.groupValues[1] }.toSet()
        val expected = (gathered + farmed).map { "plan-activity-${it.id.replace(':', '-')}" }.toSet()
        assertEquals(expected, (all + rows.intersect(expected)).toSet(), "every small job is drawn, once its fold is open")
        assertTrue(rows.intersect(opened.toSet()).isEmpty(), "a fold holds no line the page drew as a row")
        assertTrue(opened.any { "fold_block" in it } && opened.any { "fold_drop" in it }, "both folds hold chips: $opened")
    }

    @Test
    fun `a farm's folded chips keep the farm's role, as the page drew them`() = testApplication {
        setupRoutes()
        val pageChip = Regex("""<button class="small-job[^"]*"[^>]*id="plan-activity-minecraft-fold_drop_[^"]+"[^>]*>""")

        val onPage = pageChip.find(get("/worlds/$worldId/projects/$projectId"))?.value
        val inFold = pageChip.find(get("/worlds/$worldId/projects/$projectId/plan/fold/farm-$farmId-all"))?.value
        assertTrue(onPage != null && inFold != null, "a farmed chip both on the page and in the fold")

        fun shape(tag: String) = tag.replace(Regex("""fold_drop_\d+"""), "fold_drop_N").replace(Regex("""Fold Drop \d+"""), "Fold Drop N")
        assertEquals(shape(onPage), shape(inFold), "a fetched chip is the chip the page would have drawn")
    }

    @Test
    fun `a fold the plan does not have is a 404`() = testApplication {
        setupRoutes()
        listOf("strip-nope", "farm-999999-all", "strip-needs_attention", "farm-$farmId-0").forEach { key ->
            val response = client.get("/worlds/$worldId/projects/$projectId/plan/fold/$key") { addAuthCookie(this) }
            assertEquals(HttpStatusCode.NotFound, response.status, key)
        }
    }

    @Test
    fun `a non-member of the world gets 403`() = testApplication {
        setupRoutes()
        val response = client.get("/worlds/$worldId/projects/$projectId/plan/fold/strip-gather") {
            addAuthCookie(this, createExtraUser())
        }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    private suspend fun ApplicationTestBuilder.get(url: String): String {
        val response = client.get(url) { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status, url)
        return response.bodyAsText()
    }

    private fun chipIds(html: String): List<String> =
        Regex("""<button class="small-job[^"]*"[^>]*\bid="([^"]+)"""").findAll(html).map { it.groupValues[1] }.toList()

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    get { call.handleGetProject() }
                    get("/plan/fold/{key}") { call.handleGetPlanFold() }
                }
            }
        }
    }

    private fun insertProject(name: String, state: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setString(3, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun produce(projectId: Int, item: Item, ratePerHour: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO project_productions (project_id, mode_id, item_id, name, rate_per_hour) VALUES (?, NULL, ?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, ratePerHour)
            }
        ).process(Unit)
    }

    private fun need(projectId: Int, item: Item, required: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, required)
            }
        ).process(Unit)
    }
}
