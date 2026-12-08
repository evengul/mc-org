package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.giveBaseListToFirstWay
import app.mcorg.pipeline.idea.commonsteps.replaceBaseRequirements
import app.mcorg.pipeline.idea.commonsteps.replaceIdeaProductionModes
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.CreateIdeaInput
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

data class UpdateDesignInput(val ideaId: Int, val createInput: CreateIdeaInput)

/**
 * Saves a design in place (MCO-640): its row, its material list and its production modes, in one
 * transaction. The design stays visible to everyone who could see it throughout — there is no
 * longer a revert-to-draft that hid it until the next save.
 *
 * The form posts every field, so the lists are replaced rather than merged.
 */
object UpdateDesignStep : Step<UpdateDesignInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: UpdateDesignInput): Result<AppFailure.DatabaseError, Int> {
        return DatabaseSteps.transaction(
            step = { connection ->
                object : Step<UpdateDesignInput, AppFailure.DatabaseError, Int> {
                    override suspend fun process(input: UpdateDesignInput): Result<AppFailure.DatabaseError, Int> {
                        val authorJson = input.createInput.author?.let { Json.encodeToString(Author.serializer(), it) }
                        val versionRangeJson = input.createInput.versions?.let { DesignVersionsJson.encode(it) }
                        val categoryDataJson = Json.encodeToString(
                            MapSerializer(String.serializer(), CategoryValue.serializer()),
                            input.createInput.categoryData
                        )

                        val updateResult = DatabaseSteps.update<UpdateDesignInput>(
                            sql = SafeSQL.update("""
                                UPDATE ideas SET
                                    name = ?, description = ?, category = ?, author = ?::jsonb,
                                    difficulty = ?, minecraft_version_range = ?::jsonb, category_data = ?::jsonb,
                                    dupes_tnt = ?, dupes_blocks = ?, updated_at = NOW()
                                WHERE id = ?
                            """.trimIndent()),
                            parameterSetter = { stmt, _ ->
                                stmt.setString(1, input.createInput.name)
                                stmt.setString(2, input.createInput.description)
                                stmt.setString(3, input.createInput.category.name)
                                stmt.setString(4, authorJson)
                                stmt.setString(5, input.createInput.difficulty?.name)
                                stmt.setString(6, versionRangeJson)
                                stmt.setString(7, categoryDataJson)
                                stmt.setBoolean(8, input.createInput.dupesTnt)
                                stmt.setBoolean(9, input.createInput.dupesBlocks)
                                stmt.setInt(10, input.ideaId)
                            },
                            connection
                        ).process(input)

                        if (updateResult is Result.Failure) return updateResult

                        // Delete old item requirements
                        DatabaseSteps.update<Int>(
                            sql = SafeSQL.delete("DELETE FROM idea_item_requirements WHERE idea_id = ?"),
                            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
                            connection
                        ).process(input.ideaId)

                        // Insert new item requirements — the base list, and only when no build-time
                        // mode carries one of its own (MCO-463: those replace the base list). When
                        // one does, the base list is the first way's (MCO-802).
                        val ways = input.createInput.productionModes.giveBaseListToFirstWay(input.createInput.itemRequirements)
                        if (input.createInput.itemRequirements.isNotEmpty() && !ways.modes.replaceBaseRequirements()) {
                            val requirementResult = DatabaseSteps.batchUpdate<Pair<String, Int>>(
                                SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, ?, ?)"),
                                parameterSetter = { stmt, (itemId, quantity) ->
                                    stmt.setInt(1, input.ideaId)
                                    stmt.setString(2, itemId)
                                    stmt.setInt(3, quantity)
                                },
                                chunkSize = 500,
                                transactionConnection = connection
                            ).process(input.createInput.itemRequirements.entries.map { it.key to it.value })

                            if (requirementResult is Result.Failure) return requirementResult
                        }

                        val productions = replaceIdeaProductionModes(
                            input.ideaId,
                            ways.modes,
                            connection,
                        )
                        if (productions is Result.Failure) return productions

                        return Result.success(input.ideaId)
                    }
                }
            }
        ).process(input)
    }
}
