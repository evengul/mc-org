package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.config.Database
import app.mcorg.config.DatabaseConnectionProvider
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.configureRequestCost
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

/**
 * MCO-815: a mutation on the project page derives the plan at most once. A derivation is about
 * eight statements before any engine work, so a second one is a second round of reads that tells
 * the request nothing new.
 *
 * Counted from `Server-Timing`'s `derive` desc, which counts calls into
 * `GenerateGatheringPlanStep.derive` (MCO-635). Unlike the statement count, the derivation count
 * does not depend on which caches an earlier test class warmed, so it is pinned exactly.
 *
 * The world runs on a small fake version, seeded below, so the plan is real: an open tag for the
 * tag answer to resolve, and a recipe for the pin to override. Without a graph the tag route
 * returns before it ever reaches the plan, and its count would read 1 whatever the code did.
 *
 * MCO-822: the routes that draw the planner region, and the roadmap, read the `world` row once. It
 * was read up to five times a request, a column at a time. Counted from the SQL each request
 * prepares, through a provider that records it, because `Server-Timing` counts statements, not tables.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class MutationDerivationCountIT : WithUser() {

    /** Unique per class, so the in-memory graph cache never collides with another class. */
    private val fakeVersion = "815.0.0"
    private val fuelTag = "#test815:fuel"

    /** Two ways to get a lantern, so a pin overrides a real choice. */
    private val lanternSources = listOf("minecraft:block:blocks/lantern.json", "minecraft:block:blocks/lantern_alt.json")

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        runBlocking { seedFakeGraph(fakeVersion) }
        worldId = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "MCO-815 IT", description = "", version = MinecraftVersion.fromString(fakeVersion))
            ) as Result.Success).value
        }
    }

    @Test
    fun `a pin derives the plan once and records the planner's own pick`() = testApplication {
        val client = setupRoutes()

        // Pin each of the two sources on its own project. What the planner picks with no pin does
        // not depend on which source the user pinned, so both rows must record the same pick —
        // and a pick read from a plan that still held the pin would differ between them.
        val picks = lanternSources.map { sourceKey ->
            val pid = projectWanting("minecraft:lantern", "Lantern")
            val response = client.submitForm(
                url = "/worlds/$worldId/projects/$pid/plan/chain/minecraft:lantern/pin",
                formParameters = Parameters.build {
                    append("node", "minecraft:lantern")
                    append("sourceKey", sourceKey)
                },
            ) { addAuthCookie(this) }
            assertOneDerivation(response)
            plannerPick(pid, "minecraft:lantern")
        }

        assertNotNull(picks.first(), "the pin records what the planner picked")
        assertEquals(picks.first(), picks.last(), "the planner's pick is independent of the pin: $picks")
    }

    @Test
    fun `a tag answer derives the plan once and still records the recommendation`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()

        val response = client.submitForm(
            url = "/worlds/$worldId/projects/$pid/plan/chain/%23test815:fuel/tag",
            formParameters = Parameters.build {
                append("node", fuelTag)
                append("memberItemId", "minecraft:charcoal")
            },
        ) { addAuthCookie(this) }

        assertOneDerivation(response)
        // MCO-506: the member the picker ranked first, whatever the user answered. Losing the
        // pre-write plan must not lose this.
        assertNotNull(plannerPick(pid, fuelTag), "the tag answer records what the picker recommended")
    }

    @Test
    fun `a task move derives the plan once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()
        task(pid, "first", 0)
        val second = task(pid, "second", 1)

        val response = client.patch("/worlds/$worldId/projects/$pid/tasks/$second/move?direction=up") {
            addAuthCookie(this)
        }

        assertOneDerivation(response)
    }

    @Test
    fun `a Gathering move derives the plan once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()
        task(pid, "first", 0)
        task(pid, "second", 1)

        // Where Gathering starts in the order is the page's rule, not this test's: whichever way
        // it can go, it goes.
        val up = client.patch("/worlds/$worldId/projects/$pid/plan/order/gathering?direction=up") { addAuthCookie(this) }
        val response = if (up.status == HttpStatusCode.OK) up
        else client.patch("/worlds/$worldId/projects/$pid/plan/order/gathering?direction=down") { addAuthCookie(this) }

        assertOneDerivation(response)
    }

    @Test
    fun `a Ready dismiss derives the plan once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()

        val response = client.post("/worlds/$worldId/projects/$pid/plan/ready/dismiss") { addAuthCookie(this) }

        assertOneDerivation(response)
    }

    @Test
    fun `a farm dismiss derives the plan once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()

        val response = client.post("/worlds/$worldId/projects/$pid/farm-suggestions/dismissals/minecraft%3Acoal") {
            addAuthCookie(this)
        }

        assertOneDerivation(response)
    }

    // ---- MCO-822: one read of the world row ----------------------------------------------------

    @Test
    fun `detail-content reads the world row once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()

        assertWorldReadOnce { client.get("/worlds/$worldId/projects/$pid/detail-content") { addAuthCookie(this) } }
    }

    @Test
    fun `the project page reads the world row once`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()

        assertWorldReadOnce { client.get("/worlds/$worldId/projects/$pid") { addAuthCookie(this) } }
    }

    @Test
    fun `an ignore toggle reads the world row once for its re-render`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()
        val rid = resourceIdOf(pid)

        assertWorldReadOnce {
            client.patch("/worlds/$worldId/projects/$pid/resources/gathering/$rid/ignore") { addAuthCookie(this) }
        }
    }

    @Test
    fun `a task move reads the world row once for its derivation and its re-render`() = testApplication {
        val client = setupRoutes()
        val pid = projectWithPlan()
        task(pid, "first", 0)
        val second = task(pid, "second", 1)

        assertWorldReadOnce {
            client.patch("/worlds/$worldId/projects/$pid/tasks/$second/move?direction=up") { addAuthCookie(this) }
        }
    }

    @Test
    fun `the roadmap reads the world row once`() = testApplication {
        val client = setupRoutes()
        projectWithPlan()
        // The first view derives the demand of every project nobody has opened, and a derivation
        // reads the version itself. That is the derivation's business; the page's own reads are
        // what is pinned, so the second view is counted.
        assertEquals(HttpStatusCode.OK, client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) }.status)

        assertWorldReadOnce { client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) } }
    }

    /**
     * A statement that reads the world row itself (`FROM world`), not `world_members`. A statement
     * that joins the row into another read is not counted: it costs no round trip of its own, and a
     * round trip is what this pins.
     */
    private val readsWorldRow = Regex("""\bFROM\s+world\b(?!_)""", RegexOption.IGNORE_CASE)

    private suspend fun assertWorldReadOnce(request: suspend () -> HttpResponse) {
        val prepared = java.util.Collections.synchronizedList(mutableListOf<String>())
        Database.setProvider(recordingProvider(prepared))
        val response = try {
            request()
        } finally {
            DatabaseTestExtension.installProvider()
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val worldReads = prepared.filter { readsWorldRow.containsMatchIn(it) }
        assertEquals(1, worldReads.size, "reads of the world row:\n" + worldReads.joinToString("\n---\n"))
    }

    /** The test container's connections, each recording the SQL it prepares into [prepared]. */
    private fun recordingProvider(prepared: MutableList<String>) = object : DatabaseConnectionProvider {
        override fun getConnection(): Connection {
            val real = DriverManager.getConnection(
                DatabaseTestExtension.getJdbcUrl(), DatabaseTestExtension.getUsername(), DatabaseTestExtension.getPassword(),
            )
            return Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
                if (method.name == "prepareStatement" && args?.firstOrNull() is String) prepared += args[0] as String
                try {
                    method.invoke(real, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            } as Connection
        }

        override fun close() = Unit
    }

    private fun resourceIdOf(projectId: Int): Int = runBlocking {
        (DatabaseSteps.query<Unit, Int>(
            sql = SafeSQL.select("SELECT id FROM resource_gathering WHERE project_id = ? ORDER BY id LIMIT 1"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> rs.next(); rs.getInt("id") },
        ).process(Unit) as Result.Success).value
    }

    private fun assertOneDerivation(response: HttpResponse) {
        assertEquals(HttpStatusCode.OK, response.status)
        val raw = assertNotNull(response.headers["Server-Timing"], "no Server-Timing header")
        val derivations = Regex("""derive;dur=[\d.]+;desc="(\d+) """).find(raw)?.groupValues?.get(1)?.toInt()
        assertEquals(1, derivations, "derivations in $raw")
    }

    private fun ApplicationTestBuilder.setupRoutes(): HttpClient {
        application { configureRequestCost() }
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
        return createClient { followRedirects = false }
    }

    // ---- fixtures ----------------------------------------------------------------------------

    /** A project wanting torches, whose fuel is the open tag. */
    private fun projectWithPlan(): Int = projectWanting("minecraft:torch", "Torch")

    private fun projectWanting(itemId: String, name: String): Int = runBlocking {
        val pid = insert(
            "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                "VALUES ('MCO-815 project', ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id",
        ) { setInt(1, worldId) }
        insert("INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, 16) RETURNING id") {
            setInt(1, pid)
            setString(2, itemId)
            setString(3, name)
        }
        pid
    }

    private fun task(projectId: Int, name: String, position: Int): Int = runBlocking {
        insert("INSERT INTO action_task (project_id, name, completed, position) VALUES (?, ?, FALSE, ?) RETURNING id") {
            setInt(1, projectId)
            setString(2, name)
            setInt(3, position)
        }
    }

    private fun plannerPick(projectId: Int, itemId: String): String? = runBlocking {
        (DatabaseSteps.query<Unit, String?>(
            sql = SafeSQL.select(
                "SELECT planner_pick FROM resource_gathering_plan_override " +
                    "WHERE project_id = ? AND item_id = ? AND superseded_at IS NULL"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
            },
            resultMapper = { rs -> if (rs.next()) rs.getString("planner_pick") else null },
        ).process(Unit) as Result.Success).value
    }

    private suspend fun insert(sql: String, set: java.sql.PreparedStatement.() -> Unit): Int =
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(sql),
            parameterSetter = { stmt, _ -> stmt.set() },
        ).process(Unit) as Result.Success).value

    private suspend fun exec(sql: String, set: java.sql.PreparedStatement.() -> Unit) {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(sql),
            parameterSetter = { stmt, _ -> stmt.set() },
        ).process(Unit)
    }

    // ---- fake ingested graph -----------------------------------------------------------------

    private suspend fun seedFakeGraph(version: String) {
        exec("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING") { setString(1, version) }

        listOf("minecraft:coal" to "Coal", "minecraft:charcoal" to "Charcoal", "minecraft:torch" to "Torch", "minecraft:lantern" to "Lantern")
            .forEach { (id, name) ->
                exec(
                    "INSERT INTO minecraft_items (version, item_id, item_name) VALUES (?, ?, ?) " +
                        "ON CONFLICT (version, item_id) DO NOTHING"
                ) {
                    setString(1, version)
                    setString(2, id)
                    setString(3, name)
                }
            }

        exec("INSERT INTO minecraft_tag (version, tag, name) VALUES (?, ?, 'Charcoal or Coal') ON CONFLICT (version, tag) DO NOTHING") {
            setString(1, version)
            setString(2, fuelTag)
        }
        listOf("minecraft:coal", "minecraft:charcoal").forEach { member ->
            exec("INSERT INTO minecraft_tag_item (version, tag, item) VALUES (?, ?, ?) ON CONFLICT (version, tag, item) DO NOTHING") {
                setString(1, version)
                setString(2, fuelTag)
                setString(3, member)
            }
            val src = source(version, "minecraft:block", "blocks/${member.substringAfter(':')}.json")
            produced(version, src, member)
        }

        val torch = source(version, "minecraft:crafting_shapeless", "torch.json")
        exec("INSERT INTO resource_source_consumed_tag (version, resource_source_id, tag, count) VALUES (?, ?, ?, 1)") {
            setString(1, version)
            setInt(2, torch)
            setString(3, fuelTag)
        }
        produced(version, torch, "minecraft:torch")

        lanternSources.forEach { key ->
            produced(version, source(version, "minecraft:block", key.removePrefix("minecraft:block:")), "minecraft:lantern")
        }
    }

    private suspend fun source(version: String, sourceType: String, filename: String): Int =
        insert("INSERT INTO resource_source (version, source_type, created_from_filename) VALUES (?, ?, ?) RETURNING id") {
            setString(1, version)
            setString(2, sourceType)
            setString(3, filename)
        }

    private suspend fun produced(version: String, sourceId: Int, itemId: String) =
        exec("INSERT INTO resource_source_produced_item (version, resource_source_id, item, count) VALUES (?, ?, ?, 1)") {
            setString(1, version)
            setInt(2, sourceId)
            setString(3, itemId)
        }
}
