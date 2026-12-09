package app.mcorg.nbt.util

import app.mcorg.domain.model.minecraft.Litematica
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import app.mcorg.nbt.tag.ByteTag
import app.mcorg.nbt.tag.CompoundTag
import app.mcorg.nbt.tag.IntTag
import app.mcorg.nbt.tag.ListTag
import app.mcorg.nbt.tag.LongListTag
import app.mcorg.nbt.tag.ShortTag
import app.mcorg.nbt.tag.StringTag
import app.mcorg.nbt.tag.Tag
import app.mcorg.pipeline.TestUtils
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Block state (MCO-708) and the two item stack formats (MCO-745), on schematics built as tag
 * trees. None of the `.litematic` fixtures was saved on 1.20.5 or later (their data versions are
 * 1343, 2730 and 2975; 1.20.5 is 3837), so the modern stack format has no real file to come from.
 */
class LitematicaStateAndStackTest {

    @Test
    fun `a cell's state decides how many items it costs`() {
        val cells = listOf(
            block("minecraft:oak_door", "half" to "lower"),
            block("minecraft:oak_door", "half" to "upper"),
            block("minecraft:red_bed", "part" to "foot"),
            block("minecraft:red_bed", "part" to "head"),
            block("minecraft:sunflower", "half" to "lower"),
            block("minecraft:sunflower", "half" to "upper"),
            block("minecraft:smooth_stone_slab", "type" to "double"),
            block("minecraft:quartz_slab", "type" to "bottom"),
            block("minecraft:candle", "candles" to "3"),
            block("minecraft:sea_pickle", "pickles" to "4"),
            block("minecraft:pink_petals", "flower_amount" to "2"),
            block("minecraft:snow", "layers" to "3"),
            // Stairs and trapdoors say `half` too, as top|bottom: one item per cell.
            block("minecraft:oak_stairs", "half" to "top"),
            block("minecraft:oak_trapdoor", "half" to "top"),
            block("minecraft:stone"),
        )

        val items = read(region(cells)).items

        assertEquals(
            mapOf(
                "minecraft:oak_door" to 1,
                "minecraft:red_bed" to 1,
                "minecraft:sunflower" to 1,
                "minecraft:smooth_stone_slab" to 2,
                "minecraft:quartz_slab" to 1,
                "minecraft:candle" to 3,
                "minecraft:sea_pickle" to 4,
                "minecraft:pink_petals" to 2,
                "minecraft:snow" to 3,
                "minecraft:oak_stairs" to 1,
                "minecraft:oak_trapdoor" to 1,
                "minecraft:stone" to 1,
            ),
            items,
        )
    }

    @Test
    fun `a door repeated across many cells costs one per lower half`() {
        val door = List(10) { block("minecraft:iron_door", "half" to "lower") } +
            List(10) { block("minecraft:iron_door", "half" to "upper") }

        assertEquals(10, read(region(door)).items["minecraft:iron_door"])
    }

    @Test
    fun `a 1_20_5 stack with an int count is counted`() {
        val chest = container(
            modernStack("minecraft:diamond", 32),
            modernStack("minecraft:redstone", 64),
        )

        val lit = read(region(listOf(block("minecraft:chest")), chest))

        assertEquals(mapOf("minecraft:diamond" to 32, "minecraft:redstone" to 64), lit.containerItems)
        assertEquals(32, lit.items["minecraft:diamond"])
    }

    @Test
    fun `a 1_20_5 stack with no count is unreadable, not one item`() {
        // The game writes `count: 1` rather than leaving it out (the 1.21.11 fixture's sword).
        val chest = container(compound("Slot" to ByteTag(0), "id" to StringTag("minecraft:totem_of_undying")))

        assertEquals(emptyMap(), read(region(listOf(block("minecraft:chest")), chest)).containerItems)
    }

    @Test
    fun `a pre-1_20_5 stack with a byte Count is still counted`() {
        val chest = container(legacyStack("minecraft:gold_ingot", 10))

        assertEquals(10, read(region(listOf(block("minecraft:chest")), chest)).containerItems["minecraft:gold_ingot"])
    }

    @Test
    fun `a stocked shulker box adds its contents, in the 1_20_5 format`() {
        val shulker = compound(
            "Slot" to ByteTag(0),
            "id" to StringTag("minecraft:shulker_box"),
            "count" to IntTag(1),
            "components" to compound(
                "minecraft:container" to list(
                    compound("slot" to IntTag(0), "item" to modernStack("minecraft:iron_ingot", 64)),
                    compound("slot" to IntTag(1), "item" to modernStack("minecraft:iron_ingot", 64)),
                ),
            ),
        )

        val items = read(region(listOf(block("minecraft:chest")), container(shulker))).containerItems

        assertEquals(mapOf("minecraft:shulker_box" to 1, "minecraft:iron_ingot" to 128), items)
    }

    @Test
    fun `a stocked shulker box adds its contents, in the pre-1_20_5 format`() {
        val shulker = compound(
            "Slot" to ByteTag(0),
            "id" to StringTag("minecraft:shulker_box"),
            "Count" to ByteTag(1),
            "tag" to compound(
                "BlockEntityTag" to compound(
                    "Items" to list(legacyStack("minecraft:cobblestone", 64), legacyStack("minecraft:cobblestone", 1)),
                ),
            ),
        )

        val items = read(region(listOf(block("minecraft:chest")), container(shulker))).containerItems

        assertEquals(mapOf("minecraft:shulker_box" to 1, "minecraft:cobblestone" to 65), items)
    }

    @Test
    fun `an unreadable stack is skipped, logged by its known tag names, and the rest still count`() {
        val chest = container(
            compound("Slot" to ByteTag(0), "id" to StringTag("minecraft:stone"), "count" to StringTag("lots")),
            compound("Slot" to ByteTag(1), "count" to IntTag(5), "a name the uploader typed" to IntTag(1)),
            modernStack("minecraft:dirt", 3),
        )

        val logger = LoggerFactory.getLogger(LitematicaReader::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        val items = try {
            read(region(listOf(block("minecraft:chest")), chest)).containerItems
        } finally {
            logger.detachAppender(appender)
        }

        assertEquals(mapOf("minecraft:dirt" to 3), items)
        val line = appender.list.single().formattedMessage
        assertTrue("Skipped 2 unreadable item stacks" in line, line)
        assertTrue("[Slot,count,id]=1" in line, line)
        assertTrue("[<other>,Slot,count]=1" in line, line)
        assertFalse("uploader" in line, line)
    }

    @Test
    fun `a stocked bundle adds its contents`() {
        val bundle = compound(
            "Slot" to ByteTag(0),
            "id" to StringTag("minecraft:bundle"),
            "count" to IntTag(1),
            "components" to compound(
                "minecraft:bundle_contents" to list(
                    compound("id" to StringTag("minecraft:gunpowder"), "count" to IntTag(32)),
                    compound("id" to StringTag("minecraft:string"), "count" to IntTag(4)),
                ),
            ),
        )

        assertEquals(
            mapOf("minecraft:bundle" to 1, "minecraft:gunpowder" to 32, "minecraft:string" to 4),
            read(region(listOf(block("minecraft:chest")), container(bundle))).containerItems,
        )
    }

    @Test
    fun `an unreadable palette entry keeps its place, so later entries count as themselves`() {
        val region = region(
            listOf(
                block("minecraft:stone"),
                block("minecraft:oak_planks"),
                block("minecraft:oak_planks"),
                block("minecraft:glass"),
            ),
        )
        // The palette is [air, stone, oak_planks, glass]; break stone's name, as a hand-edited
        // file might. Skipping it counted the planks as glass and dropped the glass.
        @Suppress("UNCHECKED_CAST")
        val palette = (region.value["BlockStatePalette"] as ListTag<Tag<*>>).value
        palette[1] = compound("Name" to IntTag(5))

        assertEquals(mapOf("minecraft:oak_planks" to 2, "minecraft:glass" to 1), read(region).items)
    }

    @Test
    fun `a count no stack can hold is unreadable, so a crafted file cannot wrap the total`() {
        val chest = container(
            modernStack("minecraft:diamond", Int.MAX_VALUE),
            modernStack("minecraft:diamond", Int.MAX_VALUE),
            modernStack("minecraft:emerald", 0),
            modernStack("minecraft:emerald", -5),
            modernStack("minecraft:honey_bottle", 99),
        )

        assertEquals(
            mapOf("minecraft:honey_bottle" to 99),
            read(region(listOf(block("minecraft:chest")), chest)).containerItems,
        )
    }

    @Test
    fun `a pre-1_20_5 stack with no Count is unreadable, not one item`() {
        val chest = container(compound("Slot" to ByteTag(0), "id" to StringTag("minecraft:gold_ingot")))

        assertEquals(emptyMap(), read(region(listOf(block("minecraft:chest")), chest)).containerItems)
    }

    @Test
    fun `a potion in a chest is its variant, in the 1_20_5 format`() {
        val splash = compound(
            "Slot" to ByteTag(0), "id" to StringTag("minecraft:splash_potion"), "count" to IntTag(3),
            "components" to compound("minecraft:potion_contents" to compound("potion" to StringTag("minecraft:oozing"))),
        )
        val short = compound(
            "Slot" to ByteTag(1), "id" to StringTag("minecraft:potion"), "count" to IntTag(1),
            "components" to compound("minecraft:potion_contents" to StringTag("minecraft:strong_healing")),
        )
        assertEquals(
            mapOf("minecraft:splash_potion/oozing" to 3, "minecraft:potion/strong_healing" to 1),
            read(region(listOf(block("minecraft:chest")), container(splash, short))).containerItems,
        )
    }

    @Test
    fun `a potion in a chest is its variant, in the pre-1_20_5 format`() {
        val arrow = compound(
            "Slot" to ByteTag(0), "id" to StringTag("minecraft:tipped_arrow"), "Count" to ByteTag(16),
            "tag" to compound("Potion" to StringTag("minecraft:long_poison")),
        )
        assertEquals(
            mapOf("minecraft:tipped_arrow/long_poison" to 16),
            read(region(listOf(block("minecraft:chest")), container(arrow))).containerItems,
        )
    }

    @Test
    fun `an enchanted book with one enchantment is its variant, in every format`() {
        val v1_21_4 = compound(
            "Slot" to ByteTag(0), "id" to StringTag("minecraft:enchanted_book"), "count" to IntTag(1),
            "components" to compound("minecraft:stored_enchantments" to compound("levels" to compound("minecraft:mending" to IntTag(1)))),
        )
        val v1_21_5 = compound(
            "Slot" to ByteTag(1), "id" to StringTag("minecraft:enchanted_book"), "count" to IntTag(1),
            "components" to compound("minecraft:stored_enchantments" to compound("minecraft:sharpness" to IntTag(5))),
        )
        val legacy = compound(
            "Slot" to ByteTag(2), "id" to StringTag("minecraft:enchanted_book"), "Count" to ByteTag(1),
            "tag" to compound("StoredEnchantments" to list(compound("id" to StringTag("minecraft:sharpness"), "lvl" to ShortTag(5)))),
        )
        assertEquals(
            mapOf("minecraft:enchanted_book/mending/1" to 1, "minecraft:enchanted_book/sharpness/5" to 2),
            read(region(listOf(block("minecraft:chest")), container(v1_21_4, v1_21_5, legacy))).containerItems,
        )
    }

    @Test
    fun `a stack that names no single variant stays its base item`() {
        val twoEnchantments = compound(
            "Slot" to ByteTag(0), "id" to StringTag("minecraft:enchanted_book"), "count" to IntTag(1),
            "components" to compound("minecraft:stored_enchantments" to compound("minecraft:sharpness" to IntTag(5), "minecraft:unbreaking" to IntTag(3))),
        )
        val customOnly = compound(
            "Slot" to ByteTag(1), "id" to StringTag("minecraft:potion"), "count" to IntTag(1),
            "components" to compound("minecraft:potion_contents" to compound("custom_color" to IntTag(5))),
        )
        val plain = modernStack("minecraft:lingering_potion", 2)
        assertEquals(
            mapOf("minecraft:enchanted_book" to 1, "minecraft:potion" to 1, "minecraft:lingering_potion" to 2),
            read(region(listOf(block("minecraft:chest")), container(twoEnchantments, customOnly, plain))).containerItems,
        )
    }

    // --- builders ---

    private data class Cell(val name: String, val properties: Map<String, String>)

    private fun block(name: String, vararg properties: Pair<String, String>) = Cell(name, properties.toMap())

    private fun read(region: CompoundTag): Litematica = TestUtils.assertResultSuccess(
        LitematicaReader.fromRoot(
            mapOf(
                "Metadata" to compound("Name" to StringTag("test")),
                "Regions" to compound("main" to region),
            ),
        ),
    )

    /** A 1 x 1 x n region holding [cells] in order, packed the way Litematica packs them. */
    private fun region(cells: List<Cell>, vararg tileEntities: CompoundTag): CompoundTag {
        val palette = listOf(Cell("minecraft:air", emptyMap())) + cells.distinct()
        val indices = cells.map { palette.indexOf(it) }
        val bits = maxOf(2, 32 - Integer.numberOfLeadingZeros(palette.size - 1))
        val longs = LongArray(((indices.size.toLong() * bits + 63) / 64).toInt())
        indices.forEachIndexed { i, index ->
            val bit = i * bits
            val word = bit / 64
            val offset = bit % 64
            longs[word] = longs[word] or (index.toLong() shl offset)
            if (offset + bits > 64) {
                longs[word + 1] = longs[word + 1] or (index.toLong() ushr (64 - offset))
            }
        }

        return compound(
            "Size" to compound("x" to IntTag(1), "y" to IntTag(1), "z" to IntTag(cells.size)),
            "BlockStatePalette" to list(
                *palette.map { cell ->
                    val entry = mutableListOf<Pair<String, Tag<*>>>("Name" to StringTag(cell.name))
                    if (cell.properties.isNotEmpty()) {
                        entry += "Properties" to compound(*cell.properties.map { (k, v) -> k to StringTag(v) }.toTypedArray())
                    }
                    compound(*entry.toTypedArray())
                }.toTypedArray(),
            ),
            "BlockStates" to LongListTag(longs),
            "TileEntities" to list(*tileEntities),
        )
    }

    private fun container(vararg stacks: CompoundTag) = compound("id" to StringTag("minecraft:chest"), "Items" to list(*stacks))

    private fun modernStack(id: String, count: Int) =
        // As the game writes it in a container's Items (1.21.11 fixture): `Slot` keeps its capital S.
        compound("Slot" to ByteTag(0), "id" to StringTag(id), "count" to IntTag(count))

    private fun legacyStack(id: String, count: Int) =
        compound("Slot" to ByteTag(0), "id" to StringTag(id), "Count" to ByteTag(count.toByte()))

    private fun compound(vararg entries: Pair<String, Tag<*>>) = CompoundTag(mutableMapOf(*entries))

    private fun list(vararg tags: CompoundTag) = ListTag<Tag<*>>(mutableListOf(*tags), CompoundTag.ID)
}
