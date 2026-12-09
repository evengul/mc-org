package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.resources.SOURCE_REPORT_NOTE_MAX
import app.mcorg.pipeline.resources.SourceReportKind
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-249: "Report a wrong source", through the real router (its plugins and rate limits too).
 *
 * The world runs on a small fake version seeded below, so the plan is real: a lantern with two
 * ways to get it, so there is a pick to report and an alternative to list, and a pin to turn the
 * pick into the player's own.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class SourceReportIT : WithUser() {

    /** Unique per class, so the in-memory graph cache never collides with another class. */
    private val fakeVersion = "249.0.0"
    private val lanternSources = listOf("minecraft:block:blocks/lantern.json", "minecraft:block:blocks/lantern_alt.json")

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        runBlocking { seedFakeGraph(fakeVersion) }
        worldId = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "MCO-249 IT", description = "", version = MinecraftVersion.fromString(fakeVersion))
            ) as Result.Success).value
        }
    }

    /** The admin queue groups across projects, so each test starts with none. */
    @BeforeEach
    fun clearReports() = runBlocking { exec("DELETE FROM source_report WHERE id > ?") { setInt(1, 0) } }

    // --- The form ---------------------------------------------------------------------------

    @Test
    fun `the form opens on the step and lists what can be wrong`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().get("$base/$pid/plan/chain/minecraft:lantern/report?node=minecraft:lantern") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        SourceReportKind.entries.forEach { assertContains(body, "value=\"${it.name}\"") }
        assertContains(body, "value=\"minecraft:lantern\"")
        assertContains(body, "name=\"note\"")
    }

    @Test
    fun `the drill view offers the report`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val body = app().get("$base/$pid/plan/chain/minecraft:lantern") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Report a wrong source")
        assertContains(body, "/plan/chain/minecraft%3Alantern/report?node=minecraft%3Alantern")
    }

    // --- Success ----------------------------------------------------------------------------

    @Test
    fun `a report writes down the plan as it stands`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().report(pid, kind = SourceReportKind.WRONG_SOURCE, note = "Lanterns come from crafting")

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "Your report on Lantern is in")

        val row = rowsFor(pid).single()
        assertEquals(fakeVersion, row.version)
        assertEquals("minecraft:lantern", row.itemId)
        assertEquals("WRONG_SOURCE", row.kind)
        assertEquals("Lanterns come from crafting", row.note)
        assertEquals("PLANNER", row.chosenBy)
        assertTrue(row.chosenSource in lanternSources, "chosen source ${row.chosenSource}")
        // Both ways to get a lantern, the chosen one marked: the alternatives the player saw.
        assertContains(row.alternatives, "blocks/lantern.json")
        assertContains(row.alternatives, "blocks/lantern_alt.json")
        assertContains(row.alternatives, "[chosen]")
        assertEquals("None", row.overrides)
        // The `cost-diagnostics why` breakdown for the item, in minutes.
        val breakdown = assertNotNull(row.costBreakdown)
        assertContains(breakdown, "lantern")
        assertContains(breakdown, "min")
    }

    @Test
    fun `a report on a pinned source says the player chose it`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")
        val client = app()
        client.submitForm(
            "$base/$pid/plan/chain/minecraft:lantern/pin",
            Parameters.build {
                append("node", "minecraft:lantern")
                append("sourceKey", lanternSources.last())
            },
        ) { addAuthCookie(this) }

        client.report(pid, kind = SourceReportKind.WRONG_SOURCE)

        val row = rowsFor(pid).single()
        assertEquals("PLAYER", row.chosenBy)
        assertEquals(lanternSources.last(), row.chosenSource)
        assertContains(row.overrides, "pinned  minecraft:lantern -> ${lanternSources.last()}")
    }

    @Test
    fun `a second report on the same line updates the first`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")
        val client = app()

        client.report(pid, kind = SourceReportKind.WRONG_SOURCE, note = "first")
        val second = client.report(pid, kind = SourceReportKind.OTHER, note = "second")

        assertEquals(HttpStatusCode.OK, second.status)
        assertContains(second.bodyAsText(), "Your earlier report on Lantern")
        val row = rowsFor(pid).single()
        assertEquals("OTHER", row.kind)
        assertEquals("second", row.note)
    }

    @Test
    fun `a second report with no note keeps the first one's note`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")
        val client = app()

        client.report(pid, kind = SourceReportKind.WRONG_SOURCE, note = "what I saw")
        client.report(pid, kind = SourceReportKind.OTHER)

        val row = rowsFor(pid).single()
        assertEquals("OTHER", row.kind)
        assertEquals("what I saw", row.note)
    }

    // --- Validation -------------------------------------------------------------------------

    @Test
    fun `a report without a kind is refused and writes nothing`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().report(pid, kind = null)

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "Choose what is wrong")
        assertTrue(rowsFor(pid).isEmpty())
    }

    @Test
    fun `a note over the limit is refused and writes nothing`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().report(pid, kind = SourceReportKind.OTHER, note = "x".repeat(SOURCE_REPORT_NOTE_MAX + 1))

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "under $SOURCE_REPORT_NOTE_MAX characters")
        assertTrue(rowsFor(pid).isEmpty())
    }

    @Test
    fun `a step that is not in the plan is refused and writes nothing`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().report(pid, kind = SourceReportKind.WRONG_SOURCE, node = "minecraft:torch")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertContains(response.bodyAsText(), "isn't part of this plan any more")
        assertTrue(rowsFor(pid).isEmpty())
    }

    // --- Auth -------------------------------------------------------------------------------

    @Test
    fun `a signed-out report is sent to sign in and writes nothing`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")

        val response = app().report(pid, kind = SourceReportKind.WRONG_SOURCE, signedIn = false)

        // Under htmx a sign-in redirect is HX-Redirect, since a 302 would be followed by the XHR.
        assertContains(assertNotNull(response.headers["HX-Redirect"], "no sign-in redirect"), "/auth/sign-in")
        assertTrue(rowsFor(pid).isEmpty())
    }

    @Test
    fun `someone outside the world cannot report on its plan`() = testApplication {
        val pid = projectWanting("minecraft:lantern", "Lantern")
        val outsider = createExtraUser()

        val response = app().report(pid, kind = SourceReportKind.WRONG_SOURCE, signedIn = false) { addAuthCookie(this, outsider) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(rowsFor(pid).isEmpty())
    }

    // --- Rate limit -------------------------------------------------------------------------

    @Test
    fun `a player is limited to a few reports a minute`() = testApplication {
        val client = app()
        val statuses = (1..6).map { client.report(projectWanting("minecraft:lantern", "Lantern"), SourceReportKind.OTHER).status }

        assertEquals(List(5) { HttpStatusCode.OK }, statuses.take(5))
        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
    }

    // --- The admin queue --------------------------------------------------------------------

    @Test
    fun `reports of one source from many builds are one line in the admin queue`() = testApplication {
        val client = app()
        val other = createExtraUser()
        addMember(other.id)
        client.report(projectWanting("minecraft:lantern", "Lantern"), SourceReportKind.WRONG_SOURCE, note = "from build one")
        client.report(projectWanting("minecraft:lantern", "Lantern"), SourceReportKind.WRONG_SOURCE, signedIn = false) {
            addAuthCookie(this, other)
        }

        val body = client.get("/admin") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "Reported sources")
        assertContains(body, "2 reports since")
        assertContains(body, "from build one")
        assertContains(body, "/admin/source-reports/resolve")
    }

    @Test
    fun `resolve closes the whole line and keeps nothing the player typed`() = testApplication {
        val client = app()
        val pid = projectWanting("minecraft:lantern", "Lantern")
        client.report(pid, SourceReportKind.WRONG_SOURCE, note = "please look")
        val row = rowsFor(pid).single()

        val response = client.resolve(row.version, row.itemId, row.chosenSource) { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "No open reports.")
        val resolved = rowsFor(pid).single()
        assertTrue(resolved.resolved)
        assertNull(resolved.note)
    }

    @Test
    fun `resolve without the item is refused`() = testApplication {
        val response = app().submitForm("/admin/source-reports/resolve", Parameters.build { append("version", fakeVersion) }) {
            addAuthCookie(this, admin)
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `resolving a line with nothing open answers not found`() = testApplication {
        val response = app().resolve(fakeVersion, "minecraft:lantern", lanternSources.first()) { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `only a superadmin can resolve`() = testApplication {
        val client = app()
        val pid = projectWanting("minecraft:lantern", "Lantern")
        client.report(pid, SourceReportKind.WRONG_SOURCE)
        val row = rowsFor(pid).single()

        val response = client.resolve(row.version, row.itemId, row.chosenSource) { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertFalse(rowsFor(pid).single().resolved)
    }

    // ---- helpers -----------------------------------------------------------------------------

    private val base get() = "/worlds/$worldId/projects"
    private val admin by lazy { createExtraUser("superadmin") }

    private fun ApplicationTestBuilder.app(): HttpClient {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        return createClient { followRedirects = false }
    }

    private suspend fun HttpClient.report(
        projectId: Int,
        kind: SourceReportKind?,
        note: String? = null,
        node: String = "minecraft:lantern",
        signedIn: Boolean = true,
        block: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse = submitForm(
        "$base/$projectId/plan/chain/minecraft:lantern/report",
        Parameters.build {
            append("node", node)
            kind?.let { append("kind", it.name) }
            note?.let { append("note", it) }
        },
    ) {
        header("HX-Request", "true")
        if (signedIn) addAuthCookie(this)
        block()
    }

    private suspend fun HttpClient.resolve(
        version: String,
        itemId: String,
        source: String?,
        block: HttpRequestBuilder.() -> Unit,
    ): HttpResponse = submitForm(
        "/admin/source-reports/resolve",
        Parameters.build {
            append("version", version)
            append("item", itemId)
            source?.let { append("source", it) }
        },
    ) {
        header("HX-Request", "true")
        block()
    }

    private data class Row(
        val version: String,
        val itemId: String,
        val kind: String,
        val note: String?,
        val chosenSource: String?,
        val chosenBy: String,
        val alternatives: String,
        val overrides: String,
        val costBreakdown: String?,
        val resolved: Boolean,
    )

    private fun rowsFor(projectId: Int): List<Row> = runBlocking {
        (DatabaseSteps.query<Unit, List<Row>>(
            sql = SafeSQL.select(
                "SELECT minecraft_version, item_id, kind, note, chosen_source, chosen_by, alternatives, overrides, " +
                    "cost_breakdown, resolved_at IS NOT NULL AS resolved FROM source_report WHERE project_id = ? ORDER BY id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) add(
                        Row(
                            rs.getString("minecraft_version"), rs.getString("item_id"), rs.getString("kind"),
                            rs.getString("note"), rs.getString("chosen_source"), rs.getString("chosen_by"),
                            rs.getString("alternatives"), rs.getString("overrides"), rs.getString("cost_breakdown"),
                            rs.getBoolean("resolved"),
                        )
                    )
                }
            },
        ).process(Unit) as Result.Success).value
    }

    private fun projectWanting(itemId: String, name: String): Int = runBlocking {
        val pid = insert(
            "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                "VALUES ('MCO-249 project', ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id",
        ) { setInt(1, worldId) }
        insert("INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, 16) RETURNING id") {
            setInt(1, pid)
            setString(2, itemId)
            setString(3, name)
        }
        pid
    }

    private fun addMember(userId: Int) = runBlocking {
        exec("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, 'member', 10)") {
            setInt(1, userId)
            setInt(2, worldId)
        }
    }

    private suspend fun insert(sql: String, set: java.sql.PreparedStatement.() -> Unit): Int =
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(sql),
            parameterSetter = { stmt, _ -> stmt.set() },
        ).process(Unit) as Result.Success).value

    private suspend fun exec(sql: String, set: java.sql.PreparedStatement.() -> Unit) {
        val statement = if (sql.trimStart().startsWith("DELETE")) SafeSQL.delete(sql) else SafeSQL.insert(sql)
        DatabaseSteps.update<Unit>(sql = statement, parameterSetter = { stmt, _ -> stmt.set() }).process(Unit)
    }

    // ---- fake ingested graph -----------------------------------------------------------------

    private suspend fun seedFakeGraph(version: String) {
        exec("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING") { setString(1, version) }
        listOf("minecraft:lantern" to "Lantern", "minecraft:torch" to "Torch").forEach { (id, name) ->
            exec("INSERT INTO minecraft_items (version, item_id, item_name) VALUES (?, ?, ?) ON CONFLICT (version, item_id) DO NOTHING") {
                setString(1, version)
                setString(2, id)
                setString(3, name)
            }
        }
        lanternSources.forEach { key ->
            produced(version, source(version, "minecraft:block", key.removePrefix("minecraft:block:")), "minecraft:lantern")
        }
        produced(version, source(version, "minecraft:block", "blocks/torch.json"), "minecraft:torch")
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
