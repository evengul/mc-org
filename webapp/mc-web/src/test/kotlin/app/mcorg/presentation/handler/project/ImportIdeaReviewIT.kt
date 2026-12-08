package app.mcorg.presentation.handler.project

import io.ktor.http.isSuccess
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.event.IdeaImported
import app.mcorg.event.ProjectCreated
import app.mcorg.event.actorDisplayName
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.user.Role
import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.ReviewedMaterial
import app.mcorg.pipeline.project.ReviewedMaterialsCodec
import app.mcorg.pipeline.project.handleImportIdea
import app.mcorg.pipeline.project.handleReviewIdeaImport
import app.mcorg.pipeline.resources.GetWorldFarmSuppliesStep
import app.mcorg.pipeline.resources.WorldFarmSuppliesInput
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.test.RecordedEvents
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.get
import io.ktor.server.routing.post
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
import kotlin.test.assertTrue

/**
 * Idea import through the review screen (MCO-306): the second import door gets the same
 * exclude-before-you-commit treatment as the schematic upload.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ImportIdeaReviewIT : WithUser() {

    private val version = MinecraftVersion.fromString("1.21.4")

    private var worldId: Int = 0
    private var ideaId: Int = 0
    private var airyIdeaId: Int = 0
    private var expensiveIdeaId: Int = 0
    private var cappedIdeaId: Int = 0
    private var wideIdeaId: Int = 0
    private var multiModeIdeaId: Int = 0
    private var unknownProductionIdeaId: Int = 0
    private var placedIdeaId: Int = 0
    private var cobbleIdeaId: Int = 0
    private var nanoCropIdeaId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld("Idea Import IT World")
        seedItem("minecraft:iron_ingot", "Iron Ingot")
        seedItem("minecraft:oak_planks", "Oak Planks")
        seedItem("minecraft:redstone", "Redstone Dust")
        seedItem("minecraft:air", "Air (Block)")
        seedItem("minecraft:water", "Water")
        seedItem("minecraft:water_bucket", "Water Bucket")
        ideaId = createIdea("Iron Farm Idea")
        addRequirement(ideaId, "minecraft:iron_ingot", 64)
        addRequirement(ideaId, "minecraft:oak_planks", 32)
        addRequirement(ideaId, "minecraft:redstone", 8)

        // The MCO-305 case, from a real idea: a schematic-derived idea whose largest row was
        // nine million air blocks — 90% of the build's material total.
        airyIdeaId = createIdea("Ghast Farm Roof")
        addRequirement(airyIdeaId, "minecraft:air", 9_389_854)
        addRequirement(airyIdeaId, "minecraft:water", 12)
        addRequirement(airyIdeaId, "minecraft:oak_planks", 64)

        // MCO-308, from the report: an idea captured from a schematic records *placed* ids.
        // Both are real catalog entries, which is why they used to survive validation and
        // land on the gathering list as rows no source produces.
        seedItem("minecraft:redstone_wire", "Redstone Wire (Block)")
        seedItem("minecraft:birch_sign", "Birch Sign")
        seedItem("minecraft:birch_wall_sign", "Birch Wall Sign (Block)")
        placedIdeaId = createIdea("Ghast Farm Wiring")
        addRequirement(placedIdeaId, "minecraft:redstone_wire", 592)
        addRequirement(placedIdeaId, "minecraft:birch_wall_sign", 1)
        addRequirement(placedIdeaId, "minecraft:redstone", 8)
        addRequirement(placedIdeaId, "minecraft:oak_planks", 64)

        // MCO-397: a curated "slow to gather" row, which must stay off the strip.
        seedItem("minecraft:elytra", "Elytra")
        expensiveIdeaId = createIdea("Elytra Wall")
        addRequirement(expensiveIdeaId, "minecraft:elytra", 3)
        addRequirement(expensiveIdeaId, "minecraft:oak_planks", 20)

        // MCO-321, from a real world-eater schematic: 55 dragon eggs, one per TNT duper. A
        // dragon egg has an ordinary block loot table, so the graph produced a source and the
        // review screen said nothing — the plan then read "0 / 55 — Break block".
        seedItem("minecraft:dragon_egg", "Dragon Egg")
        cappedIdeaId = createIdea("World Eater")
        addRequirement(cappedIdeaId, "minecraft:dragon_egg", 55)
        addRequirement(cappedIdeaId, "minecraft:oak_planks", 20)

        // MCO-315: an idea whose list is far wider than the ~466 rows that used to fit in a
        // request body. The idea door shares the review screen, so it shared the data loss.
        wideIdeaId = createIdea("Very Wide Idea")
        seedItems((1..BULK_ROWS).map { "minecraft:bulk_item_$it" to "Bulk Item $it" })
        addRequirements(wideIdeaId, (1..BULK_ROWS).map { "minecraft:bulk_item_$it" to it })

        // MCO-411: what the idea produces has to survive the import, or the farm the user just
        // imported supplies nothing and the roadmap draws no edge from it (MCO-287's model).
        addProductionMode(ideaId, "Default", listOf("minecraft:iron_ingot" to 620))

        // Two modes, no choice recorded anywhere yet: the import takes the highest-yield one
        // (ratesForImport). An unmeasured rate arrives as project_productions' own 0.
        seedItem("minecraft:bone", "Bone")
        seedItem("minecraft:blaze_rod", "Blaze Rod")
        seedItem("minecraft:blaze_powder", "Blaze Powder")
        multiModeIdeaId = createIdea("Fortress Farm")
        addRequirement(multiModeIdeaId, "minecraft:oak_planks", 10)
        addProductionMode(multiModeIdeaId, "Skeletons only", listOf("minecraft:bone" to 700))
        addProductionMode(
            multiModeIdeaId,
            "Everything on",
            listOf("minecraft:bone" to 500, "minecraft:blaze_rod" to 400, "minecraft:blaze_powder" to null),
        )

        // MCO-452, the Nano Crop Farm: one mode that eats bone meal nobody has timed. The second
        // use is an id no IT seeds, which this version cannot record.
        seedItem("minecraft:bone_meal", "Bone Meal")
        seedItem("minecraft:carrot", "Carrot")
        nanoCropIdeaId = createIdea("Nano Crop Farm")
        addRequirement(nanoCropIdeaId, "minecraft:oak_planks", 5)
        addProductionMode(nanoCropIdeaId, "Default", listOf("minecraft:carrot" to 45_910))
        addUse(nanoCropIdeaId, "Default", "minecraft:bone_meal", null)
        addUse(nanoCropIdeaId, "Default", "minecraft:mco452_unseeded_fertiliser", 10)
        addUse(multiModeIdeaId, "Everything on", "minecraft:bone_meal", 120)

        // MCO-456: an idea claiming to produce something this world's version has no item for.
        // Never seeded into minecraft_items by any IT class — the container is shared, so an id
        // used here has to stay unseeded suite-wide to keep meaning "this version has no such
        // item".
        unknownProductionIdeaId = createIdea("Shrieker Farm")
        addRequirement(unknownProductionIdeaId, "minecraft:oak_planks", 12)
        addProductionMode(
            unknownProductionIdeaId,
            "Default",
            listOf("minecraft:iron_ingot" to 90, "minecraft:sculk_shrieker" to 30),
        )

        // MCO-463, from MCO-439 finding 1: a cobblestone farm published as single/4 modules, both
        // chosen when you *build* it and costing roughly 4x apart. Before this the bank could hold
        // one material list for the pair, so one of the two was always wrong.
        //
        // It *produces* tuff rather than the cobblestone it is built from, which is a test-harness
        // constraint and not a fact about the farm. The Testcontainers database is shared across IT
        // classes, so an idea seeded here is in the idea bank every other suite queries — and
        // FarmSuggestionIT asserts that a cobblestone plan has *no* design answering it once its
        // own design is excluded. A second cobblestone producer here made that suite fail
        // depending on class order, which is exactly the suite-wide collision this file already
        // warns about for minecraft:sculk_shrieker. Requirements are unconstrained (nothing matches
        // demand against them), so the 4x cobblestone relationship that makes this a build-time
        // axis is kept where it matters.
        seedItem("minecraft:cobblestone", "Cobblestone")
        seedItem("minecraft:hopper", "Hopper")
        seedItem("minecraft:tuff", "Tuff")
        cobbleIdeaId = createIdea("Cobblestone Farm")
        addBuildTimeMode(
            cobbleIdeaId,
            "1 module",
            rates = listOf("minecraft:tuff" to 231_000),
            requirements = listOf("minecraft:cobblestone" to 400),
        )
        addBuildTimeMode(
            cobbleIdeaId,
            "4 modules",
            rates = listOf("minecraft:tuff" to 924_000),
            requirements = listOf("minecraft:cobblestone" to 1_600, "minecraft:hopper" to 256),
        )
    }

    // ---- review ------------------------------------------------------------------

    @Test
    fun `review lists the idea's requirements and creates nothing`() = testApplication {
        setupRoutes()
        val before = countProjects()

        val response = client.get("/designs/$ideaId/import/review?worldId=$worldId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Review import")
        assertContains(body, "Iron Farm Idea")
        // One field for the whole list since MCO-315, not one parameter per row.
        assertContains(body, """name="materials" value="v1;3;""")
        assertContains(body, "minecraft:iron_ingot=64")
        assertContains(body, "minecraft:oak_planks=32")
        assertFalse(body.contains("qty["), "the per-row parameters are gone")
        // The form has to carry the world through — the action URL has no room for it.
        assertContains(body, "name=\"worldId\"")
        assertEquals(before, countProjects(), "review must not create anything")
    }

    // ---- MCO-454 / MCO-484: what the design needs here, and what it dupes -------------

    @Test
    fun `a world in a with-changes range is reviewed, with the note over the project name`() = testApplication {
        setupRoutes()
        val changed = createIdea("Crafter Farm")
        addRequirement(changed, "minecraft:oak_planks", 16)
        setVersions(
            changed,
            DesignVersions.Some(
                listOf(
                    VersionSpan(from = MinecraftVersion.Release(1, 21, 5)),
                    VersionSpan(from = MinecraftVersion.Release(1, 13, 0), to = MinecraftVersion.Release(1, 21, 4), withChanges = true),
                ),
                note = "Before 1.21.5 there is no crafter.",
            ),
        )

        val response = client.get("/designs/$changed/import/review?worldId=$worldId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Needs changes on 1.21.4:")
        assertContains(body, "Before 1.21.5 there is no crafter.")
        assertTrue(body.indexOf("import-review-changes") < body.indexOf("import-review-name"), "over the project name")
    }

    @Test
    fun `a world outside every range is refused, a gap included`() = testApplication {
        setupRoutes()
        val gap = createIdea("Gap Farm")
        addRequirement(gap, "minecraft:oak_planks", 16)
        setVersions(
            gap,
            DesignVersions.Some(
                listOf(
                    VersionSpan(from = MinecraftVersion.Release(1, 17, 0), to = MinecraftVersion.Release(1, 21, 3)),
                    VersionSpan(from = MinecraftVersion.Release(1, 21, 5)),
                ),
            ),
        )

        val response = client.get("/designs/$gap/import/review?worldId=$worldId") { addAuthCookie(this) }

        assertFalse(response.status.isSuccess())
        assertFalse(response.bodyAsText().contains("Create project"))
    }

    @Test
    fun `a duper into a world that leaves it out is reviewed, with one sentence`() = testApplication {
        setupRoutes()
        val duper = createIdea("Sand Duper")
        addRequirement(duper, "minecraft:oak_planks", 16)
        setDupes(duper, tnt = false, blocks = true)

        try {
            val allowed = client.get("/designs/$duper/import/review?worldId=$worldId") { addAuthCookie(this) }.bodyAsText()
            assertFalse(allowed.contains("import-review-dupes"), "a world that suggests block dupers says nothing")

            setWorldDupers(tnt = true, blocks = false)
            val response = client.get("/designs/$duper/import/review?worldId=$worldId") { addAuthCookie(this) }

            assertEquals(HttpStatusCode.OK, response.status)
            assertContains(
                response.bodyAsText(),
                "This design dupes blocks, and Idea Import IT World leaves those out of its suggestions. Importing it here is still your call.",
            )
        } finally {
            setWorldDupers(tnt = true, blocks = true)
        }
    }

    @Test
    fun `review without a world is refused`() = testApplication {
        setupRoutes()

        val response = client.get("/designs/$ideaId/import/review") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    }

    @Test
    fun `a non-member cannot review an import into someone else's world`() = testApplication {
        setupRoutes()
        val outsider = createExtraUser("idea-review-outsider")

        val response = client.get("/designs/$ideaId/import/review?worldId=$worldId") {
            addAuthCookie(this, outsider)
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    // ---- warn early (MCO-305) ------------------------------------------------------

    @Test
    fun `air never reaches the review screen`() = testApplication {
        setupRoutes()

        val response = client.get("/designs/$airyIdeaId/import/review?worldId=$worldId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertFalse(body.contains("minecraft:air"), "air is filtered, not offered as a row")
        assertFalse(body.contains("9389854"), "and its quantity goes with it")
        assertContains(body, "minecraft:oak_planks=64", message = "the real materials still arrive")
    }

    @Test
    fun `a fluid arrives as the bucket you carry, with the cell count as context`() = testApplication {
        // MCO-396. This used to assert the opposite — water stayed as a row and was flagged
        // "Not really materials". That reading is what put `Blocked: Water — no feasible
        // source found` in the plan, because nothing produces water: it is not an item.
        setupRoutes()

        val response = client.get("/designs/$airyIdeaId/import/review?worldId=$worldId") { addAuthCookie(this) }

        val body = response.bodyAsText()
        assertContains(body, "minecraft:water_bucket=1", message = "one bucket, however many cells")
        assertFalse(body.contains("minecraft:water="), "the fluid id itself must not be a row")
        assertContains(body, "placed 12×", message = "the schematic's own number stays visible")
        assertFalse(body.contains("Not really materials"), "the warning kind is gone entirely")
    }

    @Test
    fun `placed block ids reach the review screen as the item you gather`() = testApplication {
        // MCO-308. The idea door used to take recorded ids verbatim, so `Redstone Wire
        // (Block)` x592 and `Birch Wall Sign (Block)` x1 arrived as rows — and MCO-305's strip
        // correctly, uselessly, called them creative-only. Nothing produces redstone_wire; what
        // the user needs is 592 redstone, which is an ordinary ask.
        setupRoutes()

        val response = client.get("/designs/$placedIdeaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // 592 placed + 8 already in item form: resolution sums onto the item, never overwrites.
        assertContains(body, "minecraft:redstone=600", message = "placed dust and stored dust are one row")
        assertContains(body, "minecraft:birch_sign=1", message = "a wall sign is a sign")
        assertFalse(body.contains("minecraft:redstone_wire"), "the placed id must not survive")
        assertFalse(body.contains("minecraft:birch_wall_sign"), "nor the wall variant")
        assertFalse(
            body.contains("not obtainable in survival"),
            "and with them gone the strip has nothing left to warn about",
        )
    }

    @Test
    fun `a placed id resolved away is gathered under its real item on import`() = testApplication {
        // The review screen posts back what it rendered, so the project gets the resolved rows.
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$placedIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Wiring&" + materials(
                    "minecraft:redstone" to 600,
                    "minecraft:birch_sign" to 1,
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(
            listOf("minecraft:birch_sign" to 1, "minecraft:redstone" to 600),
            readRequirements(projectId).sortedBy { it.first },
        )
    }

    @Test
    fun `a slow-to-gather row keeps its chip but never reaches the strip`() = testApplication {
        // MCO-397. An elytra is a real expedition and the row says so, but the user picked the
        // build knowing that — it is not worth a "!" above the fold. The strip is reserved for
        // creative-only rows, the one kind that asks for a decision before the import lands.
        setupRoutes()

        val response = client.get("/designs/$expensiveIdeaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }

        val body = response.bodyAsText()
        assertContains(body, "Slow to gather", message = "the row chip stays")
        assertFalse(body.contains("Expensive to gather"), "but the strip heading is gone")
        assertFalse(body.contains("class=\"callout import-review__warnings\""), "and with nothing left to say, so is the whole strip")
    }

    @Test
    fun `a hard-capped row is warned about before the project exists, and stays included`() = testApplication {
        // MCO-321. A world contains exactly one dragon egg, and only the first dragon drops it,
        // so 55 is unobtainable by any amount of gathering — but the row is a real requirement
        // (one egg per TNT duper), so there is nothing useful to offer beyond saying what kind
        // of problem this is. The warning informs; the checkbox stays ticked.
        setupRoutes()

        val response = client.get("/designs/$cappedIdeaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status, body)
        assertContains(body, "Hard limit in a world", message = "this one earns a place on the strip")
        assertContains(body, "Dragon Egg (55)")
        assertContains(body, "only from the first dragon")
        assertContains(body, "egg duplication")
        assertContains(body, "Limited supply", message = "and the row carries the chip too")
        assertFalse(
            body.contains("!minecraft:dragon_egg"),
            "the row must arrive included — an excluded one carries the codec's ! mark",
        )
    }

    @Test
    fun `an import that includes air drops it instead of creating a resource row`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        // The review screen never renders an air row, so this is a hand-rolled post — the
        // point being that "air is never a material" holds where the list becomes final too.
        val response = client.post("/designs/$airyIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Roof&" + materials(
                    "minecraft:air" to 9389854,
                    "minecraft:oak_planks" to 64,
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(listOf("minecraft:oak_planks" to 64), readRequirements(projectId))
    }

    // ---- create ------------------------------------------------------------------

    @Test
    fun `import creates the project from the reviewed rows only`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Reviewed Iron Farm&" + materials(
                    "minecraft:iron_ingot" to 64,
                    "!minecraft:oak_planks" to 32,
                    "minecraft:redstone" to 8,
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals("Reviewed Iron Farm", getProjectName(projectId))
        assertEquals(
            listOf("minecraft:iron_ingot" to 64, "minecraft:redstone" to 8),
            readRequirements(projectId),
            "oak planks were excluded on the review screen",
        )
        assertEquals(ideaId, getProjectIdeaId(projectId), "the idea link survives the review step")
    }

    @Test
    fun `import records what the idea produces`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        // The whole of MCO-411: this list was empty for every import ever made, so no imported
        // farm has ever supplied anything.
        assertEquals(listOf("minecraft:iron_ingot" to 620), readProductions(projectId))
    }

    @Test
    fun `an idea with several runtime modes brings them all, each with its own rates`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$multiModeIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:oak_planks" to 10))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        // MCO-413: the project used to keep one mode's rates and forget the rest. Every mode now
        // follows the import, and none is singled out as running (MCO-588).
        assertEquals(listOf("Skeletons only", "Everything on"), readModes(projectId))
        assertEquals(listOf("minecraft:bone" to 700), readModeProductions(projectId, "Skeletons only"))
        assertEquals(
            listOf(
                "minecraft:blaze_powder" to 0,
                "minecraft:blaze_rod" to 400,
                "minecraft:bone" to 500,
            ),
            readModeProductions(projectId, "Everything on"),
        )
        assertEquals(
            listOf("minecraft:blaze_powder", "minecraft:blaze_rod", "minecraft:bone"),
            readSuppliedItems(projectId),
            "once Done the farm supplies what every mode makes, bone once although both modes make it",
        )
    }

    @Test
    fun `what a design uses follows the import, and an unmeasured rate stays unmeasured (MCO-452)`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$nanoCropIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:oak_planks" to 5))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        // NULL, not project_productions' 0: a blank rate is "not measured", never zero. The id this
        // version has no item for is dropped rather than failing the import.
        assertEquals(listOf(Triple("minecraft:bone_meal", null as Int?, null as String?)), readUses(projectId))
        assertEquals(listOf("minecraft:carrot" to 45_910), readProductions(projectId))
        assertEquals(listOf("minecraft:carrot"), readSuppliedItems(projectId), "a farm never supplies what it uses")
    }

    @Test
    fun `each runtime mode brings its own uses (MCO-452)`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$multiModeIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:oak_planks" to 10))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(listOf(Triple("minecraft:bone_meal", 120 as Int?, "Everything on" as String?)), readUses(projectId))
    }

    @Test
    fun `the review lists what the modes supply as information, with nothing to choose`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$multiModeIdeaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }.bodyAsText()

        assertContains(body, "Supplies once Done")
        assertContains(body, "2 modes")
        assertContains(body, "Once the project is Done, the farm supplies what every mode makes.")
        // Bone is made by both modes: one row naming both, at the higher rate (MCO-646).
        assertContains(body, "Skeletons only, Everything on")
        assertContains(body, "700 / hour")
        assertFalse(body.contains("500 / hour"), "the lower of a shared item's rates is not a row of its own")
        assertFalse(body.contains("runtimeMode"), "no starting-mode field rides the form any more")
    }

    @Test
    fun `a design with one way to run it supplies without a mode column`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$ideaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }.bodyAsText()

        assertContains(body, "Supplies once Done")
        assertFalse(body.contains(">Mode<"), "one way to run it has no Mode column")
        assertFalse(body.contains("modes<"))
    }

    @Test
    fun `a design with one way to run it imports no modes at all`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(emptyList(), readModes(projectId), "one way to run it, so no modes to list")
        assertEquals(listOf("minecraft:iron_ingot" to 620), readProductions(projectId))
    }

    @Test
    fun `a production this version has no item for is reported, not fatal`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val review = client.get("/designs/$unknownProductionIdeaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }

        // The whole of MCO-456: this GET used to fail outright, so the material list — the part
        // the user was asked to review — was unreachable over a field this screen does not have.
        assertEquals(HttpStatusCode.OK, review.status)
        val body = review.bodyAsText()
        assertContains(body, "Not recorded as production")
        assertContains(body, "Sculk Shrieker")
        // Ids, not display names: the container is shared across IT classes, so whichever class
        // seeds an id first owns its name (MCO-361).
        assertContains(body, "minecraft:oak_planks=12")

        val response = client.post("/designs/$unknownProductionIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:oak_planks" to 12))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(
            listOf("minecraft:iron_ingot" to 90),
            readProductions(projectId),
            "the production this version does know about still supplies the world",
        )
    }

    // ---- already built (MCO-457) ---------------------------------------------------

    @Test
    fun `the review screen offers to record the idea as already built`() = testApplication {
        setupRoutes()

        val response = client.get("/designs/$ideaId/import/review?worldId=$worldId") { addAuthCookie(this) }

        val body = response.bodyAsText()
        assertContains(body, "This is already built in my world")
        assertContains(body, "name=\"alreadyBuilt\"")
        // Both submit labels ship; CSS picks one, so the screen still says the right thing
        // with scripting off.
        assertContains(body, "Record as built")
        assertContains(body, "Create project")
    }

    @Test
    fun `a review reached from a design goes back to the design`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$ideaId/import/review?worldId=$worldId") {
            addAuthCookie(this)
        }.bodyAsText()

        // MCO-646: ← and Cancel go back where you came from, and the meta line links the design.
        assertEquals("/designs/$ideaId", cancelHref(body))
        val meta = body.substringAfter("import-review__meta\"").substringBefore("</span>")
        assertContains(meta, "<a href=\"/designs/$ideaId\">Iron Farm Idea</a>")
        assertFalse(cancelHref(body).contains("roadmap"))
    }

    @Test
    fun `a design that lists nothing it makes, recorded as built, makes nothing`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        // MCO-646 frame I3: the roadmap's "it makes nothing" answer, given up front (MCO-727).
        val response = client.post("/designs/$airyIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Standing Ghast Roof&alreadyBuilt=on")
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()
        assertTrue(readMakesNothing(projectId))
    }

    @Test
    fun `a design that makes something, recorded as built, is not marked as making nothing`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Standing Iron Farm Too&alreadyBuilt=on")
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()
        assertFalse(readMakesNothing(projectId))
    }

    @Test
    fun `a design that lists nothing it makes, imported as a plan, is not marked`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        // Not Done, so the question of what it makes has not come up yet.
        val response = client.post("/designs/$airyIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Planned Ghast Roof&" + materials("minecraft:oak_planks" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()
        assertFalse(readMakesNothing(projectId))
    }

    @Test
    fun `a validation error from the review stays on the page`() = testApplication {
        setupRoutes()
        val before = countProjects()

        // MCO-646: the review posts with htmx, so the message lands beside the list rather than
        // replacing the review with a status page and losing every tick.
        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("!minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "[data-error-for='materials']")
        assertContains(body, "Keep at least one material to import")
        assertFalse(body.contains("<html"), "a fragment, not the status page")
        assertEquals(before, countProjects())
    }

    @Test
    fun `an already-built import lands operational, producing, with nothing to gather`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Standing Iron Farm&alreadyBuilt=on&" + materials(
                    "minecraft:iron_ingot" to 64,
                    "minecraft:oak_planks" to 32,
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        // MCO-298's lifecycle, reached through the idea door. DONE is the producing condition
        // (MCO-287), so this is what makes it supply rather than promise.
        assertEquals(
            ProjectState.DONE.name,
            readLifecycle(projectId),
        )
        assertEquals(
            listOf("minecraft:iron_ingot" to 620),
            readProductions(projectId),
            "the idea's rates are the reason to come through this door rather than the MCO-298 form",
        )
        assertEquals(
            emptyList(),
            readRequirements(projectId),
            "no invented gathering work for a build that already exists",
        )
        assertEquals(ideaId, getProjectIdeaId(projectId), "and the link back to the idea survives")
    }

    @Test
    fun `an import is announced by one IdeaImported and no ProjectCreated (MCO-701)`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Announced Iron Farm&" + materials("minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        // The owner's decision: one event per action. The bot renders idea_imported as the new
        // project, so a ProjectCreated as well would post the same project twice.
        assertEquals(emptyList(), RecordedEvents.of<ProjectCreated> { it.projectId == projectId })
        val published = RecordedEvents.of<IdeaImported> { it.projectId == projectId }
        assertEquals(1, published.size, "events published for project $projectId: $published")
        val event = published.single()
        assertEquals(worldId, event.worldId)
        assertEquals(user.id, event.actorId)
        assertEquals(user.actorDisplayName(), event.actorName)
        assertEquals(ideaId, event.ideaId)
        assertEquals("Announced Iron Farm", event.name, "the name the review screen gave the project")
        assertFalse(event.alreadyBuilt)
    }

    @Test
    fun `an already-built import says so in its announcement (MCO-701)`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Announced Standing Farm&alreadyBuilt=on&" + materials("minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(emptyList(), RecordedEvents.of<ProjectCreated> { it.projectId == projectId })
        val event = RecordedEvents.of<IdeaImported> { it.projectId == projectId }.single()
        assertTrue(event.alreadyBuilt, "the project is DONE at creation, and the announcement must not read as a plan")
    }

    @Test
    fun `an already-built import supplies the world immediately`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$multiModeIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Standing Fortress Farm&alreadyBuilt=on&" +
                    materials("minecraft:oak_planks" to 10)
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())

        // The whole of MCO-457: before it, this import arrived ACTIVE and showed up in
        // GetWorldPlannedFarmsStep as supply that "will come" — for a farm already standing.
        val supplies = runBlocking {
            GetWorldFarmSuppliesStep.process(WorldFarmSuppliesInput(worldId, excludeProjectId = -1))
        }
        assertIs<Result.Success<*>>(supplies)
        val supplied = (supplies as Result.Success).value.map { it.itemId to it.projectName }
        assertTrue(
            supplied.contains("minecraft:blaze_rod" to "Standing Fortress Farm"),
            "got $supplied",
        )
    }

    @Test
    fun `an already-built import ignores the material list instead of refusing an empty one`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        // Striking every row is refused for an ordinary import — it would import everything at
        // the moment the user asked for nothing. Here the list is moot either way, so the
        // guard must not fire: the same post with the box ticked has to succeed.
        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Struck But Built&alreadyBuilt=on&" +
                    materials("!minecraft:iron_ingot" to 64)
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()
        assertEquals(emptyList(), readRequirements(projectId))
    }

    @Test
    fun `an ordinary import still lands as work to do`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Planned Iron Farm&" + materials("minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(
            ProjectState.OPEN.name,
            readLifecycle(projectId),
            "an unticked box must leave the common case exactly as it was",
        )
        assertEquals(listOf("minecraft:iron_ingot" to 64), readRequirements(projectId))
    }

    @Test
    fun `a submission with no rows is refused rather than importing the whole idea`() = testApplication {
        setupRoutes()
        val before = countProjects()

        // Unchecking every row sends a list where every row is struck. Importing the idea's
        // full list here would do the opposite of what the user just asked for.
        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("!minecraft:iron_ingot" to 64))
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `a submission with no material list at all is refused`() = testApplication {
        setupRoutes()
        val before = countProjects()

        // Also the shape a review page rendered before MCO-315 would send. There is no
        // "import the whole idea instead" fallback, by design.
        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&qty[minecraft:iron_ingot]=64")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `an item outside the world's catalog is refused`() = testApplication {
        setupRoutes()
        val before = countProjects()

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:not_a_real_item" to 1))
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `a non-member cannot import into someone else's world`() = testApplication {
        setupRoutes()
        val outsider = createExtraUser("idea-import-outsider")
        val before = countProjects()

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this, outsider)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:iron_ingot" to 1))
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(before, countProjects())
    }

    // The world is a form field here, not a path segment, so no route plugin can gate it: the
    // pipeline's admin check is the only thing between a plain member and a new project (MCO-626).
    @Test
    fun `a plain member cannot review an import into their world`() = testApplication {
        setupRoutes()
        val member = createExtraUser("idea-review-member")
        addWorldMember(member.id, worldId, Role.MEMBER)

        val response = client.get("/designs/$ideaId/import/review?worldId=$worldId") {
            addAuthCookie(this, member)
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `a plain member cannot import into their world`() = testApplication {
        setupRoutes()
        val member = createExtraUser("idea-import-member")
        addWorldMember(member.id, worldId, Role.MEMBER)
        val before = countProjects()

        val response = client.post("/designs/$ideaId/import") {
            addAuthCookie(this, member)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&" + materials("minecraft:iron_ingot" to 1))
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(before, countProjects())
    }

    // ---- MCO-315 — a list wider than the old request-parameter cap -------------------

    @Test
    fun `an idea list far past the old 466-row cutoff imports every included row`() = testApplication {
        setupRoutes()
        val client = createClient { followRedirects = false }

        val struck = (1..BULK_ROWS).filter { it % 7 == 0 }.map { "minecraft:bulk_item_$it" }.toSet()
        val rows = (1..BULK_ROWS).map { "minecraft:bulk_item_$it" to it }

        val response = client.post("/designs/$wideIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Wide Import&" + materials(
                    *rows.map { (id, amount) -> (if (id in struck) "!$id" else id) to amount }.toTypedArray()
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        val persisted = readRequirements(projectId).toMap()
        assertEquals(BULK_ROWS - struck.size, persisted.size, "every included row is persisted")
        rows.forEach { (id, amount) ->
            if (id in struck) {
                assertFalse(id in persisted, "$id was struck and must not be persisted")
            } else {
                assertEquals(amount, persisted[id], "$id must survive the import")
            }
        }
    }

    @Test
    fun `an idea list that arrives short is refused rather than partly imported`() = testApplication {
        setupRoutes()
        val before = countProjects()

        val full = ReviewedMaterialsCodec.encode(
            (1..BULK_ROWS).map { ReviewedMaterial("minecraft:bulk_item_$it", it, included = true) }
        )
        val truncated = full.split(";").take(2 + 466).joinToString(";")

        val response = client.post("/designs/$wideIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("worldId=$worldId&name=Cut Short&${ReviewedMaterialsCodec.FIELD}=$truncated")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "466 of $BULK_ROWS")
        assertEquals(before, countProjects())
    }

    @Test
    fun `unauthenticated review is redirected`() = testApplication {
        setupRoutes()
        val unauth = createClient { followRedirects = false }

        val response = unauth.get("/designs/$ideaId/import/review?worldId=$worldId")

        assertEquals(HttpStatusCode.Found, response.status)
    }

    // ---- routing — mirrors IdeaHandler --------------------------------------------

    // ---- build-time variants (MCO-463) -------------------------------------------

    @Test
    fun `a design with two ways of building it offers the choice on the review`() = testApplication {
        setupRoutes()

        val response = client.get("/designs/$cobbleIdeaId/import/review?worldId=$worldId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "This design can be built more than one way")
        assertContains(body, "1 module")
        assertContains(body, "4 modules")
    }

    @Test
    fun `the default is the author's first variant, not the largest build`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$cobbleIdeaId/import/review?worldId=$worldId") { addAuthCookie(this) }
            .bodyAsText()

        // `position` is the author's ordering and explicitly not a ranking; defaulting to the
        // biggest producer would quietly commit someone to the 4-module build's 4x bill.
        assertContains(body, "minecraft:cobblestone=400")
        assertFalse(body.contains("minecraft:cobblestone=1600"), "the 4-module list is not the default")
        assertFalse(body.contains("minecraft:hopper=256"), "nor are its hoppers")
    }

    @Test
    fun `choosing the other variant changes the material list`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$cobbleIdeaId/import/review?worldId=$worldId&buildTimeMode=4+modules") {
            addAuthCookie(this)
        }.bodyAsText()

        assertContains(body, "minecraft:cobblestone=1600")
        assertContains(body, "minecraft:hopper=256")
        assertFalse(body.contains("minecraft:cobblestone=400"), "the single-module list is gone")
    }

    @Test
    fun `the chosen variant rides the form so the POST imports what was on screen`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$cobbleIdeaId/import/review?worldId=$worldId&buildTimeMode=4+modules") {
            addAuthCookie(this)
        }.bodyAsText()

        assertContains(body, "name=\"buildTimeMode\"")
        assertContains(body, "value=\"4 modules\"")
    }

    @Test
    fun `importing a variant records its materials and its rate, not a sibling's`() = testApplication {
        setupRoutes()

        val response = client.post("/designs/$cobbleIdeaId/import") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(
                "worldId=$worldId&name=Cobble&buildTimeMode=4+modules&" + materials(
                    "minecraft:cobblestone" to 1600,
                    "minecraft:hopper" to 256,
                )
            )
        }

        assertEquals(HttpStatusCode.SeeOther, response.status, response.bodyAsText())
        val projectId = response.headers["Location"]!!.substringAfterLast("/").toInt()

        assertEquals(
            listOf("minecraft:cobblestone" to 1600, "minecraft:hopper" to 256),
            readRequirements(projectId).sortedBy { it.first },
        )
        // The 4-module rate, because that is the build being made. Importing the single-module
        // list with the 4-module throughput would be the exact drift MCO-463 exists to stop.
        assertEquals(listOf("minecraft:tuff" to 924_000), readProductions(projectId))
    }

    @Test
    fun `a design with one material list offers no choice at all`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$ideaId/import/review?worldId=$worldId") { addAuthCookie(this) }
            .bodyAsText()

        // Every idea in the bank before MCO-463, and most after it. The screen must look exactly
        // as it did.
        assertFalse(body.contains("This design can be built more than one way"))
        assertFalse(body.contains("name=\"buildTimeMode\""))
    }

    @Test
    fun `a variant name that no longer exists falls back rather than importing nothing`() = testApplication {
        setupRoutes()

        val body = client.get("/designs/$cobbleIdeaId/import/review?worldId=$worldId&buildTimeMode=8+modules") {
            addAuthCookie(this)
        }.bodyAsText()

        // What a stale review URL looks like after the author renamed a variant.
        assertEquals(true, body.contains("minecraft:cobblestone=400"), "falls back to the author's first")
    }

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/import") {
                    get("/review") { call.handleReviewIdeaImport() }
                    post { call.handleImportIdea() }
                }
            }
        }
    }

    // ---- fixtures ------------------------------------------------------------------

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = version)
        )
        (result as Result.Success).value
    }

    private fun seedItem(itemId: String, itemName: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES ('1.21.4') ON CONFLICT DO NOTHING"),
            parameterSetter = { _, _ -> }
        ).process(Unit)
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name) VALUES ('1.21.4', ?, ?) ON CONFLICT DO NOTHING"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, itemId)
                stmt.setString(2, itemName)
            }
        ).process(Unit)
    }

    private fun createIdea(name: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                """
                INSERT INTO ideas (name, description, category, author, difficulty, minecraft_version_range, category_data, created_by)
                VALUES (?, 'test idea', 'FARM', '{"type":"app.mcorg.domain.model.idea.Author.SingleAuthor","name":"tester"}'::jsonb, 'EASY',
                        '{"type":"app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}'::jsonb, '{}'::jsonb, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, user.id)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun setVersions(ideaId: Int, versions: DesignVersions) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.update("UPDATE ideas SET minecraft_version_range = ?::jsonb WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, DesignVersionsJson.encode(versions))
                stmt.setInt(2, ideaId)
            }
        ).process(Unit)
    }

    private fun setDupes(ideaId: Int, tnt: Boolean, blocks: Boolean) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.update("UPDATE ideas SET dupes_tnt = ?, dupes_blocks = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setBoolean(1, tnt)
                stmt.setBoolean(2, blocks)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit)
    }

    private fun setWorldDupers(tnt: Boolean, blocks: Boolean) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.update("UPDATE world SET suggest_tnt_dupers = ?, suggest_block_dupers = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setBoolean(1, tnt)
                stmt.setBoolean(2, blocks)
                stmt.setInt(3, worldId)
            }
        ).process(Unit)
    }

    private fun seedItems(items: List<Pair<String, String>>) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES ('1.21.4') ON CONFLICT DO NOTHING"),
            parameterSetter = { _, _ -> }
        ).process(Unit)
        DatabaseSteps.batchUpdate<Pair<String, String>>(
            SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name) VALUES ('1.21.4', ?, ?) ON CONFLICT DO NOTHING"
            ),
            parameterSetter = { stmt, (itemId, itemName) ->
                stmt.setString(1, itemId)
                stmt.setString(2, itemName)
            }
        ).process(items)
    }

    private fun addRequirements(ideaId: Int, requirements: List<Pair<String, Int>>) = runBlocking {
        DatabaseSteps.batchUpdate<Pair<String, Int>>(
            SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, ?, ?)"),
            parameterSetter = { stmt, (itemId, quantity) ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, itemId)
                stmt.setInt(3, quantity)
            }
        ).process(requirements)
    }

    private fun addRequirement(ideaId: Int, itemId: String, quantity: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, itemId)
                stmt.setInt(3, quantity)
            }
        ).process(Unit)
    }

    private fun addWorldMember(userId: Int, worldId: Int, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, userId)
                stmt.setInt(2, worldId)
                stmt.setString(3, "member-$userId")
                stmt.setInt(4, role.level)
            }
        ).process(Unit)
        CacheManager.onMemberAdded(userId, worldId)
        CacheManager.worldMemberRole.asMap().keys
            .filter { it.startsWith("$userId:$worldId:") }
            .forEach { CacheManager.worldMemberRole.invalidate(it) }
    }

    private fun countProjects(): Int = runBlocking {
        val result = DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(*) FROM projects WHERE world_id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 }
        ).process(worldId)
        (result as Result.Success).value
    }

    private fun getProjectName(projectId: Int): String = runBlocking {
        val result = DatabaseSteps.query<Int, String>(
            sql = SafeSQL.select("SELECT name FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getString("name") }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun readMakesNothing(projectId: Int): Boolean = runBlocking {
        val result = DatabaseSteps.query<Int, Boolean>(
            sql = SafeSQL.select("SELECT makes_nothing FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getBoolean("makes_nothing") }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun cancelHref(body: String): String =
        Regex("""<a[^>]*href="([^"]+)"[^>]*>Cancel</a>""").find(body)?.groupValues?.get(1)
            ?: error("no Cancel link on the page")

    private fun readLifecycle(projectId: Int): String = runBlocking {
        val result = DatabaseSteps.query<Int, String>(
            sql = SafeSQL.select("SELECT state FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getString("state") }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun getProjectIdeaId(projectId: Int): Int = runBlocking {
        val result = DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT project_idea_id FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getInt("project_idea_id") }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun readRequirements(projectId: Int): List<Pair<String, Int>> = runBlocking {
        val result = DatabaseSteps.query<Int, List<Pair<String, Int>>>(
            sql = SafeSQL.select(
                "SELECT item_id, required FROM resource_gathering WHERE project_id = ? ORDER BY item_id"
            ),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                val rows = mutableListOf<Pair<String, Int>>()
                while (rs.next()) rows.add(rs.getString("item_id") to rs.getInt("required"))
                rows
            }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun addProductionMode(ideaId: Int, name: String, rates: List<Pair<String, Int?>>) = runBlocking {
        val modeId = DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position) " +
                    "VALUES (?, ?, (SELECT COALESCE(MAX(position) + 1, 0) FROM idea_production_modes WHERE idea_id = ?)) " +
                    "RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, name)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit).let { (it as Result.Success).value }

        DatabaseSteps.batchUpdate<Pair<String, Int?>>(
            SafeSQL.insert("INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"),
            parameterSetter = { stmt, (itemId, rate) ->
                stmt.setInt(1, modeId)
                stmt.setString(2, itemId)
                if (rate == null) stmt.setNull(3, java.sql.Types.INTEGER) else stmt.setInt(3, rate)
            }
        ).process(rates)
    }

    /**
     * A build-time variant: its own rates *and* its own material list (MCO-463, V2_61_0).
     *
     * The requirement rows carry `mode_id`, which is what makes them this variant's list rather
     * than the idea's base one. An idea with variants has no base rows at all.
     */
    private fun addBuildTimeMode(
        ideaId: Int,
        name: String,
        rates: List<Pair<String, Int?>>,
        requirements: List<Pair<String, Int>>,
    ) = runBlocking {
        val modeId = DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position, kind) " +
                    "VALUES (?, ?, (SELECT COALESCE(MAX(position) + 1, 0) FROM idea_production_modes WHERE idea_id = ?), 'BUILD_TIME') " +
                    "RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, name)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit).let { (it as Result.Success).value }

        DatabaseSteps.batchUpdate<Pair<String, Int?>>(
            SafeSQL.insert("INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"),
            parameterSetter = { stmt, (itemId, rate) ->
                stmt.setInt(1, modeId)
                stmt.setString(2, itemId)
                if (rate == null) stmt.setNull(3, java.sql.Types.INTEGER) else stmt.setInt(3, rate)
            }
        ).process(rates)

        DatabaseSteps.batchUpdate<Pair<String, Int>>(
            SafeSQL.insert(
                "INSERT INTO idea_item_requirements (idea_id, item_id, quantity, mode_id) VALUES (?, ?, ?, ?)"
            ),
            parameterSetter = { stmt, (itemId, quantity) ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, itemId)
                stmt.setInt(3, quantity)
                stmt.setInt(4, modeId)
            }
        ).process(requirements)
    }

    private fun readModes(projectId: Int): List<String> = runBlocking {
        val result = DatabaseSteps.query<Int, List<String>>(
            sql = SafeSQL.select(
                "SELECT name FROM project_production_modes WHERE project_id = ? ORDER BY position"
            ),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                val rows = mutableListOf<String>()
                while (rs.next()) rows.add(rs.getString("name"))
                rows
            }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun readSuppliedItems(projectId: Int): List<String> = runBlocking {
        val result = DatabaseSteps.query<Int, List<String>>(
            sql = SafeSQL.select(
                "SELECT item_id FROM project_supplied_items WHERE project_id = ? ORDER BY item_id"
            ),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                val rows = mutableListOf<String>()
                while (rs.next()) rows.add(rs.getString("item_id"))
                rows
            }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun readModeProductions(projectId: Int, modeName: String): List<Pair<String, Int>> = runBlocking {
        val result = DatabaseSteps.query<Unit, List<Pair<String, Int>>>(
            sql = SafeSQL.select(
                "SELECT pp.item_id, pp.rate_per_hour FROM project_productions pp " +
                    "JOIN project_production_modes m ON m.id = pp.mode_id " +
                    "WHERE m.project_id = ? AND m.name = ? ORDER BY pp.item_id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, modeName)
            },
            resultMapper = { rs ->
                val rows = mutableListOf<Pair<String, Int>>()
                while (rs.next()) rows.add(rs.getString("item_id") to rs.getInt("rate_per_hour"))
                rows
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    /** A use on the idea's mode called [modeName] (MCO-452). */
    private fun addUse(ideaId: Int, modeName: String, itemId: String, rate: Int?) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO idea_production_uses (mode_id, item_id, rate_per_hour) " +
                    "SELECT id, ?, ? FROM idea_production_modes WHERE idea_id = ? AND name = ?"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, itemId)
                if (rate == null) stmt.setNull(2, java.sql.Types.INTEGER) else stmt.setInt(2, rate)
                stmt.setInt(3, ideaId)
                stmt.setString(4, modeName)
            }
        ).process(Unit)
    }

    /** item id, rate (null when unmeasured), and the mode's name (null without modes). */
    private fun readUses(projectId: Int): List<Triple<String, Int?, String?>> = runBlocking {
        val result = DatabaseSteps.query<Int, List<Triple<String, Int?, String?>>>(
            sql = SafeSQL.select(
                "SELECT u.item_id, u.rate_per_hour, m.name FROM project_production_uses u " +
                    "LEFT JOIN project_production_modes m ON m.id = u.mode_id " +
                    "WHERE u.project_id = ? ORDER BY u.item_id"
            ),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) {
                        val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                        add(Triple(rs.getString("item_id"), rate, rs.getString("name")))
                    }
                }
            }
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun readProductions(projectId: Int): List<Pair<String, Int>> = runBlocking {
        val result = DatabaseSteps.query<Int, List<Pair<String, Int>>>(
            sql = SafeSQL.select(
                "SELECT item_id, rate_per_hour FROM project_productions WHERE project_id = ? ORDER BY item_id"
            ),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                val rows = mutableListOf<Pair<String, Int>>()
                while (rs.next()) rows.add(rs.getString("item_id") to rs.getInt("rate_per_hour"))
                rows
            }
        ).process(projectId)
        (result as Result.Success).value
    }

    /**
     * A request body carrying the whole list in one field, as the review page now sends it.
     * Prefix an id with `!` to mark the row struck.
     */
    private fun materials(vararg rows: Pair<String, Int>): String {
        val encoded = ReviewedMaterialsCodec.encode(
            rows.map { (id, amount) ->
                ReviewedMaterial(id.removePrefix("!"), amount, included = !id.startsWith("!"))
            }
        )
        return "${ReviewedMaterialsCodec.FIELD}=$encoded"
    }

    private companion object {
        /** Comfortably past the ~466 rows that used to fit in a request body. */
        const val BULK_ROWS = 600
    }
}
