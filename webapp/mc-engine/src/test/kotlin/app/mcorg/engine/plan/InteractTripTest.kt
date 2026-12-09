package app.mcorg.engine.plan

import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.SourceNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-853: right-clicking a mob costs the trip to where it lives, the same trip a kill pays.
 *
 * `ENTITY_INTERACT` was a flat 0.3 minutes and [EffortTable.tripOf] read the mob table only for
 * kills, so a pufferfish in a warm ocean three biomes away cost the same to catch as a cow in the
 * next field. A catch is not a fight: it pays the trip and the bare action, never the fight tier.
 */
class InteractTripTest {

    private val table = EffortTable.DEFAULT

    private fun interact(stem: String) =
        SourceNode.fromKey("${SourceType.LootTypes.ENTITY_INTERACT.id}:synthetic/$stem.json")

    private fun entity(mob: String) = SourceNode.fromKey("${SourceType.LootTypes.ENTITY.id}:entities/$mob.json")

    private val action = table.of(SourceType.LootTypes.ENTITY_INTERACT)

    @Test
    fun `catching a fish pays the trip its kill pays`() {
        listOf("cod", "salmon", "pufferfish", "tropical_fish").forEach { fish ->
            val trip = table.tripOf(interact("bucket_$fish"))
            assertEquals(table.tripOf(entity(fish)), trip, fish)
            assertEquals(action + trip!!.tripMinutes / trip.perTrip, table.of(interact("bucket_$fish")), 1e-12, fish)
        }
    }

    @Test
    fun `a warm-ocean fish costs more to catch than a cod`() {
        assertTrue(table.of(interact("bucket_pufferfish")) > table.of(interact("bucket_cod")))
        assertEquals(table.of(interact("bucket_pufferfish")), table.of(interact("bucket_tropical_fish")), 1e-12)
        assertEquals(table.of(interact("bucket_cod")), table.of(interact("bucket_salmon")), 1e-12)
    }

    @Test
    fun `an axolotl and a tadpole are each a trip away`() {
        assertTrue(table.of(interact("bucket_axolotl")) > table.of(interact("bucket_cod")))
        assertTrue(table.of(interact("bucket_tadpole")) > table.of(interact("bucket_cod")))
    }

    @Test
    fun `both mooshroom stews pay the mushroom-fields trip`() {
        val trip = table.tripOf(entity("mooshroom"))!!
        listOf("mooshroom_stew", "mooshroom_suspicious_stew").forEach { stem ->
            assertEquals(trip, table.tripOf(interact(stem)), stem)
        }
    }

    @Test
    fun `milking a cow is still the bare action`() {
        // Cows are everywhere; the passive baseline is what the action was written for.
        assertNull(table.tripOf(interact("milk_cow")))
        assertEquals(action, table.of(interact("milk_cow")), 1e-12)
    }
}
