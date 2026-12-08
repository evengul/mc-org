package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.DesignFixtures
import app.mcorg.pipeline.idea.DesignFixtures.design
import app.mcorg.pipeline.idea.DesignFixtures.materials
import app.mcorg.pipeline.idea.DesignFixtures.mode
import app.mcorg.pipeline.idea.handleGetIdeas
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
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
import kotlin.test.assertTrue

/**
 * The designs page (MCO-643): two shelves, search by name or output, category buttons, and the
 * URL carrying all of it. Fixtures mirror production's library where the boards drew it.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class GetIdeasIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        DesignFixtures.clear()
    }

    private fun ApplicationTestBuilder.designsRoute() {
        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }
    }

    private suspend fun HttpClient.page(path: String): String =
        get(path) { addAuthCookie(this) }.bodyAsText()

    /** The text inside one shelf's section, so a count or a row is asserted on the right shelf. */
    private fun shelf(body: String, heading: String): String =
        Regex("""<section class="designs-shelf"><h2 class="designs-shelf__heading">$heading.*?</section>""", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.value ?: error("no shelf headed $heading")

    /** Whitespace between tags is the DSL's pretty-printing, not content. */
    private fun String.flat(): String = replace(Regex(""">\s+<"""), "><").replace(Regex("""\s+"""), " ")

    // --- GET /designs ---

    @Test
    fun `the owner's library has your shelf above the community's, with counts, three rows and Show all`() = testApplication {
        val someoneElse = createExtraUser()
        repeat(5) { design("Mine $it", createdBy = user.id, visibility = IdeaVisibility.PRIVATE) }
        design("38kGhastFarmRoof", createdBy = someoneElse.id)
        design("Their private", createdBy = someoneElse.id, visibility = IdeaVisibility.PRIVATE)
        designsRoute()

        val body = client.page("/designs").flat()

        val yours = shelf(body, "Yours")
        val community = shelf(body, "Shared with the community")
        assertContains(yours, """Yours <span class="designs-shelf__count">5</span>""")
        assertEquals(3, Regex("""class="design-row"""").findAll(yours).count(), "the first 3 show")
        assertContains(yours, "Show all 5")
        assertContains(yours, """href="/designs?shelf=yours"""")
        assertEquals(3, Regex("""design-row__vis">Private<""").findAll(yours).count())
        assertContains(community, """<span class="designs-shelf__count">1</span>""")
        assertContains(community, "38kGhastFarmRoof")
        assertFalse(community.contains("Private"), "a shared design says nothing about visibility")
        assertFalse(body.contains("Their private"))
        assertTrue(body.indexOf("Yours") < body.indexOf("Shared with the community"))
    }

    @Test
    fun `Show all opens the whole shelf`() = testApplication {
        repeat(5) { design("Mine $it", createdBy = user.id, visibility = IdeaVisibility.PRIVATE) }
        designsRoute()

        val yours = shelf(client.page("/designs?shelf=yours").flat(), "Yours")

        assertEquals(5, Regex("""class="design-row"""").findAll(yours).count())
        assertFalse(yours.contains("Show all"))
    }

    @Test
    fun `a new player with nothing shared sees two one-line shelves and no search (frame 1)`() = testApplication {
        designsRoute()

        val body = client.page("/designs").flat()

        assertContains(shelf(body, "Yours"), "You have no designs. Drop a .litematic into a new one and Seam reads its material list.")
        assertContains(shelf(body, "Shared with the community"), "Nobody has shared a design yet.")
        assertFalse(body.contains("designs-shelf__count"), "an empty shelf has no count")
        assertFalse(body.contains("designs-filter"), "nothing to search")
    }

    @Test
    fun `any other player sees the one shared design, with no Makes line when it makes nothing (frame 2)`() = testApplication {
        val owner = createExtraUser()
        val ghast = design("38kGhastFarmRoof", createdBy = owner.id, author = DesignFixtures.namedAuthor("Fernhollow"))
        materials(ghast, mapOf("minecraft:magma_block" to 33_872, "minecraft:smooth_quartz_slab" to 81_042))
        designsRoute()

        val body = client.page("/designs").flat()

        assertContains(shelf(body, "Yours"), "You have no designs.")
        val community = shelf(body, "Shared with the community")
        assertContains(community, "Farm · 1.21+ · by Fernhollow")
        assertContains(community, "2 materials · 114,914 items")
        assertFalse(community.contains("Makes"), "it makes nothing on record, and the row does not say so")
    }

    @Test
    fun `a design without a credit or a version range yet says neither, rather than guessing (MCO-640)`() = testApplication {
        design("Half-entered farm", createdBy = user.id, author = null, versionRange = null)
        designsRoute()

        val row = shelf(client.page("/designs").flat(), "Yours")

        assertContains(row, """<span class="design-row__meta">Farm</span>""")
    }

    @Test
    fun `a row says what the design makes, at what rate, and how many more`() = testApplication {
        val piglin = design("135 Piglin Bartering Farm", createdBy = user.id, author = DesignFixtures.UNKNOWN_AUTHOR)
        mode(piglin, "Default", 0, mapOf(
            "minecraft:gravel" to 82_901,
            "minecraft:blackstone" to 82_712,
            "minecraft:spectral_arrow" to 53_284,
            "minecraft:quartz" to 20_000,
        ))
        designsRoute()

        val row = shelf(client.page("/designs").flat(), "Yours")

        assertContains(row, "Farm · 1.21+ · author unknown")
        assertContains(row, "Makes")
        assertContains(row, "82,901 / hour")
        assertContains(row, "82,712 / hour")
        assertFalse(row.contains("53,284"), "only the top two")
        assertContains(row, "and 2 more")
        assertFalse(row.contains("by Unknown", ignoreCase = true))
    }

    @Test
    fun `a design run in several modes reads as one range`() = testApplication {
        val trees = design("38k-72k 7 Type Tree Farm", createdBy = user.id)
        mode(trees, "Oak Mode", 0, mapOf("minecraft:oak_log" to 48_000))
        mode(trees, "Spruce Mode", 1, mapOf("minecraft:spruce_log" to 37_600))
        mode(trees, "Cherry Mode", 2, mapOf("minecraft:cherry_log" to 71_700))
        designsRoute()

        val row = shelf(client.page("/designs").flat(), "Yours")

        assertContains(row, "logs, 37,600–71,700 / hour, in 3 modes")
    }

    @Test
    fun `searching an item finds the design that makes it, ranked by rate, with name matches after`() = testApplication {
        val piglin = design("135 Piglin Bartering Farm", createdBy = user.id)
        mode(piglin, "Default", 0, mapOf("minecraft:gravel" to 82_901, "minecraft:blackstone" to 82_712))
        val slow = design("Slow sifter", createdBy = user.id)
        mode(slow, "Default", 0, mapOf("minecraft:gravel" to 1_200))
        design("Gravel Sorter Hall", createdBy = user.id, category = IdeaCategory.STORAGE)
        design("Iron Farm", createdBy = user.id)
        designsRoute()

        val body = client.page("/designs?query=Gravel").flat()

        assertContains(body, "3 designs match. 2 make Gravel.")
        assertContains(body, "Clear search")
        assertFalse(body.contains("designs-shelf"), "a search is one list, not the shelves")
        assertFalse(body.contains("Iron Farm"))
        val order = listOf("135 Piglin Bartering Farm", "Slow sifter", "Gravel Sorter Hall").map { body.indexOf(it) }
        assertTrue(order.all { it >= 0 } && order == order.sorted(), "ranked by rate, name matches last: $order")
    }

    @Test
    fun `search and category are in the URL, and the page reloads into them`() = testApplication {
        design("Iron Farm", createdBy = user.id)
        design("Gravel Sorter Hall", createdBy = user.id, category = IdeaCategory.STORAGE)
        designsRoute()

        val body = client.page("/designs?query=Hall&category=STORAGE").flat()

        assertContains(body, """<form action="/designs" method="get" class="designs-toolbar"""")
        assertContains(body, """hx-push-url="true"""")
        assertContains(body, Regex("""<input type="search" name="query"[^>]*value="Hall""""))
        assertContains(body, Regex("""<input type="radio" name="category" class="designs-category__input visually-hidden" value="STORAGE" checked"""))
        assertContains(body, "Gravel Sorter Hall")
        assertFalse(body.contains("Iron Farm"))
        assertContains(body, Regex("""> ?All <span class="designs-category__count">2</span>"""), "counts are the whole library's")
        assertContains(body, Regex("""href="/designs\?category=STORAGE"[^>]*>Clear search"""), "clearing keeps the category")
    }

    /** MCO-484, D3 and R1: the Duping filter, in the URL with counts, and "dupes blocks" on the card. */
    @Test
    fun `the duping filter leaves dupers out, keeps its place in the URL, and counts the whole library`() = testApplication {
        design("Ice Farm", createdBy = user.id, dupesTnt = true)
        design("Sand Duper", createdBy = user.id, dupesBlocks = true)
        design("Crop Farm", createdBy = user.id)
        designsRoute()

        val all = client.page("/designs").flat()
        val noBlocks = client.page("/designs?duping=no-block-duping").flat()
        val none = client.page("/designs?duping=none").flat()

        assertContains(all, "Farm · 1.21+ · dupes blocks · by Mossbottom", message = "a block duper says so on its card")
        assertContains(all, "Farm · 1.21+ · by Mossbottom", message = "TNT duping does not show on a card")
        assertContains(noBlocks, "Ice Farm")
        assertFalse(noBlocks.contains("Sand Duper"))
        assertContains(none, "Crop Farm")
        assertFalse(none.contains("Ice Farm"))
        assertContains(noBlocks, Regex("""name="duping" class="designs-duping__input visually-hidden" value="no-block-duping" checked[^>]*> ?No block duping <span class="designs-category__count">2</span>"""))
        assertContains(noBlocks, Regex("""value="none"[^>]*> ?No duping <span class="designs-category__count">1</span>"""))
        assertContains(noBlocks, "change from:.designs-duping__input")
    }

    @Test
    fun `only the categories that occur get a button`() = testApplication {
        design("Iron Farm", createdBy = user.id)
        design("Gold Farm", createdBy = user.id)
        designsRoute()

        val body = client.page("/designs").flat()

        assertContains(body, Regex("""value="FARM"[^>]*> ?Farm <span class="designs-category__count">2</span>"""))
        assertFalse(body.contains("""value="STORAGE""""))
    }

    @Test
    fun `a category no design has any more still shows as pressed, at 0`() = testApplication {
        design("Iron Farm", createdBy = user.id)
        design("Gold Farm", createdBy = user.id)
        designsRoute()

        val body = client.page("/designs?category=STORAGE").flat()

        assertContains(body, Regex("""value="STORAGE" checked[^>]*> ?Storage <span class="designs-category__count">0</span>"""))
        assertContains(shelf(body, "Yours"), "None of yours in Storage.")
    }

    @Test
    fun `the form swaps the results out of the page it fetches, and they are where it looks`() = testApplication {
        design("Iron Farm", createdBy = user.id)
        design("Gold Farm", createdBy = user.id)
        designsRoute()

        val body = client.page("/designs?query=Iron").flat()

        // htmx 4 sends HX-Target as "div#id"; selecting client-side keeps the server out of
        // htmx's header formats, and every response is a page a reload or a back can land on.
        val form = Regex("""<form[^>]*id="designs-filter"[^>]*>""").find(body)!!.value
        assertContains(form, """hx-get="/designs"""")
        assertContains(form, """hx-target="#designs-results"""")
        assertContains(form, """hx-select="#designs-results"""")
        assertContains(body, """<div class="designs-results" id="designs-results">""")
        assertEquals(1, Regex("""id="designs-results"""").findAll(body).count())
    }

    @Test
    fun `credit=unknown lists only designs whose author is unknown, and the form keeps it (MCO-453)`() = testApplication {
        design("Iron Farm", createdBy = user.id)
        design("Piglin Bartering Farm", createdBy = user.id, author = DesignFixtures.UNKNOWN_AUTHOR)
        design("Witch Farm", createdBy = user.id, author = DesignFixtures.UNKNOWN_AUTHOR)
        designsRoute()

        val filtered = client.page("/designs?credit=unknown").flat()
        val plain = client.page("/designs").flat()

        assertContains(filtered, "Piglin Bartering Farm")
        assertFalse(filtered.contains("Iron Farm"), "a credited design is not waiting for a credit")
        assertContains(filtered, """<input type="hidden" name="credit" value="unknown">""")
        assertFalse(plain.contains("""name="credit""""))
    }

    @Test
    fun `the create entry point is visible to a user without the publishing role (MCO-291)`() = testApplication {
        designsRoute()

        // `user` holds no roles. Opening the route is not enough — the button that leads to it
        // must not be gated either, or creating stays unreachable in practice.
        val body = client.page("/designs")

        assertContains(body, "page-heading__actions")
        assertContains(body, "+ New design")
        assertContains(body, Regex("""href="/designs/create" class="btn btn--primary""""), "the page's one action, as the roadmap's + New project")
    }

    @Test
    fun `GET designs redirects unauthenticated user`() = testApplication {
        val client = createClient { followRedirects = false }
        designsRoute()

        val response = client.get("/designs")
        assertEquals(HttpStatusCode.Found, response.status)
    }

    // --- GET /designs/:ideaId ---

    @Test
    fun `a design with an unknown author says so in its meta line (MCO-453)`() = testApplication {
        val ideaId = createIdea("Piglin Bartering Farm", IdeaCategory.FARM, UNKNOWN_AUTHOR)

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                get { call.handleGetIdea() }
            }
        }

        val body = client.get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Author unknown ·")
        assertFalse(Regex("""Author unknown · [^<]*·\s*<""").containsMatchIn(body), "an unrated design ends on its date")
        assertFalse(body.contains("by Unknown", ignoreCase = true))
    }

    @Test
    fun `GET idea detail returns 200 with idea content`() = testApplication {
        val ideaId = createIdea("Iron Farm", IdeaCategory.FARM)

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                get { call.handleGetIdea() }
            }
        }

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Iron Farm")
        assertContains(body, "design-page")
        assertContains(body, "app-header")
        // The breadcrumb itself, not the nav link, which says Designs on every page.
        assertContains(body, Regex("""class="breadcrumb__item"[^>]*>Designs</a>"""))
    }

    // --- Helper ---

    // These tests exercise the hub listing, so fixtures are public. Visibility filtering has its
    // own coverage in GetIdeasByCategoryStepTest; the production default is PRIVATE.
    private fun createIdea(
        name: String,
        category: IdeaCategory,
        authorJson: String = """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""",
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility
                ) VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, 'PUBLIC')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, "Test description for $name")
                stmt.setString(3, category.name)
                stmt.setString(4, authorJson)
                stmt.setString(5, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    6,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(7, user.id)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private companion object {
        const val UNKNOWN_AUTHOR = """{"type": "app.mcorg.domain.model.idea.Author.Unknown"}"""
    }
}
