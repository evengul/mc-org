package app.mcorg.presentation.handler.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.pipeline.idea.single.GetIdeaSharingNeedsStep
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetIdeaProductionModesStep
import app.mcorg.pipeline.idea.schematics.DroppedSchematic
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.StageSchematicsStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.storage.FileStorage
import app.mcorg.storage.S3FileStore
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.UUID
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.fail

/**
 * MCO-802 — saving a design built another way keeps the Materials list that was already there.
 *
 * The author drops a .litematic on Materials (the base list), presses "It can be built another way"
 * and drops the other build's file in the new block. A way to build it replaces the base list
 * (V2_61_0), so the base list has to become the first way's, or it is lost. Its file goes with it.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignBuiltAnotherWayIT : WithUser() {

    private lateinit var litematic: ByteArray

    @BeforeAll
    fun setUp() {
        FileStorage.useForTests(S3FileStore(GarageContainer.config))
        litematic = javaClass.getResourceAsStream("/litematica-test.litematic")!!.readBytes()
        seedItem("1.21.4", "minecraft:cobblestone", "Cobblestone (Block)")
        seedItem("1.21.4", "minecraft:stone", "Stone")
    }

    @AfterAll
    fun tearDown() {
        FileStorage.useForTests(null)
    }

    @Test
    fun `the base list becomes the first way's when a second way has its own list`() = testApplication {
        val owner = createExtraUser()
        val baseFile = stage(owner)
        val wayFile = stage(owner)

        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "Single module",
                "productionRate[0][minecraft:cobblestone]" to "1200",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "productionRate[1][minecraft:cobblestone]" to "4800",
                "modeRequirements[1][minecraft:stone]" to "256",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "single.litematic",
                "designFile" to wayFile.toString(),
                "designFileName[$wayFile]" to "four.litematic",
                "designFileVariant[$wayFile]" to "1",
            ),
        )

        val modes = modes(designId)
        assertEquals(listOf("Single module", "4 modules"), modes.map { it.name })
        assertEquals(listOf(IdeaModeKind.BUILD_TIME, IdeaModeKind.BUILD_TIME), modes.map { it.kind })
        assertEquals(mapOf("minecraft:stone" to 64), modes[0].requirements, "the base list is the first way's")
        assertEquals(mapOf("minecraft:stone" to 256), modes[1].requirements)
        assertEquals(mapOf("minecraft:cobblestone" to 1200), modes[0].rates, "its rates stay")
        assertEquals(0, baseRows(designId), "no list belongs to none of the ways")
        assertEquals(mapOf(baseFile to "Single module", wayFile to "4 modules"), variants(designId))
    }

    @Test
    fun `a first way with no name saves as Way 1, and its file says so`() = testApplication {
        val owner = createExtraUser()
        val baseFile = stage(owner)

        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "",
                "productionRate[0][minecraft:cobblestone]" to "1200",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "modeRequirements[1][minecraft:stone]" to "256",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "single.litematic",
            ),
        )

        val modes = modes(designId)
        assertEquals(listOf("Way 1", "4 modules"), modes.map { it.name })
        assertEquals(mapOf("minecraft:stone" to 64), modes[0].requirements)
        assertEquals(0, baseRows(designId))
        assertEquals(mapOf(baseFile to "Way 1"), variants(designId))
    }

    @Test
    fun `a first block with nothing in it still leaves the base list a way of its own`() = testApplication {
        // The form drops a block that says nothing about the farm, so the way with its own list
        // arrives first. The base list still needs a way to belong to.
        val owner = createExtraUser()
        val baseFile = stage(owner)

        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "modeRequirements[1][minecraft:stone]" to "256",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "single.litematic",
            ),
        )

        val modes = modes(designId)
        assertEquals(listOf("Way 1", "4 modules"), modes.map { it.name })
        assertEquals(mapOf("minecraft:stone" to 64), modes[0].requirements)
        assertEquals(mapOf("minecraft:stone" to 256), modes[1].requirements)
        assertEquals(0, baseRows(designId))
        assertEquals(mapOf(baseFile to "Way 1"), variants(designId))
    }

    @Test
    fun `saving the edit form back changes nothing`() = testApplication {
        val owner = createExtraUser()
        val client = app()
        val baseFile = stage(owner)
        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "",
                "productionRate[0][minecraft:cobblestone]" to "1200",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "modeRequirements[1][minecraft:stone]" to "256",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "single.litematic",
            ),
            client,
        )
        val before = modes(designId)

        val edit = client.get("/designs/$designId/edit") { addAuthCookie(this, owner) }.bodyAsText()
        val resaved = client.submitForm("/designs/$designId/edit", formFields(edit)) { addAuthCookie(this, owner); header("HX-Request", "true") }
        assertEquals(HttpStatusCode.OK, resaved.status, resaved.bodyAsText())

        assertEquals(before.map { Triple(it.name, it.kind, it.requirements) }, modes(designId).map { Triple(it.name, it.kind, it.requirements) })
        assertEquals(0, baseRows(designId))
        assertEquals(mapOf(baseFile to "Way 1"), variants(designId))
    }

    @Test
    fun `ways that are all ways to run it keep the base list as it is`() = testApplication {
        val owner = createExtraUser()
        val baseFile = stage(owner)

        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "Slow",
                "productionRate[0][minecraft:cobblestone]" to "1200",
                "productionMode[1][kind]" to "RUNTIME",
                "productionMode[1][name]" to "Fast",
                "productionRate[1][minecraft:cobblestone]" to "2400",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "single.litematic",
            ),
        )

        val modes = modes(designId)
        assertEquals(listOf(IdeaModeKind.RUNTIME, IdeaModeKind.RUNTIME), modes.map { it.kind })
        assertEquals(listOf(emptyMap<String, Int>(), emptyMap()), modes.map { it.requirements })
        assertEquals(1, baseRows(designId))
        assertNull(variants(designId).getValue(baseFile))
    }

    // --- MCO-804: Materials by way ---------------------------------------------------------------

    @Test
    fun `pressing It can be built another way hands the dropped list to the first way, in Materials (WA4)`() = testApplication {
        val owner = createExtraUser()
        val baseFile = stage(owner)
        val client = app()

        val response = client.submitForm(
            "/designs/create/ways",
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "itemRequirements[minecraft:stone]" to "64",
                "productionMode[0][kind]" to "RUNTIME",
                "productionMode[0][name]" to "",
                "productionMode[0][position]" to "0",
                "productionRate[0][minecraft:cobblestone]" to "924000",
                "designFile" to baseFile.toString(),
                "designFileName[$baseFile]" to "cobble.litematic",
            ),
        ) { addAuthCookie(this, owner); header("HX-Request", "true") }
        val html = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status, html)
        val materials = html.substringAfter("hx-target=\"#design-materials\"").substringBefore("</template>")
        assertTrue(materials.contains("One list for each way to build it."), materials)
        assertTrue(materials.contains("name=\"modeRequirements[0][minecraft:stone]\" value=\"64\""), "the list is the first way's")
        assertFalse(materials.contains("itemRequirements["), "no list that is no way's")
        assertTrue(materials.contains("Way 1, not named yet") && materials.contains("Way 2, not named yet"))
        val ways = html.substringAfter("hx-target=\"#draft-productions\"").substringBefore("</template>")
        assertTrue(ways.contains("name=\"productionMode[0][kind]\" value=\"BUILD_TIME\""), "the first way is a way to build it")
        assertTrue(ways.contains("name=\"productionMode[1][kind]\" value=\"BUILD_TIME\""))
        assertTrue(ways.contains("Name the first way too. The list you dropped is its list now."))
        val files = html.substringAfter("hx-target=\"#design-files-list\"").substringBefore("</template>")
        assertTrue(files.contains("name=\"designFileVariant[$baseFile]\" value=\"0\""), "its file goes with it")
    }

    @Test
    fun `unnamed ways save as Way 1 and Way 2, and a file dropped on Way 2 is stored as Way 2's`() = testApplication {
        val owner = createExtraUser()
        val first = stage(owner)
        val second = stage(owner)
        val client = app()

        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "productionMode[0][kind]" to "BUILD_TIME",
                "productionMode[0][name]" to "",
                "productionMode[0][position]" to "0",
                "modeRequirements[0][minecraft:stone]" to "256",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "",
                "productionMode[1][position]" to "1",
                "modeRequirements[1][minecraft:stone]" to "64",
                "designFile" to first.toString(),
                "designFileName[$first]" to "four.litematic",
                "designFileVariant[$first]" to "0",
                "designFile" to second.toString(),
                "designFileName[$second]" to "one.litematic",
                "designFileVariant[$second]" to "1",
            ),
            client,
        )

        assertEquals(listOf("Way 1", "Way 2"), modes(designId).map { it.name })
        assertEquals(mapOf(first to "Way 1", second to "Way 2"), variants(designId))
        assertEquals(listOf(SharingNeed.WAY_NAMES), sharingNeedsOf(designId).filter { it == SharingNeed.WAY_NAMES })

        // The edit form reads the stand-ins back as unnamed, and resaving keeps them.
        val edit = client.get("/designs/$designId/edit") { addAuthCookie(this, owner) }.bodyAsText()
        assertTrue(edit.contains("Way 2, not named yet"), "a stand-in is not shown as a chosen name")
        assertTrue(edit.contains("Unnamed ways save as Way 1 and Way 2. To share it, each way needs a name."))
        val resaved = client.submitForm("/designs/$designId/edit", formFields(edit)) { addAuthCookie(this, owner); header("HX-Request", "true") }
        assertEquals(HttpStatusCode.OK, resaved.status, resaved.bodyAsText())
        assertEquals(listOf("Way 1", "Way 2"), modes(designId).map { it.name })
        assertEquals(mapOf(first to "Way 1", second to "Way 2"), variants(designId))
    }

    @Test
    fun `a refused save keeps each file under its way when the ways are drawn again`() = testApplication {
        // The empty way is dropped from the re-render, so "4 modules" is drawn at index 0. Its file
        // was posted with index 1 and has to follow it there.
        val owner = createExtraUser()
        val file = stage(owner)
        val response = app().submitForm(
            "/designs/create",
            form(
                "category" to "FARM",
                "productionMode[0][kind]" to "BUILD_TIME",
                "productionMode[0][name]" to "",
                "productionMode[0][position]" to "0",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "productionMode[1][position]" to "1",
                "modeRequirements[1][minecraft:stone]" to "256",
                "designFile" to file.toString(),
                "designFileName[$file]" to "four.litematic",
                "designFileVariant[$file]" to "1",
            ),
        ) { addAuthCookie(this, owner); header("HX-Request", "true") }
        val html = response.bodyAsText()

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status, html)
        assertTrue(html.contains("name=\"modeRequirements[0][minecraft:stone]\""), "4 modules is drawn at index 0")
        assertTrue(html.contains("name=\"designFileVariant[$file]\" value=\"0\""), "its file follows it")
    }

    @Test
    fun `named ways need no name to be shared`() = testApplication {
        val owner = createExtraUser()
        val designId = save(
            owner,
            form(
                "name" to "Cobble farm",
                "category" to "FARM",
                "productionMode[0][kind]" to "BUILD_TIME",
                "productionMode[0][name]" to "4 modules",
                "modeRequirements[0][minecraft:stone]" to "256",
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "1 module",
                "modeRequirements[1][minecraft:stone]" to "64",
            ),
        )

        assertFalse(SharingNeed.WAY_NAMES in sharingNeedsOf(designId))
    }

    @Test
    fun `a way's summary reads its own list and says which file it came from`() = testApplication {
        val owner = createExtraUser()
        val file = UUID.randomUUID()
        val response = app().submitForm(
            "/designs/create/materials-summary?mode=1",
            form(
                "modeRequirements[0][minecraft:stone]" to "999",
                "modeRequirements[1][minecraft:cobblestone]" to "1600",
                "designFile" to file.toString(),
                "designFileName[$file]" to "one.litematic",
                "designFileVariant[$file]" to "1",
            ),
        ) { addAuthCookie(this, owner); header("HX-Request", "true") }
        val html = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status, html)
        assertTrue(html.contains("id=\"draft-materials-summary-1\""), html)
        assertTrue(html.contains("1 material · 1600 items") || html.contains("1 material · 1,600 items"), html)
        assertTrue(html.contains("From one.litematic."), html)
    }

    // --- MCO-805: saved down to one way, the design has one list (board WR3) -----------------------

    @Test
    fun `saved down to one way to build it, its list is the base list and the way runs it under its name`() = testApplication {
        val owner = createExtraUser()
        val client = app()
        val (designId, kept) = twoWaysThenRemoveOne(owner, client)

        val modes = modes(designId)
        assertEquals(listOf("1 module"), modes.map { it.name }, "the way keeps its name")
        assertEquals(listOf(IdeaModeKind.RUNTIME), modes.map { it.kind })
        assertEquals(mapOf("minecraft:cobblestone" to 231_000), modes.single().rates, "and its rates")
        assertEquals(emptyMap(), modes.single().requirements)
        assertEquals(mapOf("minecraft:stone" to 256), baseList(designId), "its list is the design's")
        assertEquals(mapOf<UUID, String?>(kept to null), variants(designId), "its file names no way, and the removed way's file is gone")
    }

    @Test
    fun `the design page shows a design saved down to one way as one list`() = testApplication {
        val owner = createExtraUser()
        val client = app()
        val (designId) = twoWaysThenRemoveOne(owner, client)

        val page = client.get("/designs/$designId") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(page, "1 material · 256 items")
        assertFalse(page.contains("design-materials__variant"), "no list is headed by a way")
        assertFalse(page.contains("Built 2 ways"))
    }

    @Test
    fun `the import review shows a design saved down to one way as one list`() = testApplication {
        val owner = createExtraUser()
        val client = app()
        val (designId) = twoWaysThenRemoveOne(owner, client)
        val worldId = runBlocking {
            CreateWorldStep(owner).process(CreateWorldInput(name = "Down to one", description = "test", version = MinecraftVersion.fromString("1.21.4"))).getOrThrow()
        }

        val review = client.get("/designs/$designId/import/review?worldId=$worldId") { addAuthCookie(this, owner) }
        assertEquals(HttpStatusCode.OK, review.status)
        val body = review.bodyAsText()
        assertContains(body, "minecraft:stone=256")
        assertFalse(body.contains("This design can be built more than one way"))
    }

    @Test
    fun `the edit form reads a design saved down to one way as one list, and saving it back changes nothing`() = testApplication {
        val owner = createExtraUser()
        val client = app()
        val (designId, kept) = twoWaysThenRemoveOne(owner, client)

        val edit = client.get("/designs/$designId/edit") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(edit, "data-mode-count=\"1\"")
        assertContains(edit, "name=\"itemRequirements[minecraft:stone]\"")
        assertContains(edit, "name=\"productionMode[0][kind]\" value=\"RUNTIME\"", message = "no way has a list of its own")

        val resaved = client.submitForm("/designs/$designId/edit", formFields(edit)) { addAuthCookie(this, owner); header("HX-Request", "true") }
        assertEquals(HttpStatusCode.OK, resaved.status, resaved.bodyAsText())
        assertEquals(listOf("1 module" to IdeaModeKind.RUNTIME), modes(designId).map { it.name to it.kind })
        assertEquals(mapOf("minecraft:stone" to 256), baseList(designId))
        assertEquals(mapOf<UUID, String?>(kept to null), variants(designId))
    }

    /**
     * A design built two ways, each with its file, then saved with the second way's inputs left
     * out, as the form posts a removed way. The second way's file is still listed, as it is while
     * Materials shows it struck through. Returns the design, the kept way's file and the removed one's.
     */
    private suspend fun ApplicationTestBuilder.twoWaysThenRemoveOne(owner: TokenProfile, client: HttpClient): Triple<Int, UUID, UUID> {
        val oneFile = stage(owner)
        val fourFile = stage(owner)
        val way0 = arrayOf(
            "name" to "Cobble farm",
            "category" to "FARM",
            "productionMode[0][kind]" to "BUILD_TIME",
            "productionMode[0][name]" to "1 module",
            "productionRate[0][minecraft:cobblestone]" to "231000",
            "modeRequirements[0][minecraft:stone]" to "256",
            "designFile" to oneFile.toString(),
            "designFileName[$oneFile]" to "one.litematic",
            "designFileVariant[$oneFile]" to "0",
            "designFile" to fourFile.toString(),
            "designFileName[$fourFile]" to "four.litematic",
            "designFileVariant[$fourFile]" to "1",
        )
        val designId = save(
            owner,
            form(
                *way0,
                "productionMode[1][kind]" to "BUILD_TIME",
                "productionMode[1][name]" to "4 modules",
                "productionRate[1][minecraft:cobblestone]" to "924000",
                "modeRequirements[1][minecraft:stone]" to "1024",
            ),
            client,
        )
        assertEquals(2, modes(designId).size)

        val saved = client.submitForm("/designs/$designId/edit", form(*way0)) { addAuthCookie(this, owner); header("HX-Request", "true") }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        return Triple(designId, oneFile, fourFile)
    }

    private fun baseList(designId: Int): Map<String, Int> = runBlocking {
        (DatabaseSteps.query<Int, Map<String, Int>>(
            sql = SafeSQL.select("SELECT item_id, quantity FROM idea_item_requirements WHERE idea_id = ? AND mode_id IS NULL"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getInt(2)) } },
        ).process(designId) as Result.Success).value
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private fun sharingNeedsOf(designId: Int): List<SharingNeed> = runBlocking {
        GetIdeaSharingNeedsStep.process(designId).getOrThrow()
    }


    private suspend fun ApplicationTestBuilder.save(owner: TokenProfile, form: Parameters, client: HttpClient = app()): Int {
        val saved = client.submitForm("/designs/create", form) { addAuthCookie(this, owner); header("HX-Request", "true") }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        return saved.headers["HX-Redirect"]!!.removePrefix("/designs/").toInt()
    }

    /**
     * Every named field the edit form would post, as a browser submitting it unchanged would:
     * inputs (ticked boxes only), each select's selected option, and textareas, outside templates.
     */
    private fun formFields(page: String): Parameters {
        // A <template>'s content is inert and never submitted: it holds the rows the form's script
        // copies, with placeholders where an index or item id goes (MCO-549).
        val html = page.replace(Regex("""<template\b[\s\S]*?</template>"""), "")
        fun attrs(tag: String) = Regex("""([a-zA-Z-]+)(?:="([^"]*)")?""").findAll(tag)
            .associate { it.groupValues[1] to unescape(it.groupValues[2]) }
        return ParametersBuilder().apply {
            Regex("""<input\b([^>]*)>""").findAll(html).forEach { match ->
                val a = attrs(match.groupValues[1])
                val name = a["name"] ?: return@forEach
                val type = a["type"].orEmpty()
                if ((type == "checkbox" || type == "radio") && "checked" !in a) return@forEach
                if (type == "file" || type == "submit" || type == "button") return@forEach
                append(name, a["value"].orEmpty())
            }
            Regex("""<select\b([^>]*)>(.*?)</select>""", RegexOption.DOT_MATCHES_ALL).findAll(html).forEach { match ->
                val name = attrs(match.groupValues[1])["name"] ?: return@forEach
                val options = Regex("""<option\b([^>]*)>""").findAll(match.groupValues[2]).map { attrs(it.groupValues[1]) }.toList()
                val chosen = options.firstOrNull { "selected" in it } ?: options.firstOrNull()
                append(name, chosen?.get("value").orEmpty())
            }
            Regex("""<textarea\b([^>]*)>(.*?)</textarea>""", RegexOption.DOT_MATCHES_ALL).findAll(html).forEach { match ->
                val name = attrs(match.groupValues[1])["name"] ?: return@forEach
                append(name, unescape(match.groupValues[2]))
            }
        }.build()
    }

    private fun unescape(s: String) =
        s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun form(vararg pairs: Pair<String, String>): Parameters =
        ParametersBuilder().apply { pairs.forEach { (k, v) -> append(k, v) } }.build()

    private fun stage(owner: TokenProfile): UUID = runBlocking {
        when (val staged = StageSchematicsStep(owner.id).process(listOf(DroppedSchematic("farm.litematic", litematic)))) {
            is Result.Success -> staged.value.single().fileId
            is Result.Failure -> fail("could not stage a file: ${staged.error}")
        }
    }

    private fun modes(designId: Int): List<IdeaProductionMode> = runBlocking {
        GetIdeaProductionModesStep(designId).process(Unit).getOrThrow()
    }

    private fun variants(designId: Int): Map<UUID, String?> = runBlocking {
        GetDesignSchematicsStep.process(designId).getOrThrow().files.associate { it.file.id to it.variant }
    }

    private fun baseRows(designId: Int): Int = runBlocking {
        (DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(*) FROM idea_item_requirements WHERE idea_id = ? AND mode_id IS NULL"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(designId) as Result.Success).value
    }

    /** Rates are checked against the catalog, which a database test starts without. */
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

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
