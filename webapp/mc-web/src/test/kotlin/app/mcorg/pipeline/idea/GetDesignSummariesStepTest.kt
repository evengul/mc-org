package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.idea.DesignFixtures.UNKNOWN_AUTHOR
import app.mcorg.pipeline.idea.DesignFixtures.design
import app.mcorg.pipeline.idea.DesignFixtures.materials
import app.mcorg.pipeline.idea.DesignFixtures.mode
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class GetDesignSummariesStepTest : WithUser() {

    @BeforeEach
    fun setup() {
        DesignFixtures.clear()
    }

    private fun load(viewerId: Int?, unknownAuthorOnly: Boolean = false): List<DesignSummary> = runBlocking {
        GetDesignSummariesStep.process(DesignLibraryInput(viewerId, unknownAuthorOnly)).getOrThrow()
    }

    // --- Visibility (MCO-291) ---

    @Test
    fun `hides other people's private designs and shows the viewer their own`() {
        val someoneElse = createExtraUser()
        design("Public Farm", createdBy = someoneElse.id)
        design("Their Secret", createdBy = someoneElse.id, visibility = IdeaVisibility.PRIVATE)
        design("My Secret", createdBy = user.id, visibility = IdeaVisibility.PRIVATE)

        assertEquals(setOf("Public Farm", "My Secret"), load(user.id).map { it.name }.toSet())
    }

    @Test
    fun `with no viewer it falls closed to shared designs only`() {
        design("Public Farm", createdBy = user.id)
        design("My Secret", createdBy = user.id, visibility = IdeaVisibility.PRIVATE)

        assertEquals(listOf("Public Farm"), load(viewerId = null).map { it.name })
    }

    @Test
    fun `a design being edited is not in the library`() {
        design("Live", createdBy = user.id)
        design("Being edited", createdBy = user.id, active = false)

        assertEquals(listOf("Live"), load(user.id).map { it.name })
    }

    @Test
    fun `credit=unknown keeps only designs whose author is unknown, not one named Unknown (MCO-453)`() {
        design("Credited", createdBy = user.id)
        design("Piglin Bartering Farm", createdBy = user.id, author = UNKNOWN_AUTHOR)
        design("Named Unknown", createdBy = user.id, author = DesignFixtures.namedAuthor("Unknown"))

        val found = load(user.id, unknownAuthorOnly = true)

        assertEquals(listOf("Piglin Bartering Farm"), found.map { it.name })
        assertEquals(Author.Unknown, found.single().author)
    }

    // --- What a row says ---

    @Test
    fun `outputs carry every mode's items and rates, and an unmeasured rate stays null`() {
        val id = design("Piglin Bartering Farm", createdBy = user.id)
        val first = mode(id, "Default", 0, mapOf("minecraft:gravel" to 82_901, "minecraft:quartz" to null))
        val second = mode(id, "Slow", 1, mapOf("minecraft:gravel" to 40_000))

        val outputs = load(user.id).single().outputs

        assertEquals(
            setOf(
                DesignOutput(first, "minecraft:gravel", "Gravel", 82_901),
                DesignOutput(first, "minecraft:quartz", "Quartz", null),
                DesignOutput(second, "minecraft:gravel", "Gravel", 40_000),
            ),
            outputs.toSet(),
        )
        assertEquals(2, load(user.id).single().modeCount)
    }

    @Test
    fun `materials count the base list only, never a build-time variant's own list`() {
        val id = design("Cobblestone farm", createdBy = user.id)
        materials(id, mapOf("minecraft:piston" to 40, "minecraft:observer" to 12))
        val variant = mode(id, "4 modules", 0, emptyMap(), kind = "BUILD_TIME")
        materials(id, mapOf("minecraft:piston" to 160), modeId = variant)

        val summary = load(user.id).single()

        assertEquals(2, summary.materialCount)
        assertEquals(52L, summary.itemCount)
    }

    @Test
    fun `a design with no material list reads zero rather than missing`() {
        design("Sketch", createdBy = user.id)

        val summary = load(user.id).single()

        assertEquals(0, summary.materialCount)
        assertEquals(0L, summary.itemCount)
        assertEquals(emptyList(), summary.outputs)
    }
}
