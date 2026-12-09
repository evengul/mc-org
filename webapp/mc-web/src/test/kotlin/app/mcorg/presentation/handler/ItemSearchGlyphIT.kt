package app.mcorg.presentation.handler

import app.mcorg.item.Experience
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.items.handleSearchItems
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `/items/search` is the second MCO-499 glyph surface, and the wide one: every combo on every
 * page renders its options from this one loop.
 *
 * Two things are under test, and the second is the one that actually breaks pages. The first is
 * that a glyph is emitted at all. The second is that adding a child element to the option did not
 * cost the option its click contract — the `item-search-option` class, `data-item-id` and
 * `data-item-name` are what item-search.js's click listener and the two capture-phase listeners in
 * resource-panel.js read to resolve a selection. There is no inline handler (MCO-789).
 *
 * The Testcontainers DB carries no ingested Minecraft data, so this class seeds its own items.
 * The names are deliberately outlandish: the container is shared across IT classes with no
 * truncation between them, and a query like "wool" would pick up whatever another class inserted.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ItemSearchGlyphIT {

    private val version = "1.21.4"

    /** Matched by an `_wool$` rule and tinted cyan; the tint is the point of the whole glyph set. */
    private val woolId = "minecraft:glyphit_cyan_wool"

    /** Matched by no rule at all, so it must draw the crossed-box unmapped mark. */
    private val unmappedId = "minecraft:glyphit_no_rule_covers_this"

    /** Exact match for "rankit", behind 25 variants that sort above it Z→A (MCO-451). */
    private val rankitId = "minecraft:rankit"

    @BeforeAll
    fun setup() {
        runBlocking {
            // minecraft_items.version is a FK onto minecraft_version (V2_14_1). Other IT classes
            // get the parent row for free by creating a world; this one never creates one.
            version()
            item(woolId, "Glyphit Cyan Wool")
            item(unmappedId, "Glyphit Unmappable Thing")
            // MCO-451: 25 variants that sort above the plain block in a Z→A catalog, so a
            // truncate-then-rank search never shows the exact match at all.
            (1..25).forEach { item("minecraft:rankit_variant_$it", "Rankit Variant $it (Block)") }
            item(rankitId, "Rankit (Block)")
            // MCO-706: one of each is_item state, under a query nothing else matches.
            item("minecraft:isitemit_item", "Isitemit Item", isItem = true)
            item("minecraft:isitemit_wall_block", "Isitemit Wall Block", isItem = false)
            item("minecraft:isitemit_not_reingested", "Isitemit Not Reingested", isItem = null)
        }
    }

    @Test
    fun `the exact match ranks first and survives the twenty-result limit`() = testApplication {
        setupRoutes()

        val body = client.get("/items/search?q=rankit&versionRangeType=unbounded").bodyAsText()

        val ids = Regex("data-item-id=\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(20, ids.size)
        assertEquals(rankitId, ids.first())
    }

    @Test
    fun `a search option carries an inline glyph svg`() = testApplication {
        setupRoutes()

        val response = client.get("/items/search?q=glyphit+cyan&versionRangeType=unbounded")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "<svg class=\"item-glyph")
        assertContains(body, "item-glyph--cyan")
        assertContains(body, "width=\"16px\" height=\"16px\"")
    }

    /**
     * The regression that would silently kill every combo on the site: a glyph is drawn, the page
     * looks right, and nothing selects any more.
     */
    @Test
    fun `the option keeps the attributes every selection handler reads`() = testApplication {
        setupRoutes()

        val response = client.get("/items/search?q=glyphit+cyan&versionRangeType=unbounded")
        val body = response.bodyAsText()

        assertContains(body, "class=\"item-search-option\"")
        assertContains(body, "data-item-id=\"$woolId\"")
        assertContains(body, "data-item-name=\"Glyphit Cyan Wool\"")
        assertFalse(body.contains("onclick"), "the option is picked by item-search.js's listener, not an inline handler")
        // The name is still readable text inside the option, not replaced by the icon.
        assertContains(body, "Glyphit Cyan Wool")
    }

    /**
     * MCO-475's third leg — "make the render fallback visibly a gap" — only holds if the fallback
     * reaches a page. This is where it does, at the size a real option uses.
     */
    @Test
    fun `an item no rule covers renders the unmapped mark, not a plausible icon`() = testApplication {
        setupRoutes()

        val response = client.get("/items/search?q=glyphit+unmappable&versionRangeType=unbounded")
        val body = response.bodyAsText()

        assertContains(body, "item-glyph--unmapped")
        // Beside its name the mark is decoration (MCO-519): the option says the name once.
        assertContains(body, "aria-hidden=\"true\"")
    }

    /**
     * A block with no item form (a wall sign, a crop block) is not something to gather, so search
     * does not offer it (MCO-706). A version not yet re-ingested has no answer, and keeps its ids.
     */
    @Test
    fun `search offers items and not-yet-known ids, never a block with no item form`() = testApplication {
        setupRoutes()

        val body = client.get("/items/search?q=isitemit&versionRangeType=unbounded").bodyAsText()
        val ids = Regex("data-item-id=\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toSet()

        assertEquals(setOf("minecraft:isitemit_item", "minecraft:isitemit_not_reingested"), ids)
    }

    @Test
    fun `an empty query still returns nothing`() = testApplication {
        setupRoutes()

        val response = client.get("/items/search?q=&versionRangeType=unbounded")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().isBlank())
    }

    @Test
    fun `a query matching nothing renders the empty state, with no glyph`() = testApplication {
        setupRoutes()

        val response = client.get("/items/search?q=glyphit+nothing+matches&versionRangeType=unbounded")
        val body = response.bodyAsText()

        assertContains(body, "item-search-empty")
        assertTrue(!body.contains("item-glyph"), "the empty state should not draw a glyph")
    }

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            route("/items") {
                get("/search") { call.handleSearchItems() }
            }
        }
    }

    private suspend fun version() {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"
            ),
            parameterSetter = { stmt, _ -> stmt.setString(1, version) }
        ).process(Unit)
    }

    /**
     * Checked, not fire-and-forget. The first version of this class swallowed a foreign-key
     * violation here and every test failed on "No items found" — a message about the assertion,
     * not about the seed. A failed fixture should say so.
     */
    private suspend fun item(itemId: String, name: String, isItem: Boolean? = true) {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name, is_item) VALUES (?, ?, ?, ?) " +
                    "ON CONFLICT (version, item_id) DO NOTHING"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, version)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                if (isItem == null) stmt.setNull(4, java.sql.Types.BOOLEAN) else stmt.setBoolean(4, isItem)
            }
        ).process(Unit)
        if (result is Result.Failure) fail("could not seed $itemId: ${result.error}")
    }

    // --- Experience (MCO-834) ---

    @Test
    fun `a Makes search offers experience first, and no other search does`() = testApplication {
        setupRoutes()

        val makes = client.get("/items/search?q=xp&versionRangeType=unbounded&offerExperience=true").bodyAsText()
        val other = client.get("/items/search?q=xp&versionRangeType=unbounded").bodyAsText()

        val ids = Regex("data-item-id=\"([^\"]+)\"").findAll(makes).map { it.groupValues[1] }.toList()
        assertEquals(Experience.ID, ids.first())
        assertFalse(other.contains(Experience.ID))
    }
}
