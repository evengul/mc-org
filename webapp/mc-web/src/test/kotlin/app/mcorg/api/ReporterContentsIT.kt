package app.mcorg.api

import app.mcorg.config.CacheManager
import app.mcorg.config.Database
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.resources.CarriedBoxes
import app.mcorg.pipeline.resources.GetProjectMeasurementsStep
import app.mcorg.pipeline.resources.GetStorageTrackingStep
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressByItemInput
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressByItemStep
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.postgres.withBrokenBanLookup
import app.mcorg.test.postgres.withUnreadableTable
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The reporter's surface and the measurement rollup (MCO-532) — the issue that makes the shared
 * count exist.
 *
 * The properties worth protecting here are the ones that would be silently wrong rather than
 * loudly broken: a partial push must not erase what it did not mention, an unreadable container
 * must not be counted as empty *or* as full, and a push must never touch the human's `collected`.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ReporterContentsIT : WithUser() {

    private val iron = "minecraft:iron_ingot"
    private val gold = "minecraft:gold_ingot"

    // ── The rollup ─────────────────────────────────────────────────────────────

    @Test
    fun `a push stores contents and rolls them up into the measurement`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("push-rollup")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val b = tagContainer(worldId, projectId, 1, 64, 0)

        val response = push(
            token,
            container(a, iron to 12L),
            container(b, iron to 30L, gold to 4L),
        )
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val storage = storage(worldId).associateBy { it.itemId }
        assertEquals(42, storage.getValue(iron).measured, "12 + 30 across two chests")
        assertEquals(2, storage.getValue(iron).containerCount)
        assertEquals(4, storage.getValue(gold).measured)
        assertEquals(1, storage.getValue(gold).containerCount)
        assertNotNull(storage.getValue(iron).oldestSeenAt)
    }

    @Test
    fun `a push naming a subset leaves the others' contributions intact`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("push-subset")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val b = tagContainer(worldId, projectId, 1, 64, 0)
        push(token, container(a, iron to 12L), container(b, iron to 30L))

        // The reporter names only containers whose contents changed. Everything unnamed must keep
        // what it had — that is the entire reason the webapp stores per-container contents rather
        // than a total, and getting it wrong would make counts collapse on every sweep.
        push(token, container(a, iron to 20L))

        val storage = storage(worldId).single { it.itemId == iron }
        assertEquals(50, storage.measured, "20 from the re-read chest + 30 still standing")
        assertEquals(2, storage.containerCount)
    }

    @Test
    fun `an unreadable or missing container is excluded, and its state is still tellable`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("push-unreadable")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val readable = tagContainer(worldId, projectId, 0, 64, 0)
        val gone = tagContainer(worldId, projectId, 1, 64, 0)
        push(token, container(readable, iron to 10L), container(gone, iron to 90L))
        assertEquals(100, storage(worldId).single { it.itemId == iron }.measured)

        // The chest was broken. Its 90 must stop counting — asserting stock that is not there is
        // worse than reporting less than you have.
        push(token, containerInState(gone, "missing"))

        val storage = storage(worldId).single { it.itemId == iron }
        assertEquals(10, storage.measured)
        assertEquals(1, storage.containerCount, "only the readable chest contributes")

        // …and the story of why is still tellable, from the tag's own state.
        val tags = containerTags(worldId).associateBy { it.id }
        assertEquals("missing", tags.getValue(gone).state)
        assertEquals("ok", tags.getValue(readable).state)
        assertNotNull(tags.getValue(gone).lastSeenAt, "the sweep saw it, and recorded when")
    }

    @Test
    fun `untagging drops the count immediately`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("push-untag")
        val projectId = createProject(worldId)
        val reporterToken = mintReporterToken(worldId)
        val playerToken = issueToken()
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val b = tagContainer(worldId, projectId, 1, 64, 0)
        push(reporterToken, container(a, iron to 12L), container(b, iron to 30L))

        val delete = deleteWithToken("/api/v1/worlds/$worldId/containers/$a", playerToken)
        assertEquals(HttpStatusCode.OK, delete.status)

        // The reporter never has to be told; the cascade removes the contents and the rollup is
        // re-run here rather than left claiming stock from a chest nobody is tracking any more.
        assertEquals(30, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `breaking a chest and refilling it counts once, not twice`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("break-refill")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)

        push(token, container(chest, iron to 12L))
        assertEquals(12, storage(worldId).single { it.itemId == iron }.measured)

        // The chest is broken. The block is gone, so the sweep finds nothing at the position.
        push(token, containerInState(chest, "missing"))
        assertTrue(storage(worldId).none { it.itemId == iron }, "the stock went with the chest")

        // A new chest goes down at the same spot and the same twelve go back in. Because a push is
        // an absolute set per container and never a delta, the count returns to 12 — it does not
        // accumulate to 24. Nothing has to identify individual items or stacks for this to hold.
        push(token, container(chest, iron to 12L))

        val storage = storage(worldId).single { it.itemId == iron }
        assertEquals(12, storage.measured)
        assertEquals(1, storage.containerCount)
    }

    // ── Carried shulker boxes (MCO-548) ────────────────────────────────────────

    private val evenUuid = "6a1f0c2e-6c7b-4d55-9a4f-0c1b2a3d4e5f"

    @Test
    fun `a carried shulker box keeps counting, from what is in it now, and says who has it`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, container(box, iron to 12L))

        // Picked up and on its way to the build. The reporter reads the contents off the item, so
        // the count is what is in the box now — two ingots fewer than at the storage.
        val response = push(token, containerInTransit(box, evenUuid, "Even", iron to 10L))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val storage = storage(worldId).single { it.itemId == iron }
        assertEquals(10, storage.measured, "a carried box is not a missing one")
        assertEquals(1, storage.containerCount)

        val tag = containerTags(worldId).single { it.id == box }
        assertEquals("in_transit", tag.state)
        assertEquals(CarrierDto(evenUuid, "Even"), tag.carriedBy)
        // The reporter reads this back after a restart, to tell "logged off" from "lost it".
        assertEquals(CarrierDto(evenUuid, "Even"), reporterTags(token).containers.single { it.id == box }.carriedBy)
    }

    @Test
    fun `a box put back in storage stops naming whoever last had it`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-back")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 10L))

        push(token, container(box, iron to 10L))

        val tag = containerTags(worldId).single { it.id == box }
        assertEquals("ok", tag.state)
        assertNull(tag.carriedBy)
    }

    @Test
    fun `a carried box can still drive a storage-tracked project`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-tracked")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 10L))

        // Its contents are in the measurement, so it is one of the containers a followed count is
        // made of — counting it as unreadable would refuse the switch while the count says 10.
        val tracking = runBlocking { GetStorageTrackingStep.process(projectId) }
        assertEquals(1, (tracking as Result.Success).value.readableContainers)

        val measurements = runBlocking { GetProjectMeasurementsStep.process(projectId) }
        assertEquals(listOf(CarriedBoxes("Even", 1)), (measurements as Result.Success).value.carried)
    }

    @Test
    fun `a player who renamed while carrying is one carrier, under the newer name`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-rename")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val first = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val second = tagContainer(worldId, projectId, 1, 64, 0, kind = "shulker_box")

        // The first box was last read before the rename; nothing about it has changed since, so no
        // push has re-stamped it.
        push(token, containerInTransit(first, evenUuid, "OldName", iron to 1L, seenAt = "2026-09-08T10:10:00Z"))
        push(token, containerInTransit(second, evenUuid, "Even", iron to 1L, seenAt = "2026-09-08T10:20:00Z"))

        val measurements = runBlocking { GetProjectMeasurementsStep.process(projectId) }
        assertEquals(listOf(CarriedBoxes("Even", 2)), (measurements as Result.Success).value.carried)
    }

    @Test
    fun `in transit without a usable carrier is refused, not stored`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-invalid")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")

        val noCarrier = """{"id":$box,"state":"in_transit","seen_at":"2026-09-08T10:05:00Z","items":[]}"""
        assertEquals(HttpStatusCode.BadRequest, push(token, noCarrier).status)
        assertEquals(HttpStatusCode.BadRequest, push(token, containerInTransit(box, "not-a-uuid", "Even")).status)

        assertEquals("unreadable", containerTags(worldId).single { it.id == box }.state)
    }

    @Test
    fun `the database holds a carrier only while in transit, and never half of one`() {
        val worldId = createWorld("carried-check")
        val projectId = createProject(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)

        fun accepts(state: String, uuid: String?, name: String?): Boolean =
            Database.getConnection().use { conn ->
                conn.prepareStatement(
                    "UPDATE container_tags SET state = ?, carried_by_uuid = ?::uuid, carried_by_name = ? WHERE id = ?"
                ).use { st ->
                    st.setString(1, state); st.setString(2, uuid); st.setString(3, name); st.setLong(4, chest)
                    runCatching { st.executeUpdate() }.isSuccess
                }
            }

        assertTrue(accepts("in_transit", evenUuid, "Even"))
        assertTrue(accepts("ok", null, null))
        // A carrier who deleted their account is forgotten, and the box keeps counting (V2_81_0).
        assertTrue(accepts("in_transit", null, null), "in transit, carrier forgotten")
        assertTrue(!accepts("ok", evenUuid, "Even"), "a carrier on a box in storage")
        assertTrue(!accepts("ok", evenUuid, null), "half a carrier on a box in storage")
        assertTrue(!accepts("ok", null, "Even"), "half a carrier on a box in storage")
        assertTrue(!accepts("in_transit", evenUuid, null), "a carrier with no name to show")
    }

    // ── In an ender chest (MCO-628) ────────────────────────────────────────────

    @Test
    fun `a box in its carrier's ender chest keeps counting, and says it is there`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("ender")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 12L))

        val response = push(token, containerInTransit(box, evenUuid, "Even", iron to 12L, carriedIn = "ender_chest"))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        assertEquals(12, storage(worldId).single { it.itemId == iron }.measured)
        val tag = containerTags(worldId).single { it.id == box }
        assertEquals("in_transit", tag.state)
        assertEquals(CarrierDto(evenUuid, "Even"), tag.carriedBy)
        assertEquals("ender_chest", tag.carriedIn)
        assertEquals("ender_chest", reporterTags(token).containers.single { it.id == box }.carriedIn)

        val measurements = runBlocking { GetProjectMeasurementsStep.process(projectId) }
        assertEquals(
            listOf(CarriedBoxes("Even", 1, inEnderChest = true)),
            (measurements as Result.Success).value.carried,
        )
    }

    @Test
    fun `a box taken back out of the ender chest, or put back in storage, stops saying it is in one`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("ender-out")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 12L, carriedIn = "ender_chest"))

        push(token, containerInTransit(box, evenUuid, "Even", iron to 12L))
        assertNull(containerTags(worldId).single { it.id == box }.carriedIn, "back on the player")

        push(token, containerInTransit(box, evenUuid, "Even", iron to 12L, carriedIn = "ender_chest"))
        push(token, container(box, iron to 12L))
        val tag = containerTags(worldId).single { it.id == box }
        assertEquals("ok", tag.state)
        assertNull(tag.carriedIn, "back in storage")
    }

    @Test
    fun `one player's boxes on them and in their ender chest are told apart`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("ender-split")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val onHim = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val stored = tagContainer(worldId, projectId, 1, 64, 0, kind = "shulker_box")
        val alsoStored = tagContainer(worldId, projectId, 2, 64, 0, kind = "shulker_box")

        push(
            token,
            containerInTransit(onHim, evenUuid, "Even", iron to 1L),
            containerInTransit(stored, evenUuid, "Even", iron to 1L, carriedIn = "ender_chest"),
            containerInTransit(alsoStored, evenUuid, "Even", iron to 1L, carriedIn = "ender_chest"),
        )

        val measurements = runBlocking { GetProjectMeasurementsStep.process(projectId) }
        assertEquals(
            listOf(CarriedBoxes("Even", 2, inEnderChest = true), CarriedBoxes("Even", 1)),
            (measurements as Result.Success).value.carried,
        )
        assertEquals(3, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `a player who renamed is one name, whether the box is on them or in their ender chest`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("ender-rename")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val stored = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val carried = tagContainer(worldId, projectId, 1, 64, 0, kind = "shulker_box")

        // The ender-chest box was last read before the rename; nothing about it has changed since.
        push(token, containerInTransit(stored, evenUuid, "OldName", iron to 1L, seenAt = "2026-09-08T10:10:00Z", carriedIn = "ender_chest"))
        push(token, containerInTransit(carried, evenUuid, "Even", iron to 1L, seenAt = "2026-09-08T10:20:00Z"))

        val measurements = runBlocking { GetProjectMeasurementsStep.process(projectId) }
        assertEquals(
            setOf(CarriedBoxes("Even", 1), CarriedBoxes("Even", 1, inEnderChest = true)),
            (measurements as Result.Success).value.carried.toSet(),
        )
    }

    @Test
    fun `a place the webapp does not know reads as on the player rather than refusing the push`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("ender-unknown")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val chest = tagContainer(worldId, projectId, 5, 64, 0)

        val response = push(
            token,
            containerInTransit(box, evenUuid, "Even", iron to 4L, carriedIn = "bundle"),
            container(chest, iron to 3L),
        )
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertNull(containerTags(worldId).single { it.id == box }.carriedIn)
        assertEquals(7, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `tagging a new box where a box in an ender chest stood is a second tag, and the first keeps its place`() =
        testApplication {
            routing { install(AuthPlugin); apiV1Routes() }
            val worldId = createWorld("ender-retag")
            val projectId = createProject(worldId)
            val token = mintReporterToken(worldId)
            val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
            push(token, containerInTransit(box, evenUuid, "Even", iron to 4L, carriedIn = "ender_chest"))

            // A position is only where a box was last set down, so it says nothing about which box a
            // tag means (MCO-873). The box in the ender chest is still the first tag's.
            val response = postTag(worldId, projectId, 0, 64, 0, "shulker_box")
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

            val tags = containerTags(worldId)
            assertEquals(2, tags.size)
            val first = tags.single { it.id == box }
            assertEquals("in_transit", first.state)
            assertEquals("ender_chest", first.carriedIn)
            assertEquals(LocationDto("ender_chest", player = CarrierDto(evenUuid, "Even")), first.location)
            assertEquals(4, storage(worldId).single { it.itemId == iron }.measured)
        }

    @Test
    fun `the database holds an ender chest only for a box in transit`() {
        val worldId = createWorld("ender-check")
        val projectId = createProject(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")

        fun accepts(state: String, carriedIn: String?, uuid: String? = null, name: String? = null): Boolean =
            Database.getConnection().use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE container_tags
                    SET state = ?, carried_in = ?, carried_by_uuid = ?::uuid, carried_by_name = ?
                    WHERE id = ?
                    """.trimIndent()
                ).use { st ->
                    st.setString(1, state); st.setString(2, carriedIn); st.setString(3, uuid); st.setString(4, name)
                    st.setLong(5, box)
                    runCatching { st.executeUpdate() }.isSuccess
                }
            }

        assertTrue(accepts("in_transit", "ender_chest", evenUuid, "Even"))
        // The carrier deleted their account: "in someone's ender chest" is still worth saying.
        assertTrue(accepts("in_transit", "ender_chest"), "carrier forgotten, place kept")
        assertTrue(accepts("in_transit", null, evenUuid, "Even"), "on the player")
        assertTrue(!accepts("ok", "ender_chest"), "an ender chest on a box in storage")
        assertTrue(!accepts("missing", "ender_chest"), "an ender chest on a missing box")
        assertTrue(!accepts("in_transit", "inventory", evenUuid, "Even"), "on the player is NULL, not a value")
    }

    @Test
    fun `a carrier's long name cannot refuse the push it arrives in`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-long-name")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val chest = tagContainer(worldId, projectId, 1, 64, 0)

        // A Floodgate player is ".Name", a proxy may prefix more. Refusing the name would refuse
        // the chest beside it too, on every sweep, for as long as the box is carried.
        val floodgate = ".BedrockPlayer1234"
        val response = push(token, containerInTransit(box, evenUuid, floodgate, iron to 1L), container(chest, iron to 5L))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        assertEquals(floodgate, containerTags(worldId).single { it.id == box }.carriedBy?.name)
        assertEquals(6, storage(worldId).single { it.itemId == iron }.measured)

        // Past the column it is cut, not refused.
        assertEquals(HttpStatusCode.OK, push(token, containerInTransit(box, evenUuid, "x".repeat(80))).status)
        assertEquals("x".repeat(64), containerTags(worldId).single { it.id == box }.carriedBy?.name)
    }

    @Test
    fun `tagging a barrel where a carried box stood leaves the box's tag alone`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("carried-retag")
        val projectId = createProject(worldId)
        val reporterToken = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(reporterToken, containerInTransit(box, evenUuid, "Even", iron to 10L))

        val response = postTag(worldId, projectId, 0, 64, 0, "barrel")
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val tags = containerTags(worldId)
        assertEquals(setOf("shulker_box", "barrel"), tags.map { it.kind }.toSet())
        val boxTag = tags.single { it.id == box }
        assertEquals("in_transit", boxTag.state)
        assertEquals(CarrierDto(evenUuid, "Even"), boxTag.carriedBy)
        assertEquals("unreadable", tags.single { it.kind == "barrel" }.state)
        assertEquals(10, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `tagging a new box where a carried one stood is a second tag, and the carried one keeps counting`() =
        testApplication {
            routing { install(AuthPlugin); apiV1Routes() }
            val worldId = createWorld("carried-replaced")
            val projectId = createProject(worldId)
            val reporterToken = mintReporterToken(worldId)
            val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
            push(reporterToken, containerInTransit(box, evenUuid, "Even", iron to 10L))

            // Alex sets down a different shulker box on the same spot and tags it. Same kind and
            // same position, but the first tag's box is on Even, so it is not this one.
            val response = postTag(worldId, projectId, 0, 64, 0, "shulker_box")
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

            val tags = containerTags(worldId)
            assertEquals(2, tags.size)
            assertEquals(CarrierDto(evenUuid, "Even"), tags.single { it.id == box }.carriedBy)
            assertEquals("unreadable", tags.single { it.id != box }.state)
            assertEquals(10, storage(worldId).single { it.itemId == iron }.measured)
        }

    @Test
    fun `re-tagging a placed box keeps its one tag, and a box tag never takes a chest's`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("box-retag")
        val projectId = createProject(worldId)
        val other = createProject(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val chest = tagContainer(worldId, projectId, 5, 64, 0)

        assertEquals(HttpStatusCode.OK, postTag(worldId, other, 0, 64, 0, "shulker_box").status)
        // A box tag at a chest's position: the chest was broken and a box set down before the
        // reporter saw it. The chest's tag goes at the next read; it is not taken over.
        assertEquals(HttpStatusCode.OK, postTag(worldId, other, 5, 64, 0, "shulker_box").status)

        val tags = containerTags(worldId)
        assertEquals(3, tags.size)
        assertEquals(other, tags.single { it.id == box }.projectId, "the placed box's own tag moved project")
        assertEquals(projectId, tags.single { it.id == chest }.projectId)
        assertEquals("chest", tags.single { it.id == chest }.kind)
    }

    // ── A placed box takes its tag with it (MCO-630, MCO-873) ─────────────────────

    @Test
    fun `a box set down somewhere new takes its tag there, and keeps counting`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("moved")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 10L))

        val response = push(token, containerAt(box, "placed", "minecraft:the_nether", 5, 70, -3, iron to 10L))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val tag = containerTags(worldId).single { it.id == box }
        assertEquals(listOf("minecraft:the_nether", "5", "70", "-3"), listOf(tag.dimension, "${tag.x}", "${tag.y}", "${tag.z}"))
        assertEquals("5,70,-3", tag.groupKey)
        assertEquals("ok", tag.state)
        assertNull(tag.carriedBy)
        assertEquals(LocationDto("placed", "minecraft:the_nether", 5, 70, -3), tag.location)
        assertEquals(projectId, tag.projectId, "the same tag, for the same project")
        assertEquals(10, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `a reporter from before the location field can still move a box with moved_to`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("moved-legacy")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")

        push(token, containerMovedTo(box, "minecraft:overworld", 5, 70, -3, iron to 10L))
        val again = push(token, containerMovedTo(box, "minecraft:overworld", 5, 70, -3, iron to 12L))
        assertEquals(HttpStatusCode.OK, again.status, again.bodyAsText())
        assertEquals(12, storage(worldId).single { it.itemId == iron }.measured)
        assertEquals(LocationDto("placed", "minecraft:overworld", 5, 70, -3), containerTags(worldId).single().location)
    }

    @Test
    fun `a box set down where a chest's tag stands is moved there, not refused`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("moved-onto-chest")
        val boxProject = createProject(worldId)
        val chestProject = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, boxProject, 0, 64, 0, kind = "shulker_box")
        val chest = tagContainer(worldId, chestProject, 5, 70, -3)

        // MCO-630's live test: the chest was broken and the box set down where it stood. The box's
        // stock stays the box's project's, and the chest's tag goes when the reporter finds it gone.
        val response = push(
            token,
            containerAt(box, "placed", "minecraft:overworld", 5, 70, -3, iron to 9L),
            containerInState(chest, "gone"),
        )
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val tags = containerTags(worldId)
        assertEquals(listOf(box), tags.map { it.id })
        assertEquals(listOf(5, 70, -3), tags.single().let { listOf(it.x, it.y, it.z) })
        assertEquals(boxProject, storage(worldId).single { it.itemId == iron }.projectId)
    }

    @Test
    fun `a box inside a tagged chest reports the chest's position without breaking the unique key`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("in-container")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 5, 70, -3)
        val first = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        val second = tagContainer(worldId, projectId, 1, 64, 0, kind = "shulker_box")

        // Two boxes in one tagged chest. The chest counts what is in them, so the boxes count nothing
        // while they are there (MCO-876).
        val response = push(
            token,
            container(chest, iron to 20L),
            containerAt(first, "in_container", "minecraft:overworld", 5, 70, -3),
            containerAt(second, "in_container", "minecraft:overworld", 5, 70, -3),
        )
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val tags = containerTags(worldId)
        for (box in listOf(first, second)) {
            val tag = tags.single { it.id == box }
            assertEquals("ok", tag.state)
            assertEquals(LocationDto("in_container", "minecraft:overworld", 5, 70, -3), tag.location)
        }
        assertEquals(20, storage(worldId).single { it.itemId == iron }.measured)
        // And the pull a restarted reporter seeds from says the same.
        assertEquals(
            LocationDto("in_container", "minecraft:overworld", 5, 70, -3),
            reporterTags(token).containers.single { it.id == first }.location,
        )
    }

    @Test
    fun `a chest's tag never moves, because a chest cannot be carried`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("moved-chest")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)

        val response = push(token, containerAt(chest, "placed", "minecraft:overworld", 5, 70, -3, iron to 1L))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val tag = containerTags(worldId).single { it.id == chest }
        assertEquals(listOf(0, 64, 0), listOf(tag.x, tag.y, tag.z))
        assertEquals(LocationDto("placed", "minecraft:overworld", 0, 64, 0), tag.location)
    }

    @Test
    fun `a move is only ever an ok reading with a dimension`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("moved-invalid")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")

        val missing = """{"id":$box,"state":"missing","seen_at":"2026-09-08T10:05:00Z","items":[],""" +
            """"moved_to":{"dimension":"minecraft:overworld","x":1,"y":2,"z":3}}"""
        assertEquals(HttpStatusCode.BadRequest, push(token, missing).status)
        assertEquals(HttpStatusCode.BadRequest, push(token, containerMovedTo(box, "", 1, 2, 3)).status)
        val missingPlaced = """{"id":$box,"state":"missing","seen_at":"2026-09-08T10:05:00Z","items":[],""" +
            """"location":{"kind":"placed","dimension":"minecraft:overworld","x":1,"y":2,"z":3}}"""
        assertEquals(HttpStatusCode.BadRequest, push(token, missingPlaced).status)
    }

    @Test
    fun `a location must be whole, and on a player exactly when in transit`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("location-invalid")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")

        fun reading(state: String, location: String) =
            """{"id":$box,"state":"$state","seen_at":"2026-09-08T10:05:00Z","items":[],"location":$location}"""
        val player = """{"uuid":"$evenUuid","name":"Even"}"""
        val refused = listOf(
            reading("ok", """{"kind":"in_a_minecart","dimension":"minecraft:overworld","x":1,"y":2,"z":3}"""),
            reading("ok", """{"kind":"placed","dimension":"minecraft:overworld","x":1}"""),
            reading("in_transit", """{"kind":"carried"}"""),
            reading("in_transit", """{"kind":"placed","dimension":"minecraft:overworld","x":1,"y":2,"z":3}"""),
            reading("ok", """{"kind":"ender_chest","player":$player}"""),
        )
        for (body in refused) assertEquals(HttpStatusCode.BadRequest, push(token, body).status, body)
        assertEquals("unreadable", containerTags(worldId).single().state, "nothing refused was stored")

        assertEquals(HttpStatusCode.OK, push(token, reading("in_transit", """{"kind":"ender_chest","player":$player}""")).status)
        val tag = reporterTags(token).containers.single()
        assertEquals(LocationDto("ender_chest", player = CarrierDto(evenUuid, "Even")), tag.location)
        assertEquals("ender_chest", tag.carriedIn, "still said the old way, for a reporter from before MCO-873")
        assertEquals(CarrierDto(evenUuid, "Even"), tag.carriedBy)
    }

    // ── A tag whose container is gone is removed (MCO-873) ──────────────────────

    @Test
    fun `a container found gone loses its tag, its contents and its count`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("gone")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)
        val kept = tagContainer(worldId, projectId, 1, 64, 0)
        push(token, container(chest, iron to 10L), container(kept, iron to 3L))

        val response = push(token, containerInState(chest, "gone"))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(1, contentsResponse(response).removed)

        assertEquals(listOf(kept), containerTags(worldId).map { it.id })
        assertEquals(3, storage(worldId).single { it.itemId == iron }.measured)
        assertEquals(1, storedContentRows(worldId))

        // A chest placed there later is untagged until someone tags it, and tagging it is a new tag.
        assertEquals(HttpStatusCode.OK, postTag(worldId, projectId, 0, 64, 0, "chest").status)
        val fresh = containerTags(worldId).single { it.id != kept }
        assertTrue(fresh.id != chest)
        assertEquals("unreadable", fresh.state)
        assertEquals(false, fresh.stamped)
    }

    @Test
    fun `a shulker box is never gone, because it can turn up again`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("gone-box")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInTransit(box, evenUuid, "Even", iron to 10L))

        val response = push(token, containerInState(box, "gone"))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(0, contentsResponse(response).removed)

        val tag = containerTags(worldId).single()
        assertEquals("missing", tag.state)
        assertNull(tag.carriedBy)
        assertEquals("placed", tag.location?.kind, "no longer on a player")
        assertTrue(storage(worldId).none { it.itemId == iron })
    }

    @Test
    fun `gone for another world's tag is rejected, not obeyed`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("gone-mine")
        val otherWorld = createWorld("gone-theirs")
        val token = mintReporterToken(worldId)
        val theirs = tagContainer(otherWorld, createProject(otherWorld), 0, 64, 0)

        val response = push(token, containerInState(theirs, "gone"))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(1, contentsResponse(response).rejected)
        assertEquals(0, contentsResponse(response).removed)
        assertEquals(1, containerTagRows(otherWorld))
    }

    @Test
    fun `a stamp is recorded once and stays, and is returned to the reporter`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("stamped")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)
        assertEquals(false, reporterTags(token).containers.single().stamped)

        push(token, """{"id":$chest,"state":"ok","seen_at":"2026-09-08T10:00:00Z","items":[],"stamped":true}""")
        assertEquals(true, reporterTags(token).containers.single().stamped)

        // A later reading that does not say so does not unstamp it: only the reporter writes the
        // stamp, and a container that lost it is reported gone instead.
        push(token, container(chest, iron to 1L))
        assertEquals(true, reporterTags(token).containers.single().stamped)

        // Re-tagging clears it: the container standing there now may be a new one, which the sweep
        // would otherwise find unstamped and delete the tag just made.
        assertEquals(HttpStatusCode.OK, postTag(worldId, createProject(worldId), 0, 64, 0, "chest").status)
        assertEquals(false, reporterTags(token).containers.single().stamped)
    }

    @Test
    fun `a gone tag named twice in one push is removed once, and the rest of the push lands`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("gone-twice")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val chest = tagContainer(worldId, projectId, 0, 64, 0)
        val kept = tagContainer(worldId, projectId, 1, 64, 0)

        val response = push(token, containerInState(chest, "gone"), container(chest, iron to 5L), container(kept, iron to 3L))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(listOf(kept), containerTags(worldId).map { it.id })
        assertEquals(3, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `a box tagged where a missing box was last seen is a new tag`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("missing-retag")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        push(token, containerInState(box, "missing"))

        assertEquals(HttpStatusCode.OK, postTag(worldId, projectId, 0, 64, 0, "shulker_box").status)
        val tags = containerTags(worldId)
        assertEquals(2, tags.size)
        assertEquals("missing", tags.single { it.id == box }.state)
    }

    @Test
    fun `a box written in transit by the app before the migration still reads as carried`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("deploy-window")
        val projectId = createProject(worldId)
        val box = tagContainer(worldId, projectId, 0, 64, 0, kind = "shulker_box")
        // What the old app's stampTag writes: the carrier and carried_in, and no location_kind.
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                """
                UPDATE container_tags
                SET state = 'in_transit', carried_by_uuid = ?::uuid, carried_by_name = 'Even', carried_in = 'ender_chest'
                WHERE id = ?
                """.trimIndent()
            ).use { st -> st.setString(1, evenUuid); st.setLong(2, box); st.executeUpdate() }
        }

        val tag = containerTags(worldId).single()
        assertEquals(LocationDto("ender_chest", player = CarrierDto(evenUuid, "Even")), tag.location)
    }

    @Test
    fun `re-tagging a container to another project moves its stock immediately`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("retag-move")
        val from = createProject(worldId)
        val to = createProject(worldId)
        val reporterToken = mintReporterToken(worldId)
        val playerToken = issueToken()
        val chest = tagContainer(worldId, from, 0, 64, 0)
        push(reporterToken, container(chest, iron to 12L))
        assertEquals(12, storage(worldId).single { it.projectId == from }.measured)

        // Re-tagging keeps the row — the position is the identity — so the container's stored
        // contents come along. Both rollups are stale the instant that happens, and waiting for the
        // next sweep to fix it means a world with no reporter stays wrong forever.
        val response = client.post("/api/v1/worlds/$worldId/containers") {
            header("Authorization", "Bearer $playerToken")
            contentType(ContentType.Application.Json)
            setBody(
                """{"dimension":"minecraft:overworld","x":0,"y":64,"z":0,
                    "project_id":$to,"kind":"chest"}""".trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val rows = storage(worldId)
        assertTrue(rows.none { it.projectId == from }, "the old project must stop claiming it")
        assertEquals(12, rows.single { it.projectId == to }.measured)
    }

    // ── The line that must not be crossed ──────────────────────────────────────

    @Test
    fun `a push never touches collected`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("push-collected")
        val projectId = createProject(worldId)
        insertGatheringItem(projectId, iron, "Iron Ingot", required = 500)
        setCollected(projectId, iron, collected = 500, required = 500)
        val token = mintReporterToken(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)

        // The motivating case: you have 500 iron and typed 500 in. Then you tag your first chest
        // and the sweep finds 12. A design that let the measurement win would have just destroyed
        // a correct number with an incomplete measurement. `collected` is the human's; `measured`
        // is evidence; showing the disagreement is phase E's job, not this one's.
        push(token, container(a, iron to 12L))

        assertEquals(500, collectedFor(projectId, iron), "collected is the human's number")
        assertEquals(12, storage(worldId).single { it.itemId == iron }.measured)
    }

    // ── items_of_interest ──────────────────────────────────────────────────────

    @Test
    fun `items of interest covers target items and plan items`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("interest")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        insertGatheringItem(projectId, "minecraft:hopper", "Hopper", required = 64)
        // What the planner expands that into, as the materialised demand holds it.
        insertDemand(projectId, iron, "Iron Ingot")
        insertDemand(projectId, "#minecraft:planks", "Planks")

        val tags = reporterTags(token)
        val interest = tags.itemsOfInterest.single { it.projectId == projectId }.itemIds

        assertTrue("minecraft:hopper" in interest, "the target the build asks for")
        assertTrue(iron in interest, "the plan item you actually go and mine")
        // A tag is not a thing that can be sitting in a chest, so reporting it is pure payload.
        assertTrue(interest.none { it.startsWith("#") }, "tags are not reportable: $interest")
    }

    // ── Authorization ──────────────────────────────────────────────────────────

    @Test
    fun `a reporter token cannot report for another world`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-own")
        val otherWorldId = createWorld("reporter-other")
        val token = mintReporterToken(worldId)

        // The token fixes its world. Naming another is a misconfigured server, and saying so beats
        // silently substituting the right one.
        val response = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"world_id":$otherWorldId,"containers":[]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `a player token may report for a world it belongs to, and not for one it does not`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("sp-report")
        val projectId = createProject(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val playerToken = issueToken()

        // Singleplayer has no server operator, so the integrated server sweeps as the player.
        val ok = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $playerToken")
            contentType(ContentType.Application.Json)
            setBody("""{"world_id":$worldId,"containers":[${containerJson(a, iron to 7L)}]}""")
        }
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertEquals(7, storage(worldId).single { it.itemId == iron }.measured)

        val strangerToken = issueToken(createExtraUser())
        val denied = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $strangerToken")
            contentType(ContentType.Application.Json)
            setBody("""{"world_id":$worldId,"containers":[]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, denied.status)
    }

    // MCO-275: the player-token path through the reporter gate fails closed like the player gate.
    @Test
    fun `a player token whose ban lookup fails cannot report`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("sp-ban-lookup")
        val playerToken = issueToken()

        val response = withBrokenBanLookup(user.id) {
            client.post("/api/v1/reporter/contents") {
                header("Authorization", "Bearer $playerToken")
                contentType(ContentType.Application.Json)
                setBody("""{"world_id":$worldId,"containers":[]}""")
            }
        }

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status, body)
        assertTrue(body.contains("\"unavailable\""), body)
    }

    // MCO-791: a ban is not a demotion. A banned user's reporter tokens stop; a demoted one's do not.
    @Test
    fun `a reporter token whose minter is banned cannot report, and stores nothing`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-banned-minter")
        val projectId = createProject(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val minter = createExtraUser()
        addWorldMember(worldId, minter.id, Role.ADMIN)
        val token = mintReporterToken(worldId, minter.id)

        addRole(minter.id, "banned")
        CacheManager.globalRoles.invalidate(minter.id)
        val response = push(token, container(a, iron to 12L))

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.Forbidden, response.status, body)
        assertTrue(body.contains("\"forbidden\""), body)
        assertTrue(body.contains("minted this reporter token"), "the operator is told whose ban it is: $body")
        assertEquals(0, storedContentRows(worldId), "a refused push must not write container contents")
    }

    @Test
    fun `a reporter token whose minter was demoted keeps reporting`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-demoted-minter")
        val projectId = createProject(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)
        val minter = createExtraUser()
        addWorldMember(worldId, minter.id, Role.ADMIN)
        val token = mintReporterToken(worldId, minter.id)

        // MCO-556: the token speaks for the world, and a demoted admin is still a trusted member.
        setWorldRole(worldId, minter.id, Role.MEMBER)
        CacheManager.globalRoles.invalidate(minter.id)
        val response = push(token, container(a, iron to 12L))

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(12, storage(worldId).single { it.itemId == iron }.measured)
    }

    @Test
    fun `a reporter token whose minter's ban lookup fails cannot report`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-ban-lookup")
        val minter = createExtraUser()
        val token = mintReporterToken(worldId, minter.id)

        val response = withBrokenBanLookup(minter.id) { push(token) }

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status, body)
        assertTrue(body.contains("\"unavailable\""), body)
    }

    // MCO-806: a database error is ours, so the reporter is told to retry, never to re-link.
    @Test
    fun `a reporter token lookup that fails refuses the push with 503, not 401`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-lookup-fails")
        val token = mintReporterToken(worldId)

        val response = withUnreadableTable("reporter_token") { push(token) }

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status, body)
        assertTrue(body.contains("\"unavailable\""), body)
    }

    @Test
    fun `a player token lookup that fails on a reporter route refuses the push with 503, not 401`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("sp-lookup-fails")
        val playerToken = issueToken()

        val response = withUnreadableTable("api_token") {
            client.post("/api/v1/reporter/contents") {
                header("Authorization", "Bearer $playerToken")
                contentType(ContentType.Application.Json)
                setBody("""{"world_id":$worldId,"containers":[]}""")
            }
        }

        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status, body)
        assertTrue(body.contains("\"unavailable\""), body)
    }

    @Test
    fun `a reporter token whose minter was deleted keeps reporting`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-deleted-minter")
        val token = mintReporterToken(worldId)
        // The state `ON DELETE SET NULL` leaves behind, without deleting the shared test user.
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.update("UPDATE reporter_token SET created_by = NULL WHERE world_id = ?"),
                parameterSetter = { st, _ -> st.setInt(1, worldId) },
            ).process(Unit)
        }

        val response = push(token)

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
    }

    @Test
    fun `a player token must name a world, because nothing else says which`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val response = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer ${issueToken()}")
            contentType(ContentType.Application.Json)
            setBody("""{"containers":[]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `a reporter token still opens no player route`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("reporter-still-scoped")
        val token = mintReporterToken(worldId)

        // MCO-531's property must survive this issue adding a route that *does* accept it.
        for (path in listOf("/api/v1/worlds", "/api/v1/worlds/$worldId/projects", "/api/v1/worlds/$worldId/storage")) {
            assertEquals(
                HttpStatusCode.Unauthorized,
                getWithToken(path, token).status,
                "a reporter token must not authenticate against $path",
            )
        }
    }

    @Test
    fun `storage is membership-gated`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("storage-gate")
        val strangerToken = issueToken(createExtraUser())
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/v1/worlds/$worldId/storage") {
                header("Authorization", "Bearer $strangerToken")
            }.status,
        )
    }

    // ── The heartbeat ──────────────────────────────────────────────────────────

    @Test
    fun `an empty push is the heartbeat, and stamps the reporter`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("heartbeat")
        val token = mintReporterToken(worldId)

        // A reporter with nothing to report still pushes; that is why there is no separate
        // heartbeat endpoint.
        val response = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"containers":[],"reporter_version":"0.3.0+1.21.11"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())

        val (lastUsed, version) = reporterStamp(worldId)
        assertNotNull(lastUsed, "an empty push is still a sign of life")
        assertEquals("0.3.0+1.21.11", version)
    }

    @Test
    fun `a malformed seen_at is rejected rather than stored`() = testApplication {
        routing { install(AuthPlugin); apiV1Routes() }
        val worldId = createWorld("bad-seen-at")
        val projectId = createProject(worldId)
        val token = mintReporterToken(worldId)
        val a = tagContainer(worldId, projectId, 0, 64, 0)

        val response = client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"containers":[{"id":$a,"state":"ok","seen_at":"yesterday","items":[]}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    // --- helpers -------------------------------------------------------------

    private fun container(id: Long, vararg items: Pair<String, Long>) = containerJson(id, *items)

    private fun containerJson(id: Long, vararg items: Pair<String, Long>): String {
        val itemJson = items.joinToString(",") { """{"item_id":"${it.first}","count":${it.second}}""" }
        return """{"id":$id,"state":"ok","seen_at":"2026-09-08T10:00:00Z","items":[$itemJson]}"""
    }

    private fun containerInState(id: Long, state: String) =
        """{"id":$id,"state":"$state","seen_at":"2026-09-08T10:05:00Z","items":[]}"""

    private fun containerMovedTo(id: Long, dimension: String, x: Int, y: Int, z: Int, vararg items: Pair<String, Long>): String {
        val itemJson = items.joinToString(",") { """{"item_id":"${it.first}","count":${it.second}}""" }
        return """{"id":$id,"state":"ok","seen_at":"2026-09-08T10:20:00Z","items":[$itemJson],""" +
            """"moved_to":{"dimension":"$dimension","x":$x,"y":$y,"z":$z}}"""
    }

    private fun containerAt(
        id: Long,
        kind: String,
        dimension: String,
        x: Int,
        y: Int,
        z: Int,
        vararg items: Pair<String, Long>,
    ): String {
        val itemJson = items.joinToString(",") { """{"item_id":"${it.first}","count":${it.second}}""" }
        return """{"id":$id,"state":"ok","seen_at":"2026-09-08T10:20:00Z","items":[$itemJson],""" +
            """"location":{"kind":"$kind","dimension":"$dimension","x":$x,"y":$y,"z":$z}}"""
    }

    private suspend fun ApplicationTestBuilder.postTag(worldId: Int, projectId: Int, x: Int, y: Int, z: Int, kind: String) =
        client.post("/api/v1/worlds/$worldId/containers") {
            header("Authorization", "Bearer ${issueToken()}")
            contentType(ContentType.Application.Json)
            setBody(
                """{"dimension":"minecraft:overworld","x":$x,"y":$y,"z":$z,"project_id":$projectId,"kind":"$kind"}"""
            )
        }

    private fun containerTagRows(worldId: Int): Int =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM container_tags WHERE world_id = ?").use { st ->
                st.setInt(1, worldId)
                st.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
        }

    private suspend fun contentsResponse(response: HttpResponse): ReporterContentsResponse =
        apiJson.decodeFromString(ReporterContentsResponse.serializer(), response.bodyAsText())

    private fun containerInTransit(
        id: Long,
        uuid: String,
        name: String,
        vararg items: Pair<String, Long>,
        seenAt: String = "2026-09-08T10:10:00Z",
        carriedIn: String? = null,
    ): String {
        val itemJson = items.joinToString(",") { """{"item_id":"${it.first}","count":${it.second}}""" }
        val where = carriedIn?.let { ""","carried_in":"$it"""" } ?: ""
        return """{"id":$id,"state":"in_transit","seen_at":"$seenAt","items":[$itemJson],""" +
            """"carried_by":{"uuid":"$uuid","name":"$name"}$where}"""
    }

    private suspend fun ApplicationTestBuilder.push(token: String, vararg containers: String): HttpResponse =
        client.post("/api/v1/reporter/contents") {
            header("Authorization", "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody("""{"swept_at":"2026-09-08T10:00:00Z","containers":[${containers.joinToString(",")}]}""")
        }

    private suspend fun ApplicationTestBuilder.storage(worldId: Int): List<WorldStorageDto> {
        val response = client.get("/api/v1/worlds/$worldId/storage") {
            header("Authorization", "Bearer ${issueToken()}")
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return apiJson.decodeFromString(ListSerializer(WorldStorageDto.serializer()), response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.containerTags(worldId: Int): List<ContainerTagDto> {
        val response = client.get("/api/v1/worlds/$worldId/containers") {
            header("Authorization", "Bearer ${issueToken()}")
        }
        return apiJson.decodeFromString(ContainerTagsResponse.serializer(), response.bodyAsText()).containers
    }

    private suspend fun ApplicationTestBuilder.reporterTags(token: String): ReporterTagsResponse {
        val response = client.get("/api/v1/reporter/tags") { header("Authorization", "Bearer $token") }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return apiJson.decodeFromString(ReporterTagsResponse.serializer(), response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.getWithToken(path: String, token: String): HttpResponse =
        client.get(path) { header("Authorization", "Bearer $token") }

    private suspend fun ApplicationTestBuilder.deleteWithToken(path: String, token: String): HttpResponse =
        client.delete(path) { header("Authorization", "Bearer $token") }

    private fun issueToken(user: TokenProfile = this.user): String = runBlocking {
        val token = ApiCrypto.newToken()
        CreateApiTokenStep.process(CreateApiTokenInput(user.id, ApiCrypto.sha256Hex(token), "test"))
        token
    }

    private fun mintReporterToken(worldId: Int, minterId: Int = user.id): String = runBlocking {
        val token = ApiCrypto.newToken()
        CreateReporterTokenStep.process(
            CreateReporterTokenInput(worldId, ApiCrypto.sha256Hex(token), "test reporter", minterId)
        )
        token
    }

    private fun addWorldMember(worldId: Int, userId: Int, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, userId); st.setInt(2, worldId); st.setString(3, "minter-$userId"); st.setInt(4, role.level)
            },
        ).process(Unit)
    }

    private fun setWorldRole(worldId: Int, userId: Int, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE world_members SET world_role = ? WHERE world_id = ? AND user_id = ?"),
            parameterSetter = { st, _ -> st.setInt(1, role.level); st.setInt(2, worldId); st.setInt(3, userId) },
        ).process(Unit)
    }

    /** Container contents rows in [worldId], read straight from the table rather than the rollup. */
    private fun storedContentRows(worldId: Int): Int =
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                """
                SELECT COUNT(*) FROM container_contents cc
                JOIN container_tags ct ON ct.id = cc.container_tag_id
                WHERE ct.world_id = ?
                """.trimIndent()
            ).use { st ->
                st.setInt(1, worldId)
                st.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
        }

    private fun createWorld(name: String): Int = runBlocking {
        (CreateWorldStep(user).process(
            CreateWorldInput("$name-${System.nanoTime()}", "test", MinecraftVersion.fromString("1.21.4"))
        ) as Result.Success).value
    }

    private fun createProject(worldId: Int): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { st, _ ->
                st.setString(1, "Reporter IT Project ${System.nanoTime()}")
                st.setInt(2, worldId)
            }
        ).process(Unit) as Result.Success).value
    }

    private fun tagContainer(worldId: Int, projectId: Int, x: Int, y: Int, z: Int, kind: String = "chest"): Long =
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO container_tags
                    (world_id, project_id, dimension, x, y, z, group_key, kind, tagged_by)
                VALUES (?, ?, 'minecraft:overworld', ?, ?, ?, ?, ?, ?)
                RETURNING id
                """.trimIndent()
            ).use { st ->
                st.setInt(1, worldId); st.setInt(2, projectId)
                st.setInt(3, x); st.setInt(4, y); st.setInt(5, z)
                st.setString(6, "$x,$y,$z"); st.setString(7, kind); st.setInt(8, user.id)
                st.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
            }
        }

    private fun insertGatheringItem(projectId: Int, itemId: String, name: String, required: Int): Int =
        runBlocking {
            (DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    "INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?) RETURNING id"
                ),
                parameterSetter = { st, _ ->
                    st.setInt(1, projectId); st.setString(2, itemId)
                    st.setString(3, name); st.setInt(4, required)
                }
            ).process(Unit) as Result.Success).value
        }

    /** Seeds the materialised plan demand directly — this test is about the union, not the planner. */
    private fun insertDemand(projectId: Int, itemId: String, name: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO project_demand (project_id, item_id, item_name, quantity, activity_group, node_status)
                VALUES (?, ?, ?, 1, 'GATHER', 'RAW_GATHER')
                """.trimIndent()
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, projectId); st.setString(2, itemId); st.setString(3, name)
            }
        ).process(Unit)
    }

    private fun setCollected(projectId: Int, itemId: String, collected: Int, required: Long) = runBlocking {
        UpsertProgressByItemStep.process(
            UpsertProgressByItemInput(projectId, itemId, delta = collected, required = required)
        )
    }

    private fun collectedFor(projectId: Int, itemId: String): Int =
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT collected FROM resource_gathering_progress WHERE project_id = ? AND item_id = ?"
            ).use { st ->
                st.setInt(1, projectId); st.setString(2, itemId)
                st.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        }

    private fun reporterStamp(worldId: Int): Pair<java.sql.Timestamp?, String?> =
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "SELECT last_used_at, reporter_version FROM reporter_token WHERE world_id = ? ORDER BY id DESC LIMIT 1"
            ).use { st ->
                st.setInt(1, worldId)
                st.executeQuery().use { rs ->
                    if (rs.next()) rs.getTimestamp(1) to rs.getString(2) else null to null
                }
            }
        }
}
