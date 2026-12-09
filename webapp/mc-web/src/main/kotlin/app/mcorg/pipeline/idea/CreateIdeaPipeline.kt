package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.PerformanceTestData
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.IdeaProductionModeInput
import app.mcorg.pipeline.idea.commonsteps.listsToSave
import app.mcorg.pipeline.idea.commonsteps.replaceIdeaProductionModes
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

data class CreateIdeaInput(
    val name: String,
    val description: String,
    val category: IdeaCategory,
    /** Optional (MCO-447). */
    val difficulty: IdeaDifficulty?,
    val labels: List<String>,
    /** Null until "Who made it" is answered; a private design may be saved without it (MCO-640). */
    val author: Author?,
    /** Who did which part, beside the designer [author] (MCO-837). In the order they were given. */
    val credits: List<DesignCredit> = emptyList(),
    /** Null until a range is chosen (MCO-640). */
    val versions: DesignVersions?,
    val testData: PerformanceTestData?,
    val itemRequirements: Map<String, Int>,
    /**
     * What the idea produces, by mode. Empty for anything that produces nothing — most builds.
     * Relational rather than part of [categoryData] so demand can be matched against it and so a
     * mob farm inside a storage build can declare output without being categorised as a farm.
     */
    val productionModes: List<IdeaProductionModeInput> = emptyList(),
    val categoryData: Map<String, CategoryValue>,
    /** What it copies (MCO-484). False is "it doesn't". */
    val dupesTnt: Boolean = false,
    val dupesBlocks: Boolean = false,
)

data class CreateIdeaStep(val userId: Int) : Step<CreateIdeaInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: CreateIdeaInput): Result<AppFailure.DatabaseError, Int> {
        return DatabaseSteps.transaction(
            step = { connection ->
                object : Step<CreateIdeaInput, AppFailure.DatabaseError, Int> {
                    override suspend fun process(input: CreateIdeaInput): Result<AppFailure.DatabaseError, Int> {
                        // Serialize complex fields to JSON
                        val authorJson = input.author?.let { Json.encodeToString(Author.serializer(), it) }
                        val versionRangeJson = input.versions?.let { DesignVersionsJson.encode(it) }
                        val categoryDataJson = Json.encodeToString(MapSerializer(String.serializer(), CategoryValue.serializer()), input.categoryData)

                        // Insert idea
                        val ideaIdResult = DatabaseSteps.update<CreateIdeaInput>(
                            sql = SafeSQL.insert("""
                            INSERT INTO ideas (
                                name, description, category, author, sub_authors, labels,
                                difficulty, minecraft_version_range, category_data, created_by,
                                dupes_tnt, dupes_blocks, created_at, updated_at
                            )
                            VALUES (?, ?, ?, ?::jsonb, ARRAY(SELECT jsonb_array_elements(?::jsonb)), ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, NOW(), NOW())
                            RETURNING id
                        """),
                            parameterSetter = { statement, _ ->
                                statement.setString(1, input.name)
                                statement.setString(2, input.description)
                                statement.setString(3, input.category.name)
                                statement.setString(4, authorJson)

                                // Credits (MCO-837), one jsonb element each: see DesignCreditsJson.
                                statement.setString(5, DesignCreditsJson.encode(input.credits))

                                // Convert labels to PostgreSQL array
                                val labelsArray = statement.connection.createArrayOf("text", emptyArray())
                                statement.setArray(6, labelsArray)

                                statement.setString(7, input.difficulty?.name)
                                statement.setString(8, versionRangeJson)
                                statement.setString(9, categoryDataJson)
                                statement.setInt(10, userId)
                                statement.setBoolean(11, input.dupesTnt)
                                statement.setBoolean(12, input.dupesBlocks)
                            },
                            connection
                        ).process(input)

                        if (ideaIdResult is Result.Failure) {
                            return ideaIdResult
                        }

                        val ideaId = ideaIdResult.getOrNull()!!

                        // Insert test data if provided
                        if (input.testData != null) {
                            val testDataResult = DatabaseSteps.update<PerformanceTestData>(
                                sql = SafeSQL.insert("""
                                INSERT INTO idea_test_data (idea_id, mspt, hardware, minecraft_version, created_at)
                                VALUES (?, ?, ?, ?, NOW())
                            """),
                                parameterSetter = { statement, _ ->
                                    statement.setInt(1, ideaId)
                                    statement.setDouble(2, input.testData.mspt)
                                    statement.setString(3, input.testData.hardware)
                                    statement.setString(4, input.testData.version.toString())
                                },
                                connection
                            ).process(input.testData)

                            if (testDataResult is Result.Failure) {
                                return testDataResult
                            }
                        }

                        // Skipped when build-time modes carry their own lists: those replace the
                        // base list rather than adding to it (MCO-463), and keeping both would
                        // leave a list belonging to none of the variants. The base list is then the
                        // first way's instead (MCO-802). When only one way has a list, that list is
                        // the base list (MCO-805).
                        val lists = input.productionModes.listsToSave(input.itemRequirements)
                        if (lists.baseList.isNotEmpty()) {
                            val requirementResult = DatabaseSteps.batchUpdate<Pair<String, Int>>(
                                SafeSQL.insert("""
                                    INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, ?, ?)
                                """.trimIndent()),
                                parameterSetter = { statement, (itemId, quantity) ->
                                    statement.setInt(1, ideaId)
                                    statement.setString(2, itemId)
                                    statement.setInt(3, quantity)
                                },
                                chunkSize = 500,
                                transactionConnection = connection
                            ).process(lists.baseList.toList())

                            if (requirementResult is Result.Failure) {
                                return requirementResult
                            }
                        }

                        val productions = replaceIdeaProductionModes(ideaId, lists.modes, connection)
                        if (productions is Result.Failure) {
                            return productions
                        }

                        return Result.success(ideaId)
                    }
                }
            }
        ).process(input)
    }
}
