package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.extract.loot.LootTableParser
import app.mcorg.data.minecraft.extract.recipe.ExtractRecipesStep
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** MCO-444: potions, tipped arrows and enchanted books as variants with ids and names of their own. */
class ItemVariantsTest {

    private val v26 = MinecraftVersion.Release(26, 2, 0)
    private val v1_18 = MinecraftVersion.release(18, 0)

    /** A slice of a real lang file: four effects in all four bases, and three enchantments. */
    private val lang: Map<String, String> = buildMap {
        val effects = mapOf(
            "healing" to "Healing", "swiftness" to "Swiftness", "infested" to "Infestation",
            "oozing" to "Oozing", "water" to "Water Bottle", "awkward" to "Awkward Potion",
            "empty" to "Uncraftable Potion", "levitation" to "Levitation",
        )
        for ((effect, name) in effects) {
            put("item.minecraft.potion.effect.$effect", if (effect in setOf("water", "awkward", "empty")) name else "Potion of $name")
            put("item.minecraft.splash_potion.effect.$effect", "Splash Potion of $name")
            put("item.minecraft.lingering_potion.effect.$effect", "Lingering Potion of $name")
            put("item.minecraft.tipped_arrow.effect.$effect", if (effect == "awkward") "Tipped Arrow" else "Arrow of $name")
        }
        put("item.minecraft.enchanted_book", "Enchanted Book")
        put("enchantment.minecraft.mending", "Mending")
        put("enchantment.minecraft.sharpness", "Sharpness")
        put("enchantment.minecraft.unbreaking", "Unbreaking")
        put("enchantment.minecraft.soul_speed", "Soul Speed")
        put("potion.potency.1", "II")
        (1..5).forEach { put("enchantment.level.$it", listOf("I", "II", "III", "IV", "V")[it - 1]) }
    }

    private fun registry(raw: Map<String, String> = lang, version: MinecraftVersion.Release = v26): ItemVariantRegistry =
        when (val result = ItemVariantRegistry.from(version, raw)) {
            is Result.Success -> result.value
            is Result.Failure -> fail("registry failed: ${result.error}")
        }

    private fun context(
        version: MinecraftVersion.Release = v26,
        enchantmentTags: Map<String, List<String>> = emptyMap(),
        potionTags: Map<String, List<String>> = emptyMap(),
    ) = registry(version = version).let { variants ->
        ExtractionContext(
            version, Path.of("/nonexistent"), variants.names, emptyMap(), variants.ids,
            variants = variants, enchantmentTags = enchantmentTags, potionTags = potionTags,
        )
    }

    @Test
    fun `the done criteria's potions have ids and names`() {
        val names = registry().names
        assertEquals("Splash Potion of Infestation (Item)", names["minecraft:splash_potion/infested"])
        assertEquals("Splash Potion of Oozing (Item)", names["minecraft:splash_potion/oozing"])
        assertEquals("Potion of Healing (Item)", names["minecraft:potion/healing"])
        assertEquals("Potion of Swiftness (Item)", names["minecraft:potion/swiftness"])
    }

    @Test
    fun `strong and long forms are their own variants, named by level and length`() {
        val names = registry().names
        assertEquals("Potion of Healing II (Item)", names["minecraft:potion/strong_healing"])
        assertEquals("Arrow of Swiftness (Item)", names["minecraft:tipped_arrow/swiftness"])
        assertEquals("Splash Potion of Swiftness (Long) (Item)", names["minecraft:splash_potion/long_swiftness"])
        assertFalse("minecraft:potion/long_healing" in names, "healing has no long form")
    }

    @Test
    fun `a potion the lang file does not name is not in the version`() {
        val names = registry().names
        assertFalse(names.keys.any { it.endsWith("/weaving") }, "weaving is not in this lang slice")
        assertFalse(names.keys.any { it.endsWith("/empty") || it.endsWith("/levitation") })
    }

    @Test
    fun `tipped arrows of potions with no effect are left out, water's is kept`() {
        val names = registry().names
        assertFalse("minecraft:tipped_arrow/awkward" in names)
        assertEquals("Arrow of Water Bottle (Item)", names["minecraft:tipped_arrow/water"])
    }

    @Test
    fun `enchanted books are every enchantment at every level, single-level ones unnumbered`() {
        val names = registry().names
        assertEquals("Enchanted Book (Mending) (Item)", names["minecraft:enchanted_book/mending/1"])
        assertEquals("Enchanted Book (Sharpness V) (Item)", names["minecraft:enchanted_book/sharpness/5"])
        assertFalse("minecraft:enchanted_book/sharpness/6" in names)
        assertEquals(1 + 5 + 3 + 3, names.keys.count { it.startsWith("minecraft:enchanted_book/") })
    }

    @Test
    fun `a lang name the tables do not know fails the version`() {
        val result = ItemVariantRegistry.from(v26, lang + ("item.minecraft.potion.effect.glowing" to "Potion of Glowing") + ("enchantment.minecraft.vigor" to "Vigor"))
        assertEquals(
            Result.failure(ExtractionFailure.UnknownItemVariants(v26, listOf("enchantment vigor", "potion effect glowing"))),
            result,
        )
    }

    @Test
    fun `the data generator's potion registry must agree with the lang-derived list`() {
        val variants = registry()
        val agreeing = variants.potions.toSet() + "empty"
        assertTrue(ItemVariantRegistry.checkPotions(v26, variants, agreeing) is Result.Success)
        assertEquals(
            Result.failure(ExtractionFailure.PotionRegistryMismatch(v26, listOf("long_healing"), listOf("water"))),
            ItemVariantRegistry.checkPotions(v26, variants, agreeing - "water" + "long_healing"),
        )
    }

    @Test
    fun `the registry keeps variants as items, so SyntheticSources does not drop them`() {
        val context = context()
        assertTrue("minecraft:splash_potion/oozing" in context.itemIds)
        assertEquals("Splash Potion of Oozing (Item)", context.nameOf("minecraft:splash_potion/oozing"))
    }

    // --- modifiers ---

    private fun modifiers(json: String): List<JsonObject> = VariantModifiers.modifiersOf(Json.parseToJsonElement(json))

    private fun resolve(item: String, json: String, context: ExtractionContext = context()): Map<String, Double> =
        when (val result = VariantModifiers.resolve(item, modifiers(json), context, "test.json")) {
            is Result.Success -> result.value.toMap()
            is Result.Failure -> fail("resolve failed: ${result.error}")
        }

    @Test
    fun `set_potion names one variant, in both modifier spellings`() {
        assertEquals(
            mapOf("minecraft:splash_potion/oozing" to 1.0),
            resolve("minecraft:splash_potion", """{"functions": [{"function": "minecraft:set_potion", "id": "minecraft:oozing"}]}"""),
        )
        assertEquals(
            mapOf("minecraft:tipped_arrow/strong_healing" to 1.0),
            resolve("minecraft:tipped_arrow", """{"modifier": {"type": "minecraft:set_potion", "id": "minecraft:strong_healing"}}"""),
        )
    }

    @Test
    fun `set_potion naming a potion the version lacks fails the file`() {
        val result = VariantModifiers.resolve(
            "minecraft:potion",
            modifiers("""{"functions": [{"function": "minecraft:set_potion", "id": "minecraft:mystery"}]}"""),
            context(), "test.json",
        )
        assertTrue(result is Result.Failure)
    }

    @Test
    fun `enchant_randomly on a book rolls the enchantment, then the level`() {
        val shares = resolve(
            "minecraft:book",
            """{"functions": [{"function": "minecraft:enchant_randomly", "options": ["minecraft:mending", "minecraft:sharpness"]}]}""",
        )
        assertEquals(0.5, shares["minecraft:enchanted_book/mending/1"])
        assertEquals(0.1, shares["minecraft:enchanted_book/sharpness/3"]!!, 1e-12)
        assertEquals(1.0, shares.values.sum(), 1e-12)
        assertFalse("minecraft:book" in shares, "an enchanted book is no longer a book")
    }

    @Test
    fun `enchant_randomly resolves an enchantment tag, and with no options takes every enchantment`() {
        val tagged = resolve(
            "minecraft:enchanted_book",
            """{"functions": [{"function": "minecraft:enchant_randomly", "options": "#minecraft:tradeable"}]}""",
            context(enchantmentTags = mapOf("#minecraft:tradeable" to listOf("#minecraft:non_treasure", "minecraft:mending"), "#minecraft:non_treasure" to listOf("minecraft:unbreaking"))),
        )
        assertEquals(setOf("mending", "unbreaking"), tagged.keys.map { it.split('/')[1] }.toSet())

        // Before 1.21 the options were implicit, and soul speed was never rolled.
        val old = resolve("minecraft:book", """{"functions": [{"function": "minecraft:enchant_randomly"}]}""", context(version = v1_18))
        assertFalse(old.keys.any { "soul_speed" in it })
        val new = resolve("minecraft:book", """{"functions": [{"function": "minecraft:enchant_randomly"}]}""")
        assertTrue(new.keys.any { "soul_speed" in it })
    }

    @Test
    fun `before 1_21 enchant_randomly named its options enchantments`() {
        val shares = resolve(
            "minecraft:book",
            """{"functions": [{"function": "minecraft:enchant_randomly", "enchantments": ["minecraft:soul_speed"]}]}""",
            context(version = v1_18),
        )
        assertEquals(setOf("minecraft:enchanted_book/soul_speed/1", "minecraft:enchanted_book/soul_speed/2", "minecraft:enchanted_book/soul_speed/3"), shares.keys)
    }

    @Test
    fun `a book enchanted any other way is an enchanted book of no known enchantment`() {
        assertEquals(
            mapOf("minecraft:enchanted_book" to 1.0),
            resolve("minecraft:book", """{"functions": [{"function": "minecraft:enchant_with_levels", "levels": 30}]}"""),
        )
        assertEquals(
            mapOf("minecraft:enchanted_book/sharpness/5" to 1.0),
            resolve("minecraft:book", """{"functions": [{"function": "minecraft:set_enchantments", "enchantments": {"minecraft:sharpness": 5}}]}"""),
        )
        assertEquals(
            mapOf("minecraft:enchanted_book" to 1.0),
            resolve("minecraft:book", """{"functions": [{"function": "minecraft:set_enchantments", "enchantments": {"minecraft:sharpness": 5, "minecraft:unbreaking": 3}}]}"""),
        )
    }

    @Test
    fun `set_random_potion rolls among the tag's potions`() {
        val shares = resolve(
            "minecraft:tipped_arrow",
            """{"functions": [{"function": "minecraft:set_random_potion", "options": "#minecraft:tradeable"}]}""",
            context(potionTags = mapOf("#minecraft:tradeable" to listOf("minecraft:oozing", "minecraft:long_swiftness"))),
        )
        assertEquals(mapOf("minecraft:tipped_arrow/oozing" to 0.5, "minecraft:tipped_arrow/long_swiftness" to 0.5), shares)
    }

    @Test
    fun `modifiers on other items change nothing`() {
        assertEquals(
            mapOf("minecraft:diamond_sword" to 1.0),
            resolve("minecraft:diamond_sword", """{"functions": [{"function": "minecraft:enchant_randomly"}]}"""),
        )
    }

    // --- where they are read ---

    @Test
    fun `a loot pool's set_potion reaches the entries in it`() = runBlocking {
        val table = Json.parseToJsonElement(
            """
            {"type": "minecraft:chest", "pools": [{
              "rolls": 2,
              "entries": [{"type": "minecraft:item", "name": "minecraft:potion"}],
              "functions": [{"function": "minecraft:set_potion", "id": "minecraft:swiftness"}]
            }, {
              "rolls": 1,
              "entries": [{"type": "minecraft:item", "name": "minecraft:book",
                           "functions": [{"function": "minecraft:enchant_randomly", "options": "minecraft:mending"}]}]
            }]}
            """.trimIndent(),
        )
        val source = when (val parsed = LootTableParser(Path.of("/nonexistent"), v26, context()).parse(table, "chests/test.json")) {
            is Result.Success -> parsed.value
            is Result.Failure -> fail("parse failed: ${parsed.error}")
        }
        assertEquals(
            mapOf(
                "minecraft:potion/swiftness" to ResourceQuantity.ExpectedYield(2.0),
                "minecraft:enchanted_book/mending/1" to ResourceQuantity.ExpectedYield(1.0),
            ),
            source.producedItems.associate { (item, quantity) -> item.id to quantity },
        )
    }

    @Test
    fun `the imbue recipe becomes one recipe per potion both arrows and lingering potions have`() {
        val recipe = ResourceSource(
            type = ResourceSource.SourceType.RecipeTypes.CRAFTING_IMBUE,
            filename = "tipped_arrow.json",
            requiredItems = listOf(
                Item("minecraft:arrow", "") to ResourceQuantity.ItemQuantity(8),
                Item("minecraft:lingering_potion", "") to ResourceQuantity.ItemQuantity(1),
            ),
            producedItems = listOf(Item("minecraft:tipped_arrow", "") to ResourceQuantity.ItemQuantity(8)),
        )
        val expanded = ExtractRecipesStep.imbueVariants(recipe, context())
        val oozing = expanded.single { it.filename == "tipped_arrow/oozing.json" }
        assertEquals(
            listOf("minecraft:arrow", "minecraft:lingering_potion/oozing"),
            oozing.requiredItems.map { it.first.id },
        )
        assertEquals(listOf("minecraft:tipped_arrow/oozing" to ResourceQuantity.ItemQuantity(8)), oozing.producedItems.map { it.first.id to it.second })
        assertFalse(expanded.any { it.filename == "tipped_arrow/awkward.json" }, "there is no awkward tipped arrow")
        assertEquals(expanded.size, expanded.map { it.filename }.toSet().size, "every source node stays unique")
    }
}
