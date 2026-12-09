package app.mcorg.pipeline.project

import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.item.Experience
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * MCO-834: a design's experience stays with the design. Importing it into a world records the items
 * it makes and nothing else, so world supply, the roadmap and the planner never hold an id the
 * graph does not know, and the review does not call experience "not in this version".
 */
class ExperienceImportTest {

    private val cod = Item("minecraft:cod", "Cod")
    private val prismarine = Item("minecraft:prismarine_shard", "Prismarine Shard")

    private fun mode(name: String, position: Int, vararg rates: Pair<String, Int?>) =
        IdeaProductionMode(id = position + 1, name = name, position = position, rates = rates.toMap())

    @Test
    fun `importing a farm that makes experience records only its items, and reports nothing missing`() {
        val idea = BasicIdeaInfo(
            id = 1,
            name = "100k Guardian XP Farm",
            description = "",
            productionRate = mapOf(cod.id to 2_000, prismarine.id to 9_000, Experience.ID to 100_000),
        )

        val result = runBlocking {
            ValidateItemIdsStep(listOf(cod, prismarine)).process(Triple(idea, emptyMap(), BuildTimeChoice()))
        }

        val imported = assertIs<Result.Success<IdeaForImport>>(result).value
        assertEquals(mapOf(cod to 2_000, prismarine to 9_000), imported.production)
        assertEquals(emptyList(), imported.unrecordableProductions)
    }

    @Test
    fun `a runtime mode's experience is left out the same way`() {
        val idea = BasicIdeaInfo(
            id = 1, name = "Guardian", description = "", productionRate = emptyMap(),
            runtimeModes = listOf(
                RuntimeModeForImport("Max", 0, rates = mapOf(cod.id to 2_000, Experience.ID to 100_000)),
                RuntimeModeForImport("Slow", 1, rates = mapOf(cod.id to 500)),
            ),
        )

        val result = runBlocking {
            ValidateItemIdsStep(listOf(cod)).process(Triple(idea, emptyMap(), BuildTimeChoice()))
        }

        val imported = assertIs<Result.Success<IdeaForImport>>(result).value
        assertEquals(mapOf(cod to 2_000), imported.runtimeModes.first().production)
        assertEquals(emptyList(), imported.unrecordableProductions)
    }

    @Test
    fun `points are not items, so they do not pick the mode a project imports`() {
        // 100,000 points would outweigh 5,000 items if the two were summed together.
        val modes = listOf(
            mode("XP", 0, cod.id to 1_000, Experience.ID to 100_000),
            mode("Fish", 1, cod.id to 5_000),
        )

        assertEquals(mapOf(cod.id to 5_000), ratesForImport(modes))
    }

    @Test
    fun `a chosen mode's experience is not one of the project's rates`() {
        val modes = listOf(mode("XP", 0, cod.id to 1_000, Experience.ID to 100_000))

        assertEquals(mapOf(cod.id to 1_000), ratesForImport(modes, chosenModeName = "XP"))
    }

    @Test
    fun `a way that makes only experience is not carried as an empty way`() {
        val modes = listOf(
            mode("Fish", 0, cod.id to 5_000),
            mode("Squid", 1, cod.id to 1_000, prismarine.id to 300),
            mode("XP only", 2, Experience.ID to 100_000),
        )

        assertEquals(listOf("Fish", "Squid"), runtimeModesForImport(modes).map { it.name })
    }

    @Test
    fun `with one item way left beside an experience way, the project keeps the one list`() {
        val modes = listOf(mode("Fish", 0, cod.id to 5_000), mode("XP only", 1, Experience.ID to 100_000))

        assertEquals(emptyList(), runtimeModesForImport(modes))
        assertEquals(mapOf(cod.id to 5_000), ratesForImport(modes))
    }
}
