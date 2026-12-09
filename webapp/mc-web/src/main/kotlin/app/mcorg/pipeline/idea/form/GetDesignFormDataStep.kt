package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.DesignCreditsJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val rowJson = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * A stored design read back into the form's shape, for editing it (MCO-640).
 *
 * Everything the design holds has to come back, because saving the form replaces the design
 * wholesale: `replaceIdeaProductionModes` opens with an unconditional DELETE, so a key missing here
 * is not "left alone", it is deleted on save. Editing a description once silently wiped every rate
 * the farm had.
 *
 * Null when the design does not exist.
 */
val GetDesignFormDataStep = DatabaseSteps.query<Int, DesignFormData?>(
    sql = SafeSQL.select(
        """
        SELECT
            i.name, i.description, i.difficulty, i.category,
            i.author::text AS author,
            i.minecraft_version_range::text AS minecraft_version_range,
            i.category_data::text AS category_data,
            i.dupes_tnt, i.dupes_blocks,
            array_to_json(i.sub_authors)::text AS credits,
            COALESCE(
                -- Base list only; build-time modes carry theirs alongside the mode
                -- (MCO-463, V2_61_0), and json_object_agg over both would collapse four
                -- variants onto one key per item.
                (SELECT json_object_agg(item_id, quantity)
                 FROM idea_item_requirements WHERE idea_id = i.id AND mode_id IS NULL),
                '{}'
            )::text AS item_requirements,
            COALESCE(
                -- kind, requirements and uses ride along for the same reason rates do: saving the
                -- form replaces the design's modes wholesale, so a key missing here is
                -- deleted rather than left alone. Editing a four-variant farm would
                -- otherwise flatten it back to one nameless mode.
                (SELECT json_agg(
                            json_build_object(
                                'name', m.name,
                                'kind', m.kind,
                                'rates', COALESCE(m.rates, '{}'::json),
                                'requirements', COALESCE(m.requirements, '{}'::json),
                                'uses', COALESCE(m.uses, '{}'::json)
                            )
                            ORDER BY m.position, m.id
                        )
                 FROM (
                     SELECT pm.id, pm.name, pm.position, pm.kind,
                            (SELECT json_object_agg(r.item_id, r.rate_per_hour)
                             FROM idea_production_rates r WHERE r.mode_id = pm.id) AS rates,
                            (SELECT json_object_agg(mr.item_id, mr.quantity)
                             FROM idea_item_requirements mr WHERE mr.mode_id = pm.id) AS requirements
                            ,
                            (SELECT json_object_agg(u.item_id, u.rate_per_hour)
                             FROM idea_production_uses u WHERE u.mode_id = pm.id) AS uses
                     FROM idea_production_modes pm
                     WHERE pm.idea_id = i.id
                 ) m),
                '[]'
            )::text AS production_modes
        FROM ideas i
        WHERE i.id = ?
        """.trimIndent()
    ),
    parameterSetter = { stmt, id -> stmt.setInt(1, id) },
    resultMapper = { rs ->
        if (!rs.next()) null else DesignFormData(
            name = rs.getString("name"),
            description = rs.getString("description"),
            difficulty = rs.getString("difficulty")?.let { IdeaDifficulty.valueOf(it) },
            category = IdeaCategory.valueOf(rs.getString("category")),
            author = rs.getString("author")?.let { rowJson.decodeFromString(Author.serializer(), it) },
            versions = rs.getString("minecraft_version_range")?.let { DesignVersionsJson.decode(it) },
            dupesTnt = rs.getBoolean("dupes_tnt"),
            dupesBlocks = rs.getBoolean("dupes_blocks"),
            credits = DesignCreditsJson.decode(rs.getString("credits")).takeIf { it.isNotEmpty() },
            categoryData = rowJson.decodeFromString(
                MapSerializer(String.serializer(), CategoryValue.serializer()),
                rs.getString("category_data") ?: "{}",
            ).takeIf { it.isNotEmpty() },
            itemRequirements = rowJson.decodeFromString(
                MapSerializer(String.serializer(), Int.serializer()),
                rs.getString("item_requirements") ?: "{}",
            ).takeIf { it.isNotEmpty() },
            productionModes = rowJson.decodeFromString(
                ListSerializer(DesignFormProductionMode.serializer()),
                rs.getString("production_modes") ?: "[]",
            ).withStandInNamesBlank().takeIf { it.isNotEmpty() },
        )
    }
)
