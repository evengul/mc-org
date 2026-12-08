package app.mcorg.presentation.handler.project

import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.pipeline.project.handleGetProject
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
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * MCO-294 — the plan suggests designs from the bank that cover its demand.
 *
 * The unit rules live in `FarmSuggestionsTest`; this covers the two things only the real door
 * can answer: that the suggestion reaches the rendered plan at all, and that it obeys the hub's
 * visibility rule rather than showing one user another's private designs.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class FarmSuggestionIT : WithUser() {

    private val version = MinecraftVersion.Release(1, 94, 0)
    private val cobblestone = Item("minecraft:cobblestone", "Cobblestone")
    private val glassBottle = Item("minecraft:glass_bottle", "Glass Bottle")

    /** Farm-scale in the fixtures below, and produced by nothing in the bank. */
    private val oakLog = Item("minecraft:oak_log", "Oak Log")

    private var worldId: Int = 0
    private var projectId: Int = 0
    private var myFarmIdea: Int = 0
    private var strangersIdea: Int = 0
    private var smallIdea: Int = 0

    @BeforeAll
    fun setup() {
        val stored = runBlocking {
            StoreMinecraftDataStep.process(
                ServerData(
                    version = version,
                    items = listOf(cobblestone, glassBottle, oakLog),
                    sources = listOf(
                        ResourceSource(
                            type = ResourceSource.SourceType.LootTypes.BLOCK,
                            filename = "blocks/stone.json",
                            producedItems = listOf(cobblestone to ResourceQuantity.ItemQuantity(1))
                        ),
                        ResourceSource(
                            type = ResourceSource.SourceType.LootTypes.BLOCK,
                            filename = "blocks/glass_bottle.json",
                            producedItems = listOf(glassBottle to ResourceQuantity.ItemQuantity(1))
                        ),
                        ResourceSource(
                            type = ResourceSource.SourceType.LootTypes.BLOCK,
                            filename = "blocks/oak_log.json",
                            producedItems = listOf(oakLog to ResourceQuantity.ItemQuantity(1))
                        ),
                    )
                )
            )
        }
        assertIs<Result.Success<*>>(stored)

        worldId = createWorld("FarmSuggestion IT World")
        projectId = createProject(worldId, "Storage System")
        // Comfortably farm-scale (the default threshold is 1,728).
        createResourceGathering(projectId, cobblestone, required = 75_151)
        createResourceGathering(projectId, glassBottle, required = 216)

        myFarmIdea = createIdea("231k Cobblestone farm", ownerId = user.id, public = false)
        addProduction(myFarmIdea, cobblestone.id, 924_000)

        // Sub-threshold on its only output: the plan wants 216 bottles, which is no reason to
        // build anything.
        smallIdea = createIdea("Bottle trickle", ownerId = user.id, public = false)
        addProduction(smallIdea, glassBottle.id, 785)
    }

    @Test
    fun `a design covering farm-scale demand is suggested on the plan`() = testApplication {
        setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "plan-farm-scale")
        assertContains(body, "231k Cobblestone farm")
        assertContains(body, "75,151")
        // Since MCO-459 the row's action is a checkbox feeding the batch form, not a link
        // straight to the review. The review is still where it leads — one step later, and
        // for every design ticked at once (BatchImportWizardIT owns that flow).
        assertContains(body, "design-select-$myFarmIdea")
        assertContains(body, "/worlds/$worldId/projects/$projectId/farm-suggestions/import")
    }

    @Test
    fun `an answered line lives under its design, not in a second list`() = testApplication {
        setupRoutes()

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        // These were briefly two sections that reprinted each other's numbers on a real plan.
        // The quantity now belongs to the design that covers it, inside the one roll-up.
        assertContains(body, "plan-farm-scale__design")
        assertContains(body, "Your designs cover 1 of them")
        assertFalse(body.contains("plan-suggestions"), "designs are not a section of their own")
        assertFalse(body.contains("No design yet"), "everything farm-scale here has a design")
    }

    @Test
    fun `farm-scale demand no design answers is called out as such`() = testApplication {
        setupRoutes()
        val bare = createProject(worldId, "Bare Build")
        createResourceGathering(bare, oakLog, required = 31_267)

        val body = client.get("/worlds/$worldId/projects/$bare") { addAuthCookie(this) }.bodyAsText()

        // Nothing in the bank makes oak logs. Not a gap in the feature — the honest answer that
        // this one gets farmed by hand, and where the bank is worth growing. With nothing
        // answered the section is exactly the roll-up MCO-401 shipped: quantities, no headings.
        assertContains(body, "31,267")
        assertContains(body, "Oak Log")
        assertFalse(body.contains("plan-farm-scale__design"), "there is no design to show")
        assertFalse(body.contains("No design yet"), "nothing to separate it from")
    }

    @Test
    fun `a project built from a design is not suggested that design`() = testApplication {
        setupRoutes()
        // The farm itself costs cobblestone to build, so its own plan matched its own design
        // and offered to import what you are standing in.
        val theFarm = createProjectFromIdea(worldId, "231k Cobblestone farm", myFarmIdea)
        createResourceGathering(theFarm, cobblestone, required = 4_000)

        val body = client.get("/worlds/$worldId/projects/$theFarm") { addAuthCookie(this) }.bodyAsText()

        assertFalse(
            body.contains("design-select-$myFarmIdea"),
            "you cannot need the design you are building",
        )
        // The demand is still farm-scale and still listed — it just has no answer now.
        assertContains(body, "4,000")
        assertFalse(body.contains("plan-farm-scale__design"), "and no design row at all")
    }

    @Test
    fun `a design whose only output is below the threshold is not suggested`() = testApplication {
        setupRoutes()

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("Bottle trickle"), "216 bottles is not a reason to build a farm")
    }

    @Test
    fun `someone else's private design is never suggested`() = testApplication {
        setupRoutes()
        val stranger = createExtraUser("farm-suggestion-stranger")
        strangersIdea = createIdea("Stranger's Cobble Farm", ownerId = stranger.id, public = false)
        addProduction(strangersIdea, cobblestone.id, 500_000)

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(
            body.contains("Stranger's Cobble Farm"),
            "the bank is public designs plus your own — the hub's rule (MCO-291), shared not re-derived",
        )
    }

    @Test
    fun `a design this world's version cannot import is never suggested`() = testApplication {
        setupRoutes()
        // The world runs 1.94.0. Offering this would end at the import's own version check —
        // "Idea is not compatible with the world's Minecraft version" — after the user ticked it.
        val tooNew = createIdea("Next-version Cobble Farm", ownerId = user.id, public = false, range = SINCE_1_95)
        addProduction(tooNew, cobblestone.id, 600_000)

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("Next-version Cobble Farm"))
        assertContains(body, "231k Cobblestone farm", message = "a design for any version still is")

        deleteIdea(tooNew)
    }

    @Test
    fun `a design whose version range will not decode costs only itself`() = testApplication {
        setupRoutes()
        val broken = createIdea("Unreadable Cobble Farm", ownerId = user.id, public = false, range = """{"type":"nonsense"}""")
        addProduction(broken, cobblestone.id, 700_000)

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("Unreadable Cobble Farm"))
        assertContains(body, "231k Cobblestone farm", message = "one bad row must not take every suggestion with it")

        deleteIdea(broken)
    }

    /** MCO-454: a world in a with-changes range is never hidden from suggestions, and says so. */
    @Test
    fun `a design that needs changes in this world is suggested with its caveat`() = testApplication {
        setupRoutes()
        val versions = DesignVersionsJson.encode(
            DesignVersions.Some(
                listOf(
                    VersionSpan(from = MinecraftVersion.Release(1, 95, 0)),
                    VersionSpan(from = MinecraftVersion.Release(1, 90, 0), to = MinecraftVersion.Release(1, 94, 9), withChanges = true),
                ),
                note = "Before 1.95 the hoppers face the other way.",
            )
        )
        val changed = createIdea("Older Cobble Farm", ownerId = user.id, public = false, range = versions)
        addProduction(changed, cobblestone.id, 950_000)

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Older Cobble Farm")
        assertContains(body, "with changes on 1.94")

        deleteIdea(changed)
    }

    /** MCO-484: the world's setting leaves dupers out of its suggestions, and nothing else. */
    @Test
    fun `a world that leaves dupers out is not suggested them, and dupers are suggested by default`() = testApplication {
        setupRoutes()
        val tntDuper = createIdea("TNT Cobble Farm", ownerId = user.id, public = false)
        addProduction(tntDuper, cobblestone.id, 990_000)
        markDupes(tntDuper, tnt = true, blocks = false)
        val blockDuper = createIdea("Cobble Duper", ownerId = user.id, public = false)
        addProduction(blockDuper, cobblestone.id, 980_000)
        markDupes(blockDuper, tnt = false, blocks = true)

        try {
            val byDefault = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()
            assertContains(byDefault, "TNT Cobble Farm")
            assertContains(byDefault, "Cobble Duper")

            setSuggestedDupers(tnt = true, blocks = false)
            val noBlocks = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()
            assertContains(noBlocks, "TNT Cobble Farm")
            assertFalse(noBlocks.contains("Cobble Duper"))
            assertContains(noBlocks, "231k Cobblestone farm", message = "a design that dupes nothing is never left out")

            setSuggestedDupers(tnt = false, blocks = true)
            val noTnt = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()
            assertFalse(noTnt.contains("TNT Cobble Farm"))
            assertContains(noTnt, "Cobble Duper")
        } finally {
            setSuggestedDupers(tnt = true, blocks = true)
            deleteIdea(tntDuper)
            deleteIdea(blockDuper)
        }
    }

    @Test
    fun `published, the same design is suggested to everyone`() = testApplication {
        setupRoutes()
        val stranger = createExtraUser("farm-suggestion-publisher")
        val published = createIdea("Published Cobble Farm", ownerId = stranger.id, public = true)
        addProduction(published, cobblestone.id, 400_000)

        val body = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Published Cobble Farm")

        deleteIdea(published)
    }

    @Test
    fun `a farm recorded by hand is not suggested a design for what it produces`() {
        // MCO-458's second door. `a project built from a design is not suggested that design`
        // covers the import door, which excludes by project_idea_id; a farm recorded through
        // MCO-298 has no such id, and used to be offered a design for its own output.
        val world = createWorld("Recorded farm world")
        val theFarm = createProject(world, "Hand-recorded Cobble Farm")
        addProjectProduction(theFarm, cobblestone, rate = 231_000)
        createResourceGathering(theFarm, cobblestone, required = 4_000)

        testApplication {
            setupRoutes()

            val body = client.get("/worlds/$world/projects/$theFarm") { addAuthCookie(this) }.bodyAsText()

            assertFalse(
                body.contains("231k Cobblestone farm"),
                "it produces cobblestone; a cobblestone design answers nothing it needs",
            )
            assertFalse(body.contains("plan-farm-scale__design"), "and so no design row at all")
            // The demand itself is untouched — still farm-scale, still listed, just unanswered.
            assertContains(body, "4,000")
        }
    }

    @Test
    fun `a farm already planned is not offered as an import`() {
        // MCO-461. The identical fixture to `a design covering farm-scale demand is suggested
        // on the plan` — which is the control showing the design *would* appear — plus a farm
        // the world has already filed. MCO-299's notice and the suggestion cannot both claim
        // the cobblestone.
        val world = createWorld("Planned farm world")
        val build = createProject(world, "Storage System")
        createResourceGathering(build, cobblestone, required = 75_151)

        val plannedFarm = createProject(world, "Filed Cobble Farm")
        addProjectProduction(plannedFarm, cobblestone, rate = 231_000)

        testApplication {
            setupRoutes()

            val body = client.get("/worlds/$world/projects/$build") { addAuthCookie(this) }.bodyAsText()

            assertContains(body, "plan-pending-farms")
            assertContains(body, "Filed Cobble Farm")
            assertFalse(
                body.contains("231k Cobblestone farm"),
                "the notice says it is coming; offering to import a second cobble farm contradicts it",
            )
            assertFalse(
                body.contains("plan-farm-scale__batch"),
                "with nothing to suggest there is no batch to open",
            )
        }
    }

    @Test
    fun `two designs covering the same demand are one choice, not two rows`() {
        // MCO-483, the shape that filed it: the YAMS panel offered a 71k and a 72k Ice Farm as
        // peer checkboxes for the same 20,611 Ice, under a button reading "Review selected
        // designs". Same shape here on oak logs — created and deleted inside this test, so the
        // class fixture keeps its "nothing in the bank makes oak logs" meaning.
        val world = createWorld("Two designs world")
        val build = createProject(world, "Log Cabin")
        // Oak logs, because nothing else in this class's bank makes them — the cobblestone
        // fixtures would join the group and turn a pair into a trio.
        createResourceGathering(build, oakLog, required = 20_611)

        val slower = createIdea("71k Tree Farm", ownerId = user.id, public = false)
        addProduction(slower, oakLog.id, 71_000)
        val faster = createIdea("72k Tree Farm", ownerId = user.id, public = false)
        addProduction(faster, oakLog.id, 72_000)

        try {
            testApplication {
                setupRoutes()

                val body = client.get("/worlds/$world/projects/$build") { addAuthCookie(this) }.bodyAsText()

                assertEquals(
                    1,
                    body.split("data-farm-choice").size - 1,
                    "one demand is one row, whatever the bank offers for it",
                )
                assertContains(body, "1 other design covers this")
                // The recommendation is stated, not merely picked — a 1.4% rate gap is not
                // something a reader can infer from two names.
                // 20,611 at 71k/h and at 72k/h both round to ~17 min, so the sentence says the
                // gap is a hair rather than printing the same figure on both sides of "against".
                assertContains(body, "Fastest of 2 designs that cover this, though only just")
                assertContains(body, "72k Tree Farm")
                assertContains(body, "71k Tree Farm")
                // Both are still selectable: the alternative is folded away, not dropped.
                assertContains(body, "design-select-$faster")
                assertContains(body, "design-select-$slower")
            }
        } finally {
            deleteIdea(slower)
            deleteIdea(faster)
        }
    }

    // ---- routing ----------------------------------------------------------------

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
                }
            }
        }
    }

    // ---- fixtures ----------------------------------------------------------------

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = version)
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, name: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setString(3, ProjectState.OPEN.name)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createProjectFromIdea(worldId: Int, name: String, ideaId: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension, project_idea_id) " +
                    "VALUES (?, ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD', ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createResourceGathering(projectId: Int, item: Item, required: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, required)
            }
        ).process(Unit)
    }

    private fun addProjectProduction(projectId: Int, item: Item, rate: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_productions (project_id, item_id, name, rate_per_hour) VALUES (?, ?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, rate)
            }
        ).process(Unit)
    }

    private fun createIdea(name: String, ownerId: Int, public: Boolean, range: String = ANY_VERSION): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (name, description, category, author, difficulty, minecraft_version_range,
                                   category_data, created_by, visibility)
                VALUES (?, 'test idea', 'FARM', '{"type":"app.mcorg.domain.model.idea.Author.SingleAuthor","name":"tester"}'::jsonb, 'EASY',
                        ?::jsonb, '{}'::jsonb, ?, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, range)
                stmt.setInt(3, ownerId)
                stmt.setString(4, if (public) "PUBLIC" else "PRIVATE")
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addProduction(ideaId: Int, itemId: String, rate: Int) = runBlocking {
        val modeId = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position) VALUES (?, 'Default', 0) RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, ideaId) }
        ).process(Unit).let { (it as Result.Success).value }

        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, modeId)
                stmt.setString(2, itemId)
                stmt.setInt(3, rate)
            }
        ).process(Unit)
    }

    private fun markDupes(ideaId: Int, tnt: Boolean, blocks: Boolean) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE ideas SET dupes_tnt = ?, dupes_blocks = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setBoolean(1, tnt)
                stmt.setBoolean(2, blocks)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit)
    }

    private fun setSuggestedDupers(tnt: Boolean, blocks: Boolean) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE world SET suggest_tnt_dupers = ?, suggest_block_dupers = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setBoolean(1, tnt)
                stmt.setBoolean(2, blocks)
                stmt.setInt(3, worldId)
            }
        ).process(Unit)
    }

    private fun deleteIdea(ideaId: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.delete("DELETE FROM ideas WHERE id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, ideaId) }
        ).process(Unit)
    }

    private companion object {
        const val ANY_VERSION = """{"type":"app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
        const val SINCE_1_95 = """{"type":"app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded",""" +
            """"from":{"type":"app.mcorg.domain.model.minecraft.MinecraftVersion.Release","minor":95,"patch":0}}"""
    }
}
