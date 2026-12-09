package app.mcorg.presentation.handler.idea

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetItemDisplayNamesStep
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.pipeline.idea.CreateIdeaStep
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.handleCreateDesign
import app.mcorg.pipeline.idea.form.handleGetEditDesignForm
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaEditorPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import kotlinx.serialization.json.Json
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-445 — a design form's item rows read as item names, not as raw ids.
 *
 * The form model holds only ids, so every row that comes back from the server — on opening a
 * design to edit it, and on the in-place re-render after a failed save — needs a catalog lookup to
 * say "Redstone Dust" rather than `minecraft:redstone`.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignItemNamesIT : WithUser() {

    @BeforeAll
    fun seedCatalog() {
        seedItem("1.21.4", "minecraft:redstone", "Redstone Dust (Item)")
        seedItem("1.21.4", "minecraft:ice", "Ice (Block)")
        seedItem("1.21.4", "minecraft:cobblestone", "Cobblestone (Block)")
    }

    /** A material and a production rate, plus one id the catalog lacks. */
    private val formData = """
        {
          "itemRequirements": {"minecraft:redstone": 64, "minecraft:retired_thing": 3},
          "productionModes": [{"name": "", "rates": {"minecraft:ice": 2400}}]
        }
    """.trimIndent()

    /**
     * A build-time variant's own material list. Stored apart from [formData]: a variant's list
     * replaces the base list (MCO-463), so one design cannot hold both.
     */
    // Two ways: one way to build it is saved as the design's own list (MCO-805), and this is about
    // the rows of a way's list.
    private val buildTimeData = """
        {"productionModes": [
            {"name": "4 modules", "kind": "BUILD_TIME", "rates": {}, "requirements": {"minecraft:cobblestone": 1600}},
            {"name": "8 modules", "kind": "BUILD_TIME", "rates": {}, "requirements": {"minecraft:cobblestone": 3200}}
        ]}
    """.trimIndent()

    @Test
    fun `editing a saved design shows item names in every list`() = testApplication {
        val user = createExtraUser("idea_reviewer")
        val ideaId = seedDesign(user.id)

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/edit") {
                    install(IdeaEditorPlugin)
                    get { call.handleGetEditDesignForm() }
                }
            }
        }

        val body = client.get("/designs/$ideaId/edit") { addAuthCookie(this, user) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()
        assertRowsNamed(body, buildTime = false)

        val variant = seedDesign(user.id, buildTimeData)
        val variantBody = client.get("/designs/$variant/edit") { addAuthCookie(this, user) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()
        val rows = rowTexts(variantBody)
        assertTrue(rows.any { it.startsWith("Cobblestone × 1600") }, "build-time row by name: $rows")
        assertTrue(variantBody.contains("name=\"modeRequirements[0][minecraft:cobblestone]\""), "still keyed by id")
    }

    @Test
    fun `a failed submit re-renders the rows with names too`() = testApplication {
        val user = createExtraUser("idea_reviewer")

        routing {
            install(AuthPlugin)
            route("/designs/create") { post { call.handleCreateDesign() } }
        }

        // Missing a name and a category, so the form comes back in place — carrying what was posted.
        val body = client.submitForm(
            url = "/designs/create",
            formParameters = Parameters.build {
                append("itemRequirements[minecraft:redstone]", "64")
                append("itemRequirements[minecraft:retired_thing]", "3")
                append("productionMode[0][kind]", "RUNTIME")
                append("productionMode[0][name]", "")
                append("productionRate[0][minecraft:ice]", "2400")
                append("productionMode[1][kind]", "BUILD_TIME")
                append("productionMode[1][name]", "4 modules")
                append("modeRequirements[1][minecraft:cobblestone]", "1600")
            },
        ) {
            addAuthCookie(this, user)
            header("HX-Request", "true")
        }.also { assertEquals(HttpStatusCode.UnprocessableEntity, it.status) }.bodyAsText()

        // A way to build it has its own list, so the list in Materials is shown as the first way's:
        // what the save would store (MCO-802, MCO-804).
        assertRowsNamed(body, baseList = "modeRequirements[0]")
    }

    @Test
    fun `what a mode uses is a named row under Uses, and using more than it makes still saves (MCO-452, U1)`() = testApplication {
        val user = createExtraUser("idea_reviewer")

        routing {
            install(AuthPlugin)
            route("/designs/create") { post { call.handleCreateDesign() } }
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/edit") {
                    install(IdeaEditorPlugin)
                    get { call.handleGetEditDesignForm() }
                }
            }
        }

        val saved = client.submitForm(
            url = "/designs/create",
            formParameters = Parameters.build {
                append("name", "Ice eater")
                append("category", "FARM")
                append("productionMode[0][kind]", "RUNTIME")
                append("productionMode[0][name]", "")
                append("productionRate[0][minecraft:ice]", "100")
                append("productionUse[0][minecraft:ice]", "2400")
                append("productionUse[0][minecraft:redstone]", "")
            },
        ) {
            addAuthCookie(this, user)
            header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val ideaId = saved.headers["HX-Redirect"]!!.substringAfterLast("/").toInt()

        val body = client.get("/designs/$ideaId/edit") { addAuthCookie(this, user) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()

        assertContains(body, "What it makes and uses")
        assertContains(body, "Makes 1 item · uses Ice, and 1 more")
        val rows = rowTexts(body.substringAfter("id=\"production-uses-0\"").substringBefore("</ul>"))
        assertTrue(rows.any { it.startsWith("Redstone DustPer hour") }, "use row by name: $rows")
        assertTrue(Regex("""name="productionUse\[0]\[minecraft:ice]"[^>]*value="2400"""").containsMatchIn(body), "the use's rate is on its row")
        assertTrue(Regex("""name="productionUse\[0]\[minecraft:redstone]"[^>]*value=""""").containsMatchIn(body), "unmeasured stays blank, not 0")
        assertContains(body, "use more Ice than it makes. Check the two rates.")
    }

    @Test
    fun `the lookup answers only for ids the catalog has`() = runBlocking {
        val names = (GetItemDisplayNamesStep.process(setOf("minecraft:redstone", "minecraft:retired_thing"))
            as Result.Success).value

        assertEquals(mapOf("minecraft:redstone" to "Redstone Dust (Item)"), names)
    }

    @Test
    fun `an empty form needs no lookup`() = runBlocking {
        assertEquals(emptyMap(), (GetItemDisplayNamesStep.process(emptySet()) as Result.Success).value)
    }

    private fun assertRowsNamed(body: String, buildTime: Boolean = true, baseList: String = "itemRequirements") {
        val rows = rowTexts(body)
        assertTrue(rows.any { it.startsWith("Redstone Dust × 64") }, "material row by name: $rows")
        // A production row is the name with its rate in an input on the row (MCO-442).
        assertTrue(rows.any { it.startsWith("IcePer hour") }, "production row by name: $rows")
        assertTrue(Regex("""name="productionRate\[0]\[minecraft:ice]"[^>]*value="2400"""").containsMatchIn(body), "the rate is on the row")
        if (buildTime) assertTrue(rows.any { it.startsWith("Cobblestone × 1600") }, "build-time row by name: $rows")
        // Not in the catalog any more: still a row, readable, rather than a blank.
        assertTrue(rows.any { it.startsWith("Retired Thing × 3") }, "unknown id falls back: $rows")

        rows.forEach { row ->
            assertFalse(row.contains("minecraft:"), "raw id in row text: $row")
            assertFalse(row.contains("(Item)") || row.contains("(Block)"), "catalog suffix in row: $row")
        }

        // Display only: what the form submits is still keyed by id.
        listOfNotNull(
            "name=\"$baseList[minecraft:redstone]\"",
            "name=\"productionRate[0][minecraft:ice]\"",
            "name=\"modeRequirements[1][minecraft:cobblestone]\"".takeIf { buildTime },
        ).forEach { assertTrue(body.contains(it), "missing $it") }
    }

    /** The visible text of each item row, tags removed — a row's hidden input carries no text. */
    private fun rowTexts(body: String): List<String> =
        Regex("""<li class="item-req[^"]*"[^>]*>([\s\S]*?)</li>""").findAll(body)
            .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").replace("&times;", "×").trim() }
            .toList()

    private fun seedDesign(userId: Int, json: String = formData): Int = runBlocking {
        val data = Json { ignoreUnknownKeys = true }.decodeFromString(DesignFormData.serializer(), json)
            .copy(name = "Item names farm", category = IdeaCategory.FARM)
        when (val created = CreateIdeaStep(userId).process(data.toCreateInput())) {
            is Result.Failure -> fail("could not seed the design: ${created.error}")
            is Result.Success -> created.value
        }
    }

    private fun seedItem(version: String, itemId: String, name: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"),
            parameterSetter = { stmt, _ -> stmt.setString(1, version) }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed version $version: ${it.error}") }
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name) VALUES (?, ?, ?) " +
                    "ON CONFLICT (version, item_id) DO NOTHING"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, version)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
            }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed $itemId: ${it.error}") }
    }
}
