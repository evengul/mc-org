package app.mcorg.pipeline.idea.form

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.isUnnamedWayName
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.presentation.templated.idea.createwizard.saveHint
import io.ktor.http.parametersOf
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCO-804 — what unnamed ways are saved as, and the form's "It can be built another way" (WA4). */
class DesignFormWaysTest {

    private fun way(name: String = "", kind: IdeaModeKind = IdeaModeKind.BUILD_TIME, requirements: Map<String, Int> = emptyMap(), formIndex: String? = null) =
        DesignFormProductionMode(name = name, kind = kind, requirements = requirements, formIndex = formIndex)

    // --- Names ----------------------------------------------------------------------------------

    @Test
    fun `unnamed ways save as Way 1 and Way 2, by where they stand`() {
        assertEquals(listOf("Way 1", "Way 2"), listOf(way(), way()).savedWayNames())
        assertEquals(listOf("4 modules", "Way 2"), listOf(way("4 modules"), way()).savedWayNames())
    }

    @Test
    fun `a typed Way 1 keeps its name, and the unnamed way takes the next one free`() {
        assertEquals(listOf("Way 2", "Way 1"), listOf(way(), way("Way 1")).savedWayNames())
    }

    @Test
    fun `a lone unnamed way stays blank, and is saved as Default`() {
        assertEquals(listOf(""), listOf(way()).savedWayNames())
    }

    @Test
    fun `the save uses those names`() {
        val data = DesignFormData(name = "Cobble", category = IdeaCategory.FARM, productionModes = listOf(way(), way("1 module"), way()))
        assertEquals(listOf("Way 1", "1 module", "Way 3"), data.toCreateInput().productionModes.map { it.name })
        assertEquals(listOf("Way 1", "Way 3"), data.unnamedWays)
    }

    @Test
    fun `a stored stand-in reads back as unnamed, and only with more than one way`() {
        assertEquals(listOf("", "1 module"), listOf(way("Way 1"), way("1 module")).withStandInNamesBlank().map { it.name })
        assertEquals(listOf("Way 1"), listOf(way("Way 1")).withStandInNamesBlank().map { it.name })
        // A lone way's Default was never chosen either: with a second way it reads "Way 1, not named yet".
        assertEquals(listOf(""), listOf(way("Default")).withStandInNamesBlank().map { it.name })
        assertEquals(listOf("Default", "1 module"), listOf(way("Default"), way("1 module")).withStandInNamesBlank().map { it.name })
        assertTrue(isUnnamedWayName("Way 12"))
        assertFalse(isUnnamedWayName("Way 1 fast"))
        assertFalse(isUnnamedWayName("Way 0"))
    }

    @Test
    fun `a file finds its way's saved name by the index it was posted under`() {
        val data = DesignFormData(productionModes = listOf(way(formIndex = "3"), way("1 module", formIndex = "0")))
        assertEquals("Way 1", data.savedWayNameOf("3"))
        assertEquals("1 module", data.savedWayNameOf("0"))
        assertNull(data.savedWayNameOf("7"))
    }

    // --- Sharing --------------------------------------------------------------------------------

    @Test
    fun `sharing asks for way names, next to materials`() {
        assertEquals(
            listOf(SharingNeed.MATERIALS, SharingNeed.WAY_NAMES, SharingNeed.CREDIT),
            sharingNeeds(hasMaterials = false, versions = app.mcorg.domain.model.idea.DesignVersions.All, hasCredit = false, hasSource = true,
                creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = true),
        )
    }

    @Test
    fun `the hint under Save says what unnamed ways save as (WA4)`() {
        val two = DesignFormData(productionModes = listOf(way(), way()))
        assertTrue(saveHint(two).startsWith("Unnamed ways save as Way 1 and Way 2. To share it, each way needs a name."), saveHint(two))
        val one = DesignFormData(productionModes = listOf(way("4 modules"), way()))
        assertTrue(saveHint(one).startsWith("An unnamed way saves as Way 2. To share it, each way needs a name."), saveHint(one))
        assertFalse(saveHint(DesignFormData(productionModes = listOf(way()))).contains("unnamed"))
    }

    // --- "It can be built another way" ---------------------------------------------------------

    @Test
    fun `the first press makes the way that was there a way to build it, with the list already dropped (WA4)`() {
        val data = DesignFormData(
            itemRequirements = mapOf("minecraft:cobblestone" to 400),
            productionModes = listOf(DesignFormProductionMode(rates = mapOf("minecraft:cobblestone" to 924000), formIndex = "0")),
        )
        val (after, owner) = data.withAnotherWayToBuildIt()
        val ways = after.productionModes!!

        assertEquals(0, owner)
        assertNull(after.itemRequirements, "no list that is no way's")
        assertEquals(listOf(IdeaModeKind.BUILD_TIME, IdeaModeKind.BUILD_TIME), ways.map { it.kind })
        assertEquals(mapOf("minecraft:cobblestone" to 400), ways[0].requirements)
        assertEquals(mapOf("minecraft:cobblestone" to 924000), ways[0].rates, "its rates stay")
        assertEquals(emptyMap(), ways[1].requirements)
        assertTrue(after.materialsByWay)
    }

    @Test
    fun `a design with no ways and no list gets two ways to build it`() {
        val (after, owner) = DesignFormData().withAnotherWayToBuildIt()
        assertEquals(2, after.productionModes!!.size)
        assertTrue(after.productionModes!!.all { it.kind == IdeaModeKind.BUILD_TIME })
        assertNull(owner)
    }

    @Test
    fun `a later press adds a way and changes nothing else`() {
        val data = DesignFormData(productionModes = listOf(way("4 modules", requirements = mapOf("minecraft:stone" to 1)), way("1 module")))
        val (after, owner) = data.withAnotherWayToBuildIt()
        assertEquals(listOf("4 modules", "1 module", ""), after.productionModes!!.map { it.name })
        assertNull(owner)
    }

    @Test
    fun `several ways to run it and no list stay ways to run it`() {
        val data = DesignFormData(productionModes = listOf(way("Fast", IdeaModeKind.RUNTIME), way("Slow", IdeaModeKind.RUNTIME)))
        val ways = data.withAnotherWayToBuildIt().data.productionModes!!
        assertEquals(listOf(IdeaModeKind.RUNTIME, IdeaModeKind.RUNTIME, IdeaModeKind.BUILD_TIME), ways.map { it.kind })
    }

    @Test
    fun `a list goes to the first way when it has none, as the save does (MCO-802)`() {
        val data = DesignFormData(
            itemRequirements = mapOf("minecraft:redstone" to 64),
            productionModes = listOf(way(kind = IdeaModeKind.RUNTIME), way("4 modules", requirements = mapOf("minecraft:stone" to 256))),
        )
        val handed = data.withBaseListOnAWay()
        assertEquals(0, handed.baseListOwner)
        assertEquals(listOf(IdeaModeKind.BUILD_TIME, IdeaModeKind.BUILD_TIME), handed.data.productionModes!!.map { it.kind })
        assertEquals(mapOf("minecraft:redstone" to 64), handed.data.productionModes!![0].requirements)
        assertNull(handed.data.itemRequirements)
    }

    @Test
    fun `a list with every way holding its own becomes a way in front`() {
        val data = DesignFormData(
            itemRequirements = mapOf("minecraft:stone" to 64),
            productionModes = listOf(way("4 modules", requirements = mapOf("minecraft:stone" to 256)), way("1 module", requirements = mapOf("minecraft:stone" to 64))),
        )
        val handed = data.withBaseListOnAWay()
        assertEquals(0, handed.baseListOwner)
        assertEquals(listOf("", "4 modules", "1 module"), handed.data.productionModes!!.map { it.name })
        assertEquals(mapOf("minecraft:stone" to 64), handed.data.productionModes!![0].requirements)
    }

    // --- Parsing --------------------------------------------------------------------------------

    @Test
    fun `the form as posted keeps a way with nothing in it yet, a save does not`() {
        val params = parametersOf(
            "productionMode[0][kind]" to listOf("BUILD_TIME"),
            "productionMode[0][position]" to listOf("0"),
            "modeRequirements[0][minecraft:stone]" to listOf("4"),
            "productionMode[1][kind]" to listOf("BUILD_TIME"),
            "productionMode[1][position]" to listOf("1"),
        )
        assertEquals(1, parseDesignForm(params).productionModes!!.size)
        val kept = parseDesignForm(params, keepEmptyWays = true).productionModes!!
        assertEquals(listOf("0", "1"), kept.map { it.formIndex })
    }
}
