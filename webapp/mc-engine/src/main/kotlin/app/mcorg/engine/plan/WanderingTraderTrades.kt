package app.mcorg.engine.plan

/**
 * How likely a wandering trader is to offer a particular trade — read from the snapshot at
 * `minecraft/wandering-trader-trades.txt`, which `webapp/scripts/dump-wandering-trader-trades.py`
 * derives from a server jar.
 *
 * A trader knows about a hundred trades and offers nine. From 26.1 the jar says how it picks
 * them: each `trade_set/wandering_trader/<pool>.json` names a pool and an `amount`, and the
 * trader draws `amount` of the pool's trades, uniformly and without replacement. So a trade's
 * chance of being on offer at one visit is `amount / size`: 5 of 80 for a sapling, a flower or
 * a fish bucket, 2 of 16 for a log, 2 of 6 for the things the trader buys (26.4).
 *
 * A trader that offers a trade sells it up to its `max_uses` times before the trade locks: 8 for
 * a sapling, 4 for a log or a fish bucket, 1 for the invisibility potion. So one visit that
 * finds the trade is worth that many transactions.
 *
 * [EffortTable] charges a transaction the wait for a trader times [visitsPerTransaction]:
 * `1 / (chance x max_uses)`, the traders it takes per unit bought when you buy everything each
 * one offers. A player buying a single sapling pays the whole visit; the per-unit price is right
 * for the quantities a build needs, and the cost model has no demand term to tell them apart
 * (see "One answer at every demand" on [UnitCostModel]).
 *
 * ## Why a snapshot and not an extraction step
 *
 * The same reasons as [StructureDensity]. The pools barely move (26.2: 97 trades, 26.4: 102, none
 * removed, so 26.2's chances are about 5% higher than these), nothing before 26.1 has trade data,
 * and the engine reads no database. A trade missing from the snapshot is priced at the rarest
 * pool's chance and one use, so a newer version's additions can only come out dear.
 */
object WanderingTraderTrades {

    /** One pool: the trader offers [amount] of its [size] trades at every visit. */
    data class Pool(val name: String, val amount: Int, val size: Int) {
        val chancePerVisit: Double get() = amount.toDouble() / size
    }

    private const val RESOURCE = "/minecraft/wandering-trader-trades.txt"

    /** The Minecraft version the snapshot was taken from. */
    val version: String

    /** Every pool, by name. */
    val pools: Map<String, Pool>

    /** Trade file stem (`emerald_oak_sapling`) -> the pool it is drawn from. */
    val poolOf: Map<String, String>

    /** Trade file stem -> how many times one trader sells it. */
    val usesOf: Map<String, Int>

    init {
        val text = WanderingTraderTrades::class.java.getResourceAsStream(RESOURCE)
            ?.bufferedReader()?.use { it.readText() }
            ?: error("$RESOURCE missing — regenerate with scripts/dump-wandering-trader-trades.py")

        var readVersion: String? = null
        val parsedPools = LinkedHashMap<String, Pool>()
        val parsedTrades = LinkedHashMap<String, String>()
        val parsedUses = LinkedHashMap<String, Int>()
        var section = ""

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[")) {
                section = line.trim('[', ']')
                continue
            }
            val parts = line.split('|')
            when (section) {
                "" -> if (line.startsWith("version=")) readVersion = line.removePrefix("version=")
                "pool" -> parsedPools[parts[0]] = Pool(parts[0], parts[1].toInt(), parts[2].toInt())
                "trade" -> {
                    parsedTrades[parts[0]] = parts[1]
                    parsedUses[parts[0]] = parts[2].toInt()
                }
            }
        }

        version = readVersion ?: error("$RESOURCE has no version= line")
        pools = parsedPools
        poolOf = parsedTrades
        usesOf = parsedUses
        require(usesOf.values.all { it >= 1 }) { "$RESOURCE has a trade that sells fewer than once" }
        require(pools.isNotEmpty()) { "$RESOURCE has no pools" }
        val unknown = poolOf.values.toSet() - pools.keys
        require(unknown.isEmpty()) { "$RESOURCE names trades in pools it does not define: $unknown" }
    }

    /** The least likely pool's chance, for a trade the snapshot does not know. */
    val rarestChance: Double = pools.values.minOf { it.chancePerVisit }

    /**
     * The chance that one trader offers the trade in [filename]
     * (`wandering_trader/emerald_oak_sapling.json`). Never 1.0 and never zero: an unknown trade
     * reads as the rarest pool's.
     */
    fun chancePerVisit(filename: String): Double {
        val pool = poolOf[stem(filename)] ?: return rarestChance
        return pools.getValue(pool).chancePerVisit
    }

    /** How many times one trader sells the trade in [filename]; 1 for a trade the snapshot lacks. */
    fun maxUses(filename: String): Int = usesOf[stem(filename)] ?: 1

    /**
     * Traders per transaction: `1 / (chance x max_uses)`. A sapling is 1 / (5/80 x 8) = 2, a log
     * 1 / (2/16 x 4) = 2, a pufferfish bucket 1 / (5/80 x 4) = 4, the invisibility potion 8.
     */
    fun visitsPerTransaction(filename: String): Double =
        1.0 / (chancePerVisit(filename) * maxUses(filename))

    private fun stem(filename: String) = filename.substringAfterLast('/').substringBeforeLast('.')
}
