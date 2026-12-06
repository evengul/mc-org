package app.mcorg.presentation.handler.idea

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetItemDisplayNamesStep
import app.mcorg.pipeline.idea.draft.CreateDraftStep
import app.mcorg.pipeline.idea.draft.UpdateDraftInput
import app.mcorg.pipeline.idea.draft.UpdateDraftStep
import app.mcorg.pipeline.idea.draft.handleGetDraftWizard
import app.mcorg.pipeline.idea.draft.handlePublishDraft
import app.mcorg.presentation.plugins.AuthPlugin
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-445 — a saved draft's item rows read as item names, not as raw ids.
 *
 * The draft JSON stores only ids, so every row that comes back from the server — on opening the
 * draft, and on the in-place re-render after a failed submit — needs a catalog lookup to say
 * "Redstone Dust" rather than `minecraft:redstone`.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DraftItemNamesIT : WithUser() {

    @BeforeAll
    fun seedCatalog() {
        seedItem("1.21.4", "minecraft:redstone", "Redstone Dust (Item)")
        seedItem("1.21.4", "minecraft:ice", "Ice (Block)")
        seedItem("1.21.4", "minecraft:cobblestone", "Cobblestone (Block)")
    }

    /** A material, a production rate and a build-time variant's material, plus one id the catalog lacks. */
    private val draftData = """
        {
          "itemRequirements": {"minecraft:redstone": 64, "minecraft:retired_thing": 3},
          "productionModes": [
            {"name": "", "rates": {"minecraft:ice": 2400}},
            {"name": "4 modules", "kind": "BUILD_TIME", "rates": {}, "requirements": {"minecraft:cobblestone": 1600}}
          ]
        }
    """.trimIndent()

    @Test
    fun `opening a saved draft shows item names in every list`() = testApplication {
        val user = createExtraUser("idea_creator")
        val draftId = seedDraft(user.id)

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") { get("/edit") { call.handleGetDraftWizard() } }
        }

        val body = client.get("/designs/drafts/$draftId/edit") { addAuthCookie(this, user) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()

        assertRowsNamed(body)
    }

    @Test
    fun `a failed submit re-renders the rows with names too`() = testApplication {
        val user = createExtraUser("idea_creator")
        val draftId = seedDraft(user.id)

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") { post("/publish") { call.handlePublishDraft() } }
        }

        // Missing the required fields, so the form comes back in place — carrying what was posted.
        val body = client.submitForm(
            url = "/designs/drafts/$draftId/publish",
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

        assertRowsNamed(body)
    }

    @Test
    fun `the lookup answers only for ids the catalog has`() = runBlocking {
        val names = (GetItemDisplayNamesStep.process(setOf("minecraft:redstone", "minecraft:retired_thing"))
            as Result.Success).value

        assertEquals(mapOf("minecraft:redstone" to "Redstone Dust (Item)"), names)
    }

    @Test
    fun `an empty draft needs no lookup`() = runBlocking {
        assertEquals(emptyMap(), (GetItemDisplayNamesStep.process(emptySet()) as Result.Success).value)
    }

    private fun assertRowsNamed(body: String) {
        val rows = rowTexts(body)
        assertTrue(rows.any { it.startsWith("Redstone Dust × 64") }, "material row by name: $rows")
        assertTrue(rows.any { it.startsWith("Ice × 2400/h") }, "production row by name: $rows")
        assertTrue(rows.any { it.startsWith("Cobblestone × 1600") }, "build-time row by name: $rows")
        // Not in the catalog any more: still a row, readable, rather than a blank.
        assertTrue(rows.any { it.startsWith("Retired Thing × 3") }, "unknown id falls back: $rows")

        rows.forEach { row ->
            assertFalse(row.contains("minecraft:"), "raw id in row text: $row")
            assertFalse(row.contains("(Item)") || row.contains("(Block)"), "catalog suffix in row: $row")
        }

        // Display only: what the form submits is still keyed by id.
        listOf(
            "name=\"itemRequirements[minecraft:redstone]\"",
            "name=\"productionRate[0][minecraft:ice]\"",
            "name=\"modeRequirements[1][minecraft:cobblestone]\"",
        ).forEach { assertTrue(body.contains(it), "missing $it") }
    }

    /** The visible text of each item row, tags removed — a row's hidden input carries no text. */
    private fun rowTexts(body: String): List<String> =
        Regex("""<li class="item-req"[^>]*>([\s\S]*?)</li>""").findAll(body)
            .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").replace("&times;", "×").trim() }
            .toList()

    private fun seedDraft(userId: Int): Int = runBlocking {
        val draftId = (CreateDraftStep(userId).process(Unit) as Result.Success).value
        UpdateDraftStep().process(UpdateDraftInput(draftId, userId, draftData, "REVIEW"))
            .also { if (it is Result.Failure) fail("could not seed the draft: ${it.error}") }
        draftId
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
