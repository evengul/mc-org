package app.mcorg.nbt.util

import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.minecraft.Litematica
import app.mcorg.domain.model.minecraft.LitematicaRegion
import app.mcorg.nbt.failure.NBTFailure
import app.mcorg.pipeline.Result
import app.mcorg.nbt.io.BinaryNbtDeserializer
import app.mcorg.nbt.io.BoundedInputStream
import app.mcorg.nbt.io.CompressionType
import app.mcorg.nbt.io.NbtLimits
import app.mcorg.nbt.io.NbtSizeLimitExceeded
import app.mcorg.nbt.io.checkInterrupted
import app.mcorg.nbt.tag.ByteTag
import app.mcorg.nbt.tag.CompoundTag
import app.mcorg.nbt.tag.IntTag
import app.mcorg.nbt.tag.ListTag
import app.mcorg.nbt.tag.LongListTag
import app.mcorg.nbt.tag.ShortTag
import app.mcorg.nbt.tag.StringTag
import app.mcorg.nbt.tag.Tag
import org.slf4j.LoggerFactory
import java.io.InputStream
import kotlin.math.absoluteValue

object LitematicaReader {
    private val logger = LoggerFactory.getLogger(LitematicaReader::class.java)

    private object Keys {
        const val METADATA = "Metadata"
        const val REGIONS = "Regions"
        const val NAME = "Name"
        const val AUTHOR = "Author"
        const val DESCRIPTION = "Description"
        const val ENCLOSING_SIZE = "EnclosingSize"
        const val SIZE = "Size"
        const val BLOCK_STATES = "BlockStates"
        const val BLOCK_STATE_PALETTE = "BlockStatePalette"
        const val TILE_ENTITIES = "TileEntities"
        const val ITEMS = "Items"
        const val PROPERTIES = "Properties"
        const val ID = "id"

        /** A stack's count before 1.20.5: a byte. */
        const val COUNT_LEGACY = "Count"

        /** A stack's count from 1.20.5: an int, and optional (the game reads a missing one as 1). */
        const val COUNT = "count"

        // A shulker box carried as an item, before 1.20.5: `tag.BlockEntityTag.Items`, a list of
        // `{Slot, id, Count}`.
        const val LEGACY_ITEM_TAG = "tag"
        const val LEGACY_BLOCK_ENTITY_TAG = "BlockEntityTag"

        // From 1.20.5: `components."minecraft:container"`, a list of `{slot, item: {id, count}}`.
        const val COMPONENTS = "components"
        const val CONTAINER_COMPONENT = "minecraft:container"
        const val CONTAINER_SLOT_ITEM = "item"

        // A bundle's contents, from 1.20.5: a list of plain stacks.
        const val BUNDLE_CONTENTS_COMPONENT = "minecraft:bundle_contents"

        // Which variant a potion or an enchanted book is (MCO-444), in both formats.
        const val POTION_CONTENTS_COMPONENT = "minecraft:potion_contents"
        const val POTION_CONTENTS_POTION = "potion"
        const val LEGACY_POTION = "Potion"
        const val STORED_ENCHANTMENTS_COMPONENT = "minecraft:stored_enchantments"
        const val STORED_ENCHANTMENTS_LEVELS = "levels"
        const val LEGACY_STORED_ENCHANTMENTS = "StoredEnchantments"
        const val LEGACY_ENCHANTMENT_LEVEL = "lvl"
    }

    /**
     * The largest count one stack can hold: 99, since 1.20.5 lets an item raise its stack size.
     * A count outside 1..99 is not something the game wrote, so it is read as unreadable rather
     * than summed — an int `count` of two billion would otherwise wrap the total (MCO-745).
     */
    private const val MAX_STACK_COUNT = 99

    /** The stack keys the game writes, in either format; any other key is logged as `<other>`. */
    private val KNOWN_STACK_KEYS = setOf(
        Keys.ID, Keys.COUNT, Keys.COUNT_LEGACY, "Slot", "slot", Keys.LEGACY_ITEM_TAG, Keys.COMPONENTS,
    )

    /** Adds without wrapping: a crafted file can claim more than an Int holds. */
    private fun MutableMap<String, Int>.addSaturating(key: String, amount: Long) {
        this[key] = (getOrDefault(key, 0) + amount).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** One palette entry: the block, and the state it is placed in (MCO-708). */
    private data class PaletteEntry(val name: String, val properties: Map<String, String>)

    // Air is empty space, not a material — it pads every schematic's palette and
    // must never surface as a required block in the extracted material list.
    private const val AIR = "minecraft:air"
    private val AIR_BLOCKS = setOf(AIR, "minecraft:cave_air", "minecraft:void_air")

    /**
     * Reads at most [NbtLimits.MAX_DECOMPRESSED_BYTES] from [stream]; a longer stream is refused
     * rather than buffered (MCO-345). Callers that already hold the bytes should prefer the
     * [ByteArray] overload and cap the upload before it reaches memory at all.
     */
    fun readLitematica(stream: InputStream): Result<NBTFailure, Litematica> {
        val content = try {
            BoundedInputStream(stream).readBytes()
        } catch (e: NbtSizeLimitExceeded) {
            return Result.failure(NBTFailure.DeserializeError(e.message ?: "Litematica file is too large"))
        }
        return readLitematica(content)
    }

    /**
     * Parses a `.litematic` file.
     *
     * Blocking, and long for a large file on a shared vCPU, so it honours thread interruption: it
     * throws [InterruptedException] if its thread is interrupted, which is how a caller under
     * `runInterruptible` cancels it.
     */
    fun readLitematica(content: ByteArray): Result<NBTFailure, Litematica> {
        val compressionType = CompressionType.detect(content)

        if (compressionType is Result.Failure) {
            return Result.failure(NBTFailure.UnknownCompressionType)
        }

        val deserializer = BinaryNbtDeserializer<Any>(compressionType.getOrThrow())

        val result = deserializer.fromBytes(content)

        if (result is Result.Failure) {
            return Result.failure(NBTFailure.DeserializeError(result.error.toString()))
        }

        return fromRoot(result.getOrThrow().tag.value)
    }

    internal fun fromRoot(root: Any?): Result<NBTFailure, Litematica> {
        if (root !is Map<*, *>) {
            return Result.failure(NBTFailure.InvalidStructure)
        }

        val metadata = (root[Keys.METADATA] as? CompoundTag)?.extractMetadata()
            ?: return Result.failure(NBTFailure.MissingData(listOf(Keys.METADATA)))

        val regionData = (root[Keys.REGIONS] as? CompoundTag)?.extractRegionData()
            ?: return Result.failure(NBTFailure.MissingData(listOf(Keys.REGIONS)))

        val litematica = Litematica(
            name = metadata.name,
            author = metadata.author,
            description = metadata.description ?: "",
            size = metadata.size,
            items = regionData.items,
            regions = regionData.regions,
            containerItems = regionData.containerItems,
        )

        return Result.success(litematica)
    }

    data class LitematicaMetadata(
        val name: String,
        val author: String,
        val description: String?,
        val size: Triple<Int, Int, Int>,
    )

    data class LitematicaRegionData(
        val items: Map<String, Int>,
        val regions: List<LitematicaRegion>,
        val containerItems: Map<String, Int> = emptyMap(),
    )

    private fun CompoundTag.extractMetadata(): LitematicaMetadata {
        val content = this.value

        val name = (content[Keys.NAME] as? StringTag)?.value ?: "Unnamed"
        val author = (content[Keys.AUTHOR] as? StringTag)?.value ?: "Unknown"
        val description = (content[Keys.DESCRIPTION] as? StringTag)?.value

        val size = (content[Keys.ENCLOSING_SIZE] as? CompoundTag)?.value
        val x = (size?.get("x") as? IntTag)?.value ?: 0
        val y = (size?.get("y") as? IntTag)?.value ?: 0
        val z = (size?.get("z") as? IntTag)?.value ?: 0

        return LitematicaMetadata(
            name = name,
            author = author,
            description = description,
            size = Triple(x, y, z)
        )
    }

    /**
     * Reads every subregion, keeping each one's name alongside the flattened total.
     *
     * The name is the compound's own key — Litematica stores regions as a map of name to
     * region — and it used to be discarded here (MCO-398). A build routinely separates its
     * functional part from a decorative shell, and dropping the names left the import review
     * with one flat list of hundreds of rows and no way to strike a whole section.
     *
     * Regions keep file order; a region contributing nothing (empty, or all air) is skipped so
     * the review does not offer an empty group.
     */
    private fun CompoundTag.extractRegionData(): LitematicaRegionData {
        val items = mutableMapOf<String, Int>()
        val containerItems = mutableMapOf<String, Int>()
        val regions = mutableListOf<LitematicaRegion>()

        this.value.forEach { (regionName, tag) ->
            if (tag is CompoundTag) {
                val region = tag.extractSingleRegionData()
                if (region.items.isNotEmpty()) {
                    regions.add(LitematicaRegion(regionName, region.items, region.containerItems))
                }
                region.items.forEach { (itemName, itemCount) ->
                    items.addSaturating(itemName, itemCount.toLong())
                }
                region.containerItems.forEach { (itemName, itemCount) ->
                    containerItems.addSaturating(itemName, itemCount.toLong())
                }
            }
        }

        return LitematicaRegionData(
            items = items,
            regions = regions,
            containerItems = containerItems,
        )
    }

    /**
     * One region's counts, with the two sources kept apart (MCO-322).
     *
     * [items] is the total — placed blocks plus container contents — because that is what the
     * material list has always meant and every caller already reads it that way. [containerItems]
     * says how much of that total is what the build is stocked with rather than what it places,
     * so the review screen can mark it. Both are wanted; they are just different kinds of ask.
     */
    private data class RegionCounts(
        val items: Map<String, Int>,
        val containerItems: Map<String, Int>,
    )

    private fun CompoundTag.extractSingleRegionData(): RegionCounts {
        // Get the palette (list of block types)
        val palette = this.getBlockStatePalette()

        // Get the size of the region
        // Litematica dimensions can be negative (indicating region direction); absolute value gives block count
        val size = this.value[Keys.SIZE] as? CompoundTag
        val x = (size?.value?.get("x") as? IntTag)?.value?.absoluteValue ?: return RegionCounts(emptyMap(), emptyMap())
        val y = (size?.value?.get("y") as? IntTag)?.value?.absoluteValue ?: return RegionCounts(emptyMap(), emptyMap())
        val z = (size?.value?.get("z") as? IntTag)?.value?.absoluteValue ?: return RegionCounts(emptyMap(), emptyMap())
        val totalBlocks = x.toLong() * y * z
        if (totalBlocks > Int.MAX_VALUE) return RegionCounts(emptyMap(), emptyMap())
        val totalBlocksInt = totalBlocks.toInt()

        // Get the packed block states
        val blockStatesTag = this.value[Keys.BLOCK_STATES] as? LongListTag
        if (blockStatesTag == null || palette.isEmpty()) {
            return RegionCounts(emptyMap(), emptyMap())
        }

        val blockStates = blockStatesTag.value

        // Calculate bits per block (minimum bits needed to represent palette indices)
        // palette.size >= 1 guaranteed by guard above
        val bitsPerBlock = maxOf(2, 32 - Integer.numberOfLeadingZeros(palette.size - 1))

        // Decode the packed block states and count directly.
        //
        // Iterate over what the data can actually address, not over what Size claims (MCO-345).
        // Size is attacker-declared: a ~200 byte file claiming 2000x2000x500 asks for two billion
        // iterations, and the old `return@repeat` was a continue rather than a break, so every one
        // of them ran and did nothing on a Netty worker thread. A block's index is only readable
        // if its bits are present, so the packed array length is the real ceiling.
        val counts = IntArray(palette.size)
        var bitIndex = 0

        val addressableBlocks = (blockStates.size.toLong() * 64) / bitsPerBlock
        val blocksToRead = minOf(totalBlocksInt.toLong(), addressableBlocks).toInt()

        repeat(blocksToRead) {
            // The longest loop in the parse, up to tens of millions of blocks, and it runs after
            // the deserializer's own interrupt checks are done.
            if (it and 0xFFFF == 0) checkInterrupted()
            val longIndex = bitIndex / 64
            val bitOffset = bitIndex % 64

            if (longIndex >= blockStates.size) return@repeat

            val paletteIndex = if (bitOffset + bitsPerBlock <= 64) {
                ((blockStates[longIndex] ushr bitOffset) and ((1L shl bitsPerBlock) - 1)).toInt()
            } else {
                val bitsFromFirst = 64 - bitOffset
                val bitsFromSecond = bitsPerBlock - bitsFromFirst
                val firstPart = (blockStates[longIndex] ushr bitOffset) and ((1L shl bitsFromFirst) - 1)
                val secondPart = if (longIndex + 1 < blockStates.size) {
                    (blockStates[longIndex + 1] and ((1L shl bitsFromSecond) - 1)) shl bitsFromFirst
                } else {
                    0L
                }
                (firstPart or secondPart).toInt()
            }

            if (paletteIndex in counts.indices) {
                counts[paletteIndex]++
            }
            bitIndex += bitsPerBlock
        }

        // A cell's state decides what it costs: half a door is free, a double slab is two (MCO-708).
        val blockCounts = mutableMapOf<String, Int>()
        counts.forEachIndexed { index, count ->
            val entry = palette[index]
            if (count > 0 && entry.name !in AIR_BLOCKS) {
                val items = count.toLong() * BlockStateCount.itemsPerCell(entry.name, entry.properties)
                if (items > 0) blockCounts.addSaturating(entry.name, items)
            }
        }

        // Container contents are folded into the total — that is what the material list has
        // always meant, and a stocked container is normally part of the build rather than
        // clutter. The map is kept so the review screen can say which part of a row is stock
        // the build carries rather than a block it places (MCO-322).
        val containerItems = getItemsInInventories()
        containerItems.forEach { (itemName, itemCount) ->
            blockCounts.addSaturating(itemName, itemCount.toLong())
        }

        return RegionCounts(items = blockCounts, containerItems = containerItems)
    }

    /**
     * What the region's containers are stocked with, one level of shulker box deep (MCO-745).
     *
     * Reads both item stack formats. Minecraft 1.20.5 changed a saved stack from
     * `{id, Count: byte, tag}` to `{id, count: int, components}`, and Litematica saves block
     * entities the way the game does. Until MCO-745 only the byte `Count` was read, so every
     * container in a schematic saved on 1.20.5 or later came out empty, without a word.
     *
     * A stack the reader cannot read is skipped and logged once per region, with the tag names it
     * had, so the next format change is noticed instead of silently emptying chests again.
     */
    private fun CompoundTag.getItemsInInventories(): Map<String, Int> {
        val items = mutableMapOf<String, Int>()
        val unreadable = mutableMapOf<String, Int>()

        fun add(stack: CompoundTag, nested: Boolean) {
            val id = (stack.value[Keys.ID] as? StringTag)?.value
            val count = stack.stackCount()
            if (id == null || count == null || count !in 1..MAX_STACK_COUNT) {
                // Only keys the game writes are named; the rest of an uploaded file is the
                // uploader's text, and stays out of the log (documentation/logging.md).
                val shape = stack.value.keys
                    .map { if (it in KNOWN_STACK_KEYS) it else "<other>" }
                    .toSortedSet()
                    .joinToString(",", "[", "]")
                unreadable[shape] = unreadable.getOrDefault(shape, 0) + 1
                return
            }
            items.addSaturating(stack.variantOf(id), count.toLong())

            // A stocked shulker box or bundle carries its contents. One level only: neither can
            // hold a shulker box, and a bundle in a bundle is rare enough to read as one item.
            if (!nested) {
                stack.nestedContainerStacks().forEach { add(it, nested = true) }
            }
        }

        (this.value[Keys.TILE_ENTITIES] as? ListTag<*>)?.value?.forEach { entry ->
            ((entry as? CompoundTag)?.value?.get(Keys.ITEMS) as? ListTag<*>)?.value?.forEach { itemTag ->
                if (itemTag is CompoundTag) add(itemTag, nested = false)
            }
        }

        if (unreadable.isNotEmpty()) {
            logger.warn(
                "Skipped {} unreadable item stacks in a schematic's containers, by tag names: {}",
                unreadable.values.sum(),
                unreadable,
            )
        }

        return items
    }

    /**
     * The stack's count in either format, or null when it cannot be read.
     *
     * Both formats always write a count: a 1.21.11 save writes `count: 1` for a lone sword
     * (`Seam Test 091226.litematic`). A stack without one is malformed in either format, so it is
     * logged rather than guessed at. The slot key does not tell the formats apart: a modern stack
     * in a container's `Items` still carries `Slot` with a capital S.
     */
    private fun CompoundTag.stackCount(): Int? {
        this.value[Keys.COUNT_LEGACY]?.let { return it.asInt() }
        return this.value[Keys.COUNT]?.asInt()
    }

    private fun Tag<*>.asInt(): Int? = when (this) {
        is ByteTag -> value.toInt()
        is ShortTag -> value.toInt()
        is IntTag -> value
        else -> null
    }

    /**
     * The variant ([ItemVariant]) a stack of [id] is, from the component that tells variants apart,
     * or [id] when it is not a variant base or names none we can (MCO-444):
     *
     * - a potion's `minecraft:potion_contents` (1.20.5+: a potion id, or `{potion: id, …}`), or
     *   `tag.Potion` before it. Custom effects with no base potion stay the base item.
     * - an enchanted book's `minecraft:stored_enchantments` (`{levels: {id: n}}` until 1.21.5,
     *   `{id: n}` after), or `tag.StoredEnchantments` (`[{id, lvl}]`) before 1.20.5. Only a book
     *   with exactly one enchantment is a variant; more than one stays a plain enchanted book.
     *
     * The id is not checked against the version here; an id the world's catalog does not have is
     * caught where the schematic's items are matched to it, like any other id.
     */
    private fun CompoundTag.variantOf(id: String): String {
        if (id !in ItemVariant.BASES) return id
        val components = (this.value[Keys.COMPONENTS] as? CompoundTag)?.value
        val legacy = (this.value[Keys.LEGACY_ITEM_TAG] as? CompoundTag)?.value

        if (id == ItemVariant.ENCHANTED_BOOK) {
            val modern = (components?.get(Keys.STORED_ENCHANTMENTS_COMPONENT) as? CompoundTag)?.value?.let { stored ->
                ((stored[Keys.STORED_ENCHANTMENTS_LEVELS] as? CompoundTag)?.value ?: stored)
                    .mapNotNull { (enchantment, level) -> level.asInt()?.let { enchantment to it } }
            }
            val old = (legacy?.get(Keys.LEGACY_STORED_ENCHANTMENTS) as? ListTag<*>)?.value?.mapNotNull { entry ->
                val fields = (entry as? CompoundTag)?.value ?: return@mapNotNull null
                val enchantment = (fields[Keys.ID] as? StringTag)?.value ?: return@mapNotNull null
                fields[Keys.LEGACY_ENCHANTMENT_LEVEL]?.asInt()?.let { enchantment to it }
            }
            val (enchantment, level) = (modern ?: old)?.singleOrNull() ?: return id
            return if (level >= 1) ItemVariant.enchantedBook(enchantment, level) else id
        }

        val potion = when (val contents = components?.get(Keys.POTION_CONTENTS_COMPONENT)) {
            is StringTag -> contents.value
            is CompoundTag -> (contents.value[Keys.POTION_CONTENTS_POTION] as? StringTag)?.value
            else -> (legacy?.get(Keys.LEGACY_POTION) as? StringTag)?.value
        }
        return if (potion == null || potion == "minecraft:empty") id else ItemVariant.potion(id, potion)
    }

    /** The stacks inside an item that carries others (a shulker box, a bundle), in either format. */
    private fun CompoundTag.nestedContainerStacks(): List<CompoundTag> {
        val components = (this.value[Keys.COMPONENTS] as? CompoundTag)?.value
        val modern = (components?.get(Keys.CONTAINER_COMPONENT) as? ListTag<*>)
            ?.value
            ?.mapNotNull { slot -> (slot as? CompoundTag)?.value?.get(Keys.CONTAINER_SLOT_ITEM) as? CompoundTag }
        if (modern != null) return modern
        val bundle = (components?.get(Keys.BUNDLE_CONTENTS_COMPONENT) as? ListTag<*>)
            ?.value
            ?.filterIsInstance<CompoundTag>()
        if (bundle != null) return bundle

        val legacy = (((this.value[Keys.LEGACY_ITEM_TAG] as? CompoundTag)
            ?.value?.get(Keys.LEGACY_BLOCK_ENTITY_TAG) as? CompoundTag)
            ?.value?.get(Keys.ITEMS) as? ListTag<*>)
            ?.value
            ?.filterIsInstance<CompoundTag>()
        return legacy ?: emptyList()
    }

    private fun CompoundTag.getBlockStatePalette(): List<PaletteEntry> {
        val entries = mutableListOf<PaletteEntry>()
        val paletteTag = this.value[Keys.BLOCK_STATE_PALETTE]
        if (paletteTag is ListTag<*>) {
            // The packed states address the palette by position, so an entry that cannot be read
            // keeps its place as air (never counted). Skipping it moved every later entry up one,
            // and counted their cells as the wrong block.
            paletteTag.value.forEach { entry ->
                val nameTag = (entry as? CompoundTag)?.value?.get(Keys.NAME) as? StringTag
                if (nameTag == null) {
                    entries.add(PaletteEntry(AIR, emptyMap()))
                    return@forEach
                }
                val properties = (entry.value[Keys.PROPERTIES] as? CompoundTag)?.value
                    ?.mapNotNull { (key, value) -> (value as? StringTag)?.let { key to it.value } }
                    ?.toMap()
                    ?: emptyMap()
                entries.add(PaletteEntry(nameTag.value, properties))
            }
        }
        return entries
    }
}
