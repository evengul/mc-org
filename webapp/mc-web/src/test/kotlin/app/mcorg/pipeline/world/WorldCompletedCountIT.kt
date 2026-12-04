package app.mcorg.pipeline.world

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.commonsteps.GetPermittedWorldsInput
import app.mcorg.pipeline.world.commonsteps.GetPermittedWorldsStep
import app.mcorg.pipeline.world.commonsteps.GetWorldStep
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals

/**
 * A world's "completed" count is what was built: DONE and DECOMMISSIONED, as the old COMPLETED stage
 * counted them (MCO-579). A farm that ran and was switched off is still a farm that was built.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WorldCompletedCountIT : WithUser() {

    @Test
    fun `built projects count as completed whether or not they still run`() = runBlocking {
        val worldId = (CreateWorldStep(user).process(
            CreateWorldInput(name = "Completed count", description = "test", version = MinecraftVersion.fromString("1.21.4"))
        ) as Result.Success).value
        listOf("DONE", "DECOMMISSIONED", "OPEN", "PAUSED", "SHELVED").forEach { project(worldId, it) }

        val single = (GetWorldStep.process(worldId) as Result.Success).value
        val listed = (GetPermittedWorldsStep.process(GetPermittedWorldsInput(userId = user.id)) as Result.Success)
            .value.single { it.id == worldId }

        assertEquals(2, single.completedProjects)
        assertEquals(2, listed.completedProjects)
        assertEquals(5, single.totalProjects)
    }

    private suspend fun project(worldId: Int, state: String) {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', ?, 0, 0, 0, 'OVERWORLD')"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, "p-$state")
                stmt.setInt(2, worldId)
                stmt.setString(3, state)
            }
        ).process(Unit)
    }
}
