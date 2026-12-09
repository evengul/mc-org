package app.mcorg.presentation.handler.idea

import app.mcorg.data.minecraft.extract.ItemVariantRegistry
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.ItemFacts
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.form.handleCreateDesign
import app.mcorg.pipeline.idea.form.handleGetEditDesignForm
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaEditorPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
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
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-444's done criteria, from ingestion to the design form: the catalog holds a splash potion of
 * oozing as an item of its own, and a design can say it uses 11 an hour.
 *
 * The catalog is stored the way ingestion stores it ([StoreMinecraftDataStep] with the version's
 * [ItemFacts]), from a variant registry built off a slice of the real lang file. Seeding rows by
 * hand would skip the part that hid variants before: an id outside `registries.json` reads
 * `is_item = false`, and every catalog read drops it.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignItemVariantsIT : WithUser() {

    /** A version no other test stores, so storing its whole catalog retires nobody else's rows. */
    private val version = MinecraftVersion.Release(26, 9, 44)

    private val lang = buildMap<String, String> {
        mapOf(
            "infested" to "Infestation", "oozing" to "Oozing", "healing" to "Healing",
            "fire_resistance" to "Fire Resistance", "swiftness" to "Swiftness", "water_breathing" to "Water Breathing",
        ).forEach { (effect, name) ->
            put("item.minecraft.potion.effect.$effect", "Potion of $name")
            put("item.minecraft.splash_potion.effect.$effect", "Splash Potion of $name")
        }
        put("item.minecraft.potion", "Potion")
        put("item.minecraft.splash_potion", "Splash Potion")
        put("item.minecraft.slime_ball", "Slimeball")
    }

    @BeforeAll
    fun ingest() = runBlocking {
        val variants = (ItemVariantRegistry.from(version, lang) as? Result.Success)?.value ?: fail("no variant registry")
        val bases = listOf(Item("minecraft:potion", "Potion (Item)"), Item("minecraft:splash_potion", "Splash Potion (Item)"), Item("minecraft:slime_ball", "Slimeball (Item)"))
        val serverData = ServerData(
            version = version,
            items = bases + variants.names.map { (id, name) -> Item(id, name) },
            sources = emptyList(),
            itemFacts = ItemFacts(
                itemIds = bases.map { it.id }.toSet(),
                maxStackSize = mapOf("minecraft:potion" to 1, "minecraft:splash_potion" to 1, "minecraft:slime_ball" to 64),
            ),
        )
        if (StoreMinecraftDataStep.process(serverData) is Result.Failure) fail("could not store the catalog")
    }

    /** The designs this class saves, deleted afterwards: the IT database is shared, and a catalog page holds only so many. */
    private val savedDesigns = mutableListOf<Int>()

    @AfterAll
    fun cleanUp(): Unit = runBlocking {
        if (savedDesigns.isNotEmpty()) {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM ideas WHERE id = ANY (?)"),
                parameterSetter = { stmt, _ -> stmt.setArray(1, stmt.connection.createArrayOf("integer", savedDesigns.toTypedArray())) },
            ).process(Unit)
        }
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.delete("DELETE FROM minecraft_items WHERE version = ?"),
            parameterSetter = { stmt, _ -> stmt.setString(1, version.toString()) },
        ).process(Unit)
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.delete("DELETE FROM minecraft_version WHERE version = ?"),
            parameterSetter = { stmt, _ -> stmt.setString(1, version.toString()) },
        ).process(Unit)
        Unit
    }

    @Test
    fun `a variant is stored as an item that stacks like its base`() = runBlocking {
        val row = DatabaseSteps.query<Unit, Triple<String, Boolean?, Int?>?>(
            sql = SafeSQL.select("SELECT item_name, is_item, max_stack_size FROM minecraft_items WHERE version = ? AND item_id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, version.toString())
                stmt.setString(2, "minecraft:splash_potion/oozing")
            },
            resultMapper = { rs -> if (rs.next()) Triple(rs.getString(1), rs.getObject(2) as Boolean?, rs.getObject(3) as Int?) else null },
        ).process(Unit)
        assertEquals(Result.success(Triple("Splash Potion of Oozing (Item)", true, 1)), row)
    }

    @Test
    fun `the oozing slime farm records 11 an hour of each splash potion it uses`() = testApplication {
        val user = createExtraUser("idea_reviewer")
        routes()

        val body = saveAndReopen(user) {
            append("name", "128k Oozing Slime Farm")
            append("category", "FARM")
            append("productionMode[0][kind]", "RUNTIME")
            append("productionMode[0][name]", "")
            append("productionRate[0][minecraft:slime_ball]", "128000")
            append("productionUse[0][minecraft:splash_potion/infested]", "11")
            append("productionUse[0][minecraft:splash_potion/oozing]", "11")
        }

        val uses = body.substringAfter("id=\"production-uses-0\"").substringBefore("</ul>")
        assertContains(uses, "Splash Potion of Infestation")
        assertContains(uses, "Splash Potion of Oozing")
        for (variant in listOf("infested", "oozing")) {
            assertTrue(
                Regex("""name="productionUse\[0]\[minecraft:splash_potion/$variant]"[^>]*value="11"""").containsMatchIn(body),
                "the $variant use keeps its rate",
            )
        }
    }

    @Test
    fun `a witch farm records the four potions it makes`() = testApplication {
        val user = createExtraUser("idea_reviewer")
        routes()

        val potions = listOf("healing", "fire_resistance", "swiftness", "water_breathing")
        val body = saveAndReopen(user) {
            append("name", "Witch farm")
            append("category", "FARM")
            append("productionMode[0][kind]", "RUNTIME")
            append("productionMode[0][name]", "")
            potions.forEach { append("productionRate[0][minecraft:potion/$it]", "40") }
        }

        listOf("Potion of Healing", "Potion of Fire Resistance", "Potion of Swiftness", "Potion of Water Breathing")
            .forEach { assertContains(body, it) }
        potions.forEach {
            assertTrue(Regex("""name="productionRate\[0]\[minecraft:potion/$it]"[^>]*value="40"""").containsMatchIn(body), "$it keeps its rate")
        }
    }

    private fun ApplicationTestBuilder.routes() = routing {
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

    /** Saves the form and returns the edit page it reopens to: what was stored, drawn back. */
    private suspend fun ApplicationTestBuilder.saveAndReopen(
        user: app.mcorg.domain.model.user.TokenProfile,
        fields: io.ktor.http.ParametersBuilder.() -> Unit,
    ): String {
        val saved = client.submitForm(url = "/designs/create", formParameters = Parameters.build(fields)) {
            addAuthCookie(this, user)
            header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val ideaId = saved.headers["HX-Redirect"]?.substringAfterLast("/")?.toInt()
            ?: fail("the design was not saved: ${saved.bodyAsText().take(2000)}")
        savedDesigns += ideaId
        return client.get("/designs/$ideaId/edit") { addAuthCookie(this, user) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()
    }
}
