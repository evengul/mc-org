package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import kotlinx.coroutines.runBlocking

/**
 * Designs as the designs page reads them: an `ideas` row, its modes and rates, and its material
 * list. Shared by the step test and the page's IT, which both need outputs and materials.
 */
object DesignFixtures {
    const val UNKNOWN_AUTHOR = """{"type": "app.mcorg.domain.model.idea.Author.Unknown"}"""

    fun namedAuthor(name: String) = """{"name": "$name", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""

    private const val FROM_1_21 =
        """{"from": {"type": "app.mcorg.domain.model.minecraft.MinecraftVersion.Release", "major": 1, "minor": 21, "patch": 0}, "type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded"}"""

    fun clear() = runBlocking {
        DatabaseSteps.update<Unit>(SafeSQL.delete("DELETE FROM ideas"), { _, _ -> }).process(Unit)
    }

    fun design(
        name: String,
        createdBy: Int,
        visibility: IdeaVisibility = IdeaVisibility.PUBLIC,
        category: IdeaCategory = IdeaCategory.FARM,
        /** Null is a credit nobody has given yet (MCO-640). */
        author: String? = namedAuthor("Mossbottom"),
        versionRange: String? = FROM_1_21,
        active: Boolean = true,
        dupesTnt: Boolean = false,
        dupesBlocks: Boolean = false,
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (name, description, category, author, difficulty, minecraft_version_range,
                                   category_data, created_by, visibility, is_active, dupes_tnt, dupes_blocks)
                VALUES (?, '', ?, ?::jsonb, 'MID_GAME', ?::jsonb, '{}', ?, ?, ?, ?, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { ps, _ ->
                ps.setString(1, name)
                ps.setString(2, category.name)
                ps.setString(3, author)
                ps.setString(4, versionRange)
                ps.setInt(5, createdBy)
                ps.setString(6, visibility.name)
                ps.setBoolean(7, active)
                ps.setBoolean(8, dupesTnt)
                ps.setBoolean(9, dupesBlocks)
            },
        ).process(Unit)
        (result as Result.Success).value
    }

    /** A mode making [rates] (item id to items per hour, null for unmeasured). Returns the mode's id. */
    fun mode(ideaId: Int, name: String, position: Int, rates: Map<String, Int?>, kind: String = "RUNTIME"): Int = runBlocking {
        val modeId = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position, kind) VALUES (?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { ps, _ ->
                ps.setInt(1, ideaId)
                ps.setString(2, name)
                ps.setInt(3, position)
                ps.setString(4, kind)
            },
        ).process(Unit) as Result.Success).value
        rates.forEach { (itemId, rate) ->
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert("INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"),
                parameterSetter = { ps, _ ->
                    ps.setInt(1, modeId)
                    ps.setString(2, itemId)
                    if (rate == null) ps.setNull(3, java.sql.Types.INTEGER) else ps.setInt(3, rate)
                },
            ).process(Unit)
        }
        modeId
    }

    fun materials(ideaId: Int, quantities: Map<String, Int>, modeId: Int? = null) = runBlocking {
        quantities.forEach { (itemId, quantity) ->
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity, mode_id) VALUES (?, ?, ?, ?)"),
                parameterSetter = { ps, _ ->
                    ps.setInt(1, ideaId)
                    ps.setString(2, itemId)
                    ps.setInt(3, quantity)
                    if (modeId == null) ps.setNull(4, java.sql.Types.INTEGER) else ps.setInt(4, modeId)
                },
            ).process(Unit)
        }
    }
}
