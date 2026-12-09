package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.idea.DesignCreditsJson
import io.ktor.http.Parameters
import io.ktor.http.parametersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MCO-837 — credits per part of a design, beside its designer, entered as an archive post writes
 * them. "Unknown" is a state, never a name (MCO-453).
 */
class DesignCreditsTest {

    private fun params(vararg pairs: Pair<String, String>): Parameters =
        parametersOf(*pairs.map { (k, v) -> k to listOf(v) }.toTypedArray())

    /** The first design's post, as typed: "Designer: Unknown" is the "Who made it" answer. */
    private val firstDesign = arrayOf(
        "name" to "Shulker box loader",
        "category" to "FARM",
        "credit" to "unknown",
        "designCredit[0][role]" to "Optimisations",
        "designCredit[0][names]" to "Unknown",
        "designCredit[1][role]" to "6x shulker box loader",
        "designCredit[1][names]" to "",
        "designCredit[2][role]" to "Shulker box crafter",
        "designCredit[2][names]" to "AcaciaMeow, Mangelious, Oawa, viommm",
        "designCredit[3][role]" to "Inspiration",
        "designCredit[3][names]" to "Ilmango",
        "designCredit[4][role]" to "Original concept",
        "designCredit[4][names]" to "MethodZz",
    )

    @Test
    fun `the first design's credits are read as written, in order, with the designer unknown`() {
        val data = parseDesignForm(params(*firstDesign))
        assertEquals(Author.Unknown, data.author)
        assertEquals(
            listOf(
                DesignCredit("Optimisations", emptyList()),
                DesignCredit("6x shulker box loader", emptyList()),
                DesignCredit("Shulker box crafter", listOf("AcaciaMeow", "Mangelious", "Oawa", "viommm")),
                DesignCredit("Inspiration", listOf("Ilmango")),
                DesignCredit("Original concept", listOf("MethodZz")),
            ),
            data.credits,
        )
        assertEquals(data.credits, data.toCreateInput().credits)
    }

    @Test
    fun `Unknown and a deleted account are never kept as names`() {
        assertEquals(emptyList(), parseCreditNames("Unknown"))
        assertEquals(emptyList(), parseCreditNames(" unknown-user , UNKNOWN "))
        assertEquals(listOf("Oawa"), parseCreditNames("unknown-user, Oawa"))
    }

    @Test
    fun `rows keep the order they stand in, not the order their indexes sort as text`() {
        val credits = parseDesignForm(
            params(
                "designCredit[10][role]" to "Original concept",
                "designCredit[2][role]" to "Inspiration",
            )
        ).credits
        assertEquals(listOf("Inspiration", "Original concept"), credits?.map { it.role })
    }

    @Test
    fun `no rows, or only blank ones, is no credits`() {
        assertNull(parseDesignForm(params("name" to "Iron farm")).credits)
        assertNull(parseDesignForm(params("designCredit[0][role]" to " ", "designCredit[0][names]" to "")).credits)
    }

    @Test
    fun `names without a role are refused at that row, rather than dropped`() {
        val errors = runBlocking {
            (ValidateDesignFormStep.process(
                ValidateDesignFormInput(
                    params("name" to "Iron farm", "category" to "FARM", "designCredit[3][names]" to "Ilmango"),
                    "Pebblewick",
                )
            ) as Result.Success).value
        }
        // The only filled row, so the first on the re-rendered form.
        assertEquals(listOf("designCredit[0][role]"), errors.map { it.parameterName })
    }

    @Test
    fun `a refused row is drawn again with its names, and never saved`() {
        val data = parseDesignForm(
            params(
                "designCredit[0][role]" to "Inspiration",
                "designCredit[0][names]" to "Ilmango",
                "designCredit[1][role]" to "",
                "designCredit[1][names]" to "",
                "designCredit[2][role]" to "",
                "designCredit[2][names]" to "MethodZz",
            )
        )
        assertEquals(listOf(DesignCredit("Inspiration", listOf("Ilmango")), DesignCredit("", listOf("MethodZz"))), data.credits)
        assertEquals(listOf("designCredit[1][role]"), creditRowsWithoutRole(params("designCredit[0][role]" to "Inspiration", "designCredit[2][names]" to "MethodZz")))
        assertEquals(
            listOf(DesignCredit("Inspiration", listOf("Ilmango"))),
            data.copy(name = "Farm", category = app.mcorg.domain.model.idea.IdeaCategory.FARM).toCreateInput().credits,
        )
    }

    @Test
    fun `a role longer than the field allows is cut to it`() {
        val credits = parseDesignForm(params("designCredit[0][role]" to "x".repeat(5000))).credits
        assertEquals(CREDIT_ROLE_MAX, credits?.single()?.role?.length)
    }

    @Test
    fun `the first design's credits save without a refusal`() {
        val errors = runBlocking {
            (ValidateDesignFormStep.process(ValidateDesignFormInput(params(*firstDesign), "Pebblewick")) as Result.Success).value
        }
        assertEquals(emptyList(), errors)
    }

    @Test
    fun `credits round-trip through their stored JSON, and nothing stored is none`() {
        val credits = listOf(DesignCredit("Inspiration", listOf("Ilmango")), DesignCredit("Optimisations"))
        assertEquals(credits, DesignCreditsJson.decode(DesignCreditsJson.encode(credits)))
        assertEquals(emptyList(), DesignCreditsJson.decode(null))
    }
}
