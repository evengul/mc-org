package app.mcorg.presentation.handler.project

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.pipeline.resources.DemandWrite
import app.mcorg.pipeline.resources.DemandWriteBehind
import app.mcorg.pipeline.resources.Derivation
import app.mcorg.pipeline.resources.GatheringPlanInput
import app.mcorg.pipeline.resources.GenerateGatheringPlanStep
import app.mcorg.pipeline.resources.GetWorldDemandCoverageStep
import app.mcorg.pipeline.resources.commonsteps.SetProgressByItemInput
import app.mcorg.pipeline.resources.commonsteps.SetProgressByItemStep
import app.mcorg.pipeline.resources.handleUpdatePlanProgress
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.pipeline.world.roadmap.GetWorldRoadMapStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.patch
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A progress press stores its project's demand after it has responded (MCO-816), and storing late
 * never leaves a reader with demand that is wrong rather than merely not yet written.
 *
 * Every test holds the press's write back with [HeldDispatcher], looks at the state the response
 * left, and then lets the write land. The guarantees under test are the ones [DemandWriteBehind]
 * names: the project reads as not derived until the write lands, so the roadmap derives it itself;
 * a write that lands after a later press is discarded by MCO-584's compare-and-set; and pressing a
 * line that is not a target writes nothing at all.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ProgressDemandWriteBehindIT : WithUser() {

    private val version = MinecraftVersion.Release(1, 93, 1)
    private val cobblestone = Item("minecraft:cobblestone", "Cobblestone")
    private val furnace = Item("minecraft:furnace", "Furnace")

    private var worldId = 0
    private val held = HeldDispatcher()

    @BeforeAll
    fun setup() {
        val serverData = ServerData(
            version = version,
            items = listOf(cobblestone, furnace),
            sources = listOf(
                ResourceSource(
                    type = ResourceSource.SourceType.LootTypes.BLOCK,
                    filename = "blocks/cobblestone.json",
                    producedItems = listOf(cobblestone to ResourceQuantity.ItemQuantity(1)),
                ),
                ResourceSource(
                    type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPED,
                    filename = "furnace.json",
                    requiredItems = listOf(cobblestone to ResourceQuantity.ItemQuantity(8)),
                    producedItems = listOf(furnace to ResourceQuantity.ItemQuantity(1)),
                ),
            ),
        )
        assertIs<Result.Success<*>>(runBlocking { StoreMinecraftDataStep.process(serverData) })
        CacheManager.invalidateAll()
        worldId = runBlocking {
            (CreateWorldStep(user).process(CreateWorldInput("Write Behind IT World", "test", version)) as Result.Success).value
        }
    }

    @BeforeEach
    fun holdWrites() {
        held.reset()
        DemandWriteBehind.dispatcher = held
    }

    @AfterEach
    fun releaseWrites() {
        held.release()
        runBlocking { DemandWriteBehind.awaitIdle() }
        DemandWriteBehind.dispatcher = Dispatchers.IO
    }

    @Test
    fun `a press responds before its demand is stored, and stores it afterwards`() = testApplication {
        setupRoutes()
        val projectId = derivedProject("Smelter", furnaces = 10)

        press(projectId, furnace, 1)

        assertTrue(held.holding(), "the write is queued, not done")
        assertFalse(hasCurrentState(projectId), "until it lands, the project reads as not derived")
        assertEquals(80, demandQuantity(projectId, cobblestone), "and the previous rows stay readable")

        release()

        assertTrue(hasCurrentState(projectId))
        assertEquals(72, demandQuantity(projectId, cobblestone), "nine furnaces left, eight stone each")
    }

    @Test
    fun `a roadmap opened before the write lands derives the project itself`() = testApplication {
        setupRoutes()
        val projectId = derivedProject("Kiln", furnaces = 10)

        press(projectId, furnace, 1)
        assertTrue(projectId in uncovered(), "the roadmap knows the stored demand is not current")
        loadRoadmap()

        assertEquals(72, demandQuantity(projectId, cobblestone), "the roadmap never draws the old number")

        release()
        assertEquals(72, demandQuantity(projectId, cobblestone))
        assertFalse(projectId in uncovered())
    }

    @Test
    fun `an earlier press's write landing after a later press stores nothing`() {
        val projectId = derivedProject("Forge", furnaces = 10)

        // Two presses whose writes land in the wrong order: the first derives, the second presses
        // and stores, and only then does the first's write arrive.
        setProgress(projectId, furnace, 1)
        val firstWrite = derivedWrite(projectId)

        setProgress(projectId, furnace, 2)
        val secondWrite = derivedWrite(projectId)
        runBlocking { GenerateGatheringPlanStep.store(secondWrite) }
        assertEquals(64, demandQuantity(projectId, cobblestone))

        DemandWriteBehind.store(firstWrite)
        release()

        assertEquals(64, demandQuantity(projectId, cobblestone), "eight furnaces left, not nine")
        assertEquals(secondWrite.fingerprint.value, storedFingerprint(projectId))
    }

    @Test
    fun `pressing a line that is not a target leaves the stored demand current`() = testApplication {
        setupRoutes()
        val projectId = derivedProject("Mason", furnaces = 10)

        press(projectId, cobblestone, 5)

        assertTrue(hasCurrentState(projectId), "nothing the derivation reads changed")
        assertFalse(projectId in uncovered(), "so the roadmap has nothing to re-derive")
        release()
        assertEquals(80, demandQuantity(projectId, cobblestone))
    }

    // ---- fixtures -----------------------------------------------------------------------

    /** Queues every task until [release], then runs them and anything they dispatch on [Dispatchers.IO]. */
    class HeldDispatcher : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()

        @Volatile
        private var released = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (released) Dispatchers.IO.dispatch(context, block) else queue.add(block)
        }

        fun holding(): Boolean = queue.isNotEmpty()

        fun release() {
            released = true
            while (true) queue.poll()?.run() ?: break
        }

        fun reset() {
            released = false
            queue.clear()
        }
    }

    private fun release() {
        held.release()
        runBlocking { DemandWriteBehind.awaitIdle() }
    }

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    patch("/plan/progress") { call.handleUpdatePlanProgress() }
                }
            }
        }
    }

    private suspend fun ApplicationTestBuilder.press(projectId: Int, item: Item, amount: Int) {
        val response = client.patch("/worlds/$worldId/projects/$projectId/plan/progress") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=${item.id}&amount=$amount&required=1000")
        }
        assertEquals(HttpStatusCode.OK, response.status)
    }

    /** A project with [furnaces] furnaces to make, derived and stored as the roadmap would. */
    private fun derivedProject(name: String, furnaces: Int): Int {
        val projectId = runBlocking {
            val created = DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    "INSERT INTO projects (name, world_id, description, location_x, location_y, location_z, location_dimension) " +
                        "VALUES (?, ?, '', 0, 0, 0, 'OVERWORLD') RETURNING id"
                ),
                parameterSetter = { stmt, _ ->
                    stmt.setString(1, name)
                    stmt.setInt(2, worldId)
                },
            ).process(Unit)
            val id = (created as Result.Success).value
            DatabaseSteps.update<Unit>(
                SafeSQL.insert("INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?)"),
                parameterSetter = { stmt, _ ->
                    stmt.setInt(1, id)
                    stmt.setString(2, furnace.id)
                    stmt.setString(3, furnace.name)
                    stmt.setInt(4, furnaces)
                },
            ).process(Unit)
            id
        }
        loadRoadmap()
        assertTrue(hasCurrentState(projectId))
        assertEquals(furnaces * 8L, demandQuantity(projectId, cobblestone))
        return projectId
    }

    private fun derivedWrite(projectId: Int): DemandWrite = runBlocking {
        val derived = GenerateGatheringPlanStep.derive(GatheringPlanInput(projectId, worldId))
        assertNotNull(assertIs<Result.Success<Derivation>>(derived).value.write)
    }

    private fun setProgress(projectId: Int, item: Item, collected: Int) = runBlocking {
        assertIs<Result.Success<*>>(SetProgressByItemStep.process(SetProgressByItemInput(projectId, item.id, collected)))
    }

    private fun loadRoadmap() {
        assertIs<Result.Success<*>>(runBlocking { GetWorldRoadMapStep(worldId).process(Unit) })
    }

    private fun uncovered(): List<Int> = runBlocking {
        (GetWorldDemandCoverageStep(worldId).process(Unit) as Result.Success).value
    }

    private fun storedFingerprint(projectId: Int): String? = runBlocking {
        val result = DatabaseSteps.query<Unit, String?>(
            sql = SafeSQL.select("SELECT fingerprint FROM project_demand_state WHERE project_id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> if (rs.next()) rs.getString("fingerprint") else null },
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun hasCurrentState(projectId: Int): Boolean = storedFingerprint(projectId) != null

    private fun demandQuantity(projectId: Int, item: Item): Long = runBlocking {
        val result = DatabaseSteps.query<Unit, Long>(
            sql = SafeSQL.select("SELECT quantity FROM project_demand WHERE project_id = ? AND item_id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
            },
            resultMapper = { rs -> if (rs.next()) rs.getLong("quantity") else -1 },
        ).process(Unit)
        (result as Result.Success).value
    }
}
