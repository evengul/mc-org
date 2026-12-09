package app.mcorg.engine.plan

import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.SourceNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The snapshot behind a wandering trader's price (MCO-850). It is derived from the jar by
 * `scripts/dump-wandering-trader-trades.py`; these pin that it parses, that its numbers are the
 * ones the jar had, and that the effort table reads it.
 */
class WanderingTraderTradesTest {

    private fun trade(stem: String) =
        SourceNode.fromKey("${SourceType.TradeTypes.WANDERING_TRADER.id}:wandering_trader/$stem.json")

    @Test
    fun `the snapshot names its version and the three pools a 26_4 trader draws from`() {
        assertTrue(WanderingTraderTrades.version.isNotBlank())
        assertEquals(
            mapOf("buying" to (2 to 6), "common" to (5 to 80), "uncommon" to (2 to 16)),
            WanderingTraderTrades.pools.mapValues { (_, p) -> p.amount to p.size },
        )
    }

    @Test
    fun `every trade is in exactly the pool size it claims`() {
        val counted = WanderingTraderTrades.poolOf.values.groupingBy { it }.eachCount()
        assertEquals(WanderingTraderTrades.pools.mapValues { it.value.size }, counted)
    }

    @Test
    fun `a log is twice as likely as a sapling, and the trader buys more reliably than it sells`() {
        // The wiki's numbers: about 13% for a log, about 6% for a sapling.
        assertEquals(2.0 / 16, WanderingTraderTrades.chancePerVisit("wandering_trader/emerald_oak_log.json"))
        assertEquals(5.0 / 80, WanderingTraderTrades.chancePerVisit("wandering_trader/emerald_oak_sapling.json"))
        assertEquals(2.0 / 6, WanderingTraderTrades.chancePerVisit("wandering_trader/water_bucket_emerald.json"))
    }

    @Test
    fun `max_uses is read per trade, and an absent one is the codec's default of four`() {
        assertEquals(8, WanderingTraderTrades.maxUses("wandering_trader/emerald_oak_sapling.json"))
        assertEquals(1, WanderingTraderTrades.maxUses("wandering_trader/emerald_long_invisibility_potion.json"))
        // No max_uses in the jar's file.
        assertEquals(4, WanderingTraderTrades.maxUses("wandering_trader/emerald_pufferfish_bucket.json"))
    }

    @Test
    fun `a trade the snapshot does not know is priced as the rarest pool and one use, never as certain`() {
        val unknown = "wandering_trader/emerald_something_from_27_1.json"
        assertEquals(5.0 / 80, WanderingTraderTrades.chancePerVisit(unknown))
        assertEquals(1, WanderingTraderTrades.maxUses(unknown))
    }

    @Test
    fun `the effort table charges the wait for a trader times the traders per unit bought`() {
        val table = EffortTable.DEFAULT

        // 1 / (5/80 x 8) and 1 / (2/16 x 4): two traders per sapling, two per log.
        assertEquals(EffortTable.TRADER_WAIT * 2, table.of(trade("emerald_oak_sapling")), 1e-9)
        assertEquals(EffortTable.TRADER_WAIT * 2, table.of(trade("emerald_oak_log")), 1e-9)
        // One use: the whole 8 traders it takes to be offered falls on the one potion.
        assertEquals(EffortTable.TRADER_WAIT * 8, table.of(trade("emerald_long_invisibility_potion")), 1e-9)
    }
}
