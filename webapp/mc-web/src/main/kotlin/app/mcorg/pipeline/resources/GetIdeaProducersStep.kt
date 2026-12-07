package app.mcorg.pipeline.resources

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionFit
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure

/**
 * What to look up: the items a plan demands, who is asking, and the version of the world asking.
 *
 * The viewer is not optional. Visibility is the difference between a bank of one public design
 * and a bank of eleven (measured 2026-08-23: every idea carrying production data is `PRIVATE`,
 * and the only `PUBLIC` one declares no production), so a lookup that forgot the viewer would
 * quietly return nothing and read as "no design matches".
 */
data class IdeaProducerInput(
    val itemIds: Collection<String>,
    val viewerId: Int,
    /** The world the plan belongs to: a design shared with it is suggested there (MCO-774). */
    val worldId: Int,
    val worldVersion: MinecraftVersion,
)

/**
 * The designs in the bank that produce any of [IdeaProducerInput.itemIds] (MCO-294).
 *
 * Uses `idea_production_rates_item_id_idx`, which V2_57_0 added with the comment "MCO-294's
 * lookup direction: which ideas produce this item, and how fast at best?" — this is that query.
 *
 * ## Visibility
 *
 * Public designs plus the viewer's own, which is
 * [app.mcorg.pipeline.idea.GetDesignSummariesStep]'s rule for the hub (MCO-291) and must stay the same
 * rule: a suggestion the viewer cannot then open would be worse than no suggestion. `is_active`
 * goes with it — an idea being edited is not in the hub and should not be suggested either.
 *
 * A private design shared with a world (MCO-774) is suggested in *that* world only, not in every
 * world of a viewer who can read it: the import takes a design that is not public only into a
 * world it is shared with (`ValidateImportTargetStep`), and a suggestion should not lead to that
 * refusal any more than to the version one below.
 *
 * ## Version
 *
 * A design that works in no range holding [IdeaProducerInput.worldVersion] is left out: the import
 * refuses it ("This design does not work in this world's Minecraft version"), so suggesting it only
 * leads the user to that refusal. One that works there only with changes is kept and carries the
 * version, so the line can say so (MCO-454). The ranges are JSON, so they are checked here rather
 * than in SQL, with the same [DesignVersions.fit] the import uses — decoded once per idea, and an
 * idea whose ranges will not decode is left out on its own rather than failing every suggestion.
 *
 * ## Dupers
 *
 * A world can leave designs that dupe TNT, or dupe other blocks, out of its suggestions (MCO-484).
 * That is a filter on the bank, so it applies here, before the per-world dismissals, which are about
 * items rather than designs ([farmDismissalsFor]). Only suggestions read it: the Designs page and
 * import never do.
 *
 * ## MAX over modes
 *
 * An idea can describe several ways of running the same farm (V2_57_0), so a rate is picked per
 * item as the best any mode achieves. That mixes modes — the fastest mode for bones need not be the
 * fastest for blaze rods. For runtime modes it is exact: a built farm supplies what every one of its
 * modes makes (MCO-588). For build-time variants it is "at best": the import keeps one variant, so
 * the farm built may be the slower one.
 * `MAX` skips NULLs, so an item returns null only when no mode ever measured it.
 */
object GetIdeaProducersStep : Step<IdeaProducerInput, AppFailure, List<IdeaProducer>> {

    private val query = DatabaseSteps.query<IdeaProducerInput, List<Row>>(
        sql = SafeSQL.select(
            """
            SELECT m.idea_id, i.name AS idea_name, i.minecraft_version_range, r.item_id,
                   MAX(r.rate_per_hour) AS rate_per_hour
            FROM idea_production_rates r
            JOIN idea_production_modes m ON m.id = r.mode_id
            JOIN ideas i ON i.id = m.idea_id
            JOIN world w ON w.id = ?
            WHERE r.item_id = ANY(?)
              AND (w.suggest_tnt_dupers OR NOT i.dupes_tnt)
              AND (w.suggest_block_dupers OR NOT i.dupes_blocks)
              AND i.is_active = TRUE
              AND (i.visibility = ? OR i.created_by = ?
                   OR EXISTS (SELECT 1 FROM idea_shares s WHERE s.idea_id = i.id AND s.world_id = ?))
            GROUP BY m.idea_id, i.name, i.minecraft_version_range, r.item_id
            """.trimIndent()
        ),
        parameterSetter = { ps, input ->
            ps.setInt(1, input.worldId)
            ps.setArray(2, ps.connection.createArrayOf("text", input.itemIds.toTypedArray()))
            ps.setString(3, IdeaVisibility.PUBLIC.name)
            ps.setInt(4, input.viewerId)
            ps.setInt(5, input.worldId)
        },
        resultMapper = { rs ->
            buildList {
                while (rs.next()) {
                    val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                    add(Row(rs.getInt("idea_id"), rs.getString("idea_name"), rs.getString("minecraft_version_range"), rs.getString("item_id"), rate))
                }
            }
        }
    )

    override suspend fun process(input: IdeaProducerInput): Result<AppFailure, List<IdeaProducer>> {
        // ANY('{}') matches nothing, but a plan with no demand is the common empty-project case
        // and does not deserve a round trip.
        if (input.itemIds.isEmpty()) return Result.success(emptyList())

        return when (val r = query.process(input)) {
            is Result.Failure -> r
            is Result.Success -> Result.success(
                r.value
                    .groupBy { it.ideaId to it.ideaName }
                    .mapNotNull { (idea, rows) ->
                        val fit = fitIn(rows.first().versionRange, input.worldVersion)
                        if (fit == VersionFit.OUTSIDE) return@mapNotNull null
                        IdeaProducer(
                            ideaId = idea.first,
                            ideaName = idea.second,
                            rates = rows.associate { it.itemId to it.ratePerHour },
                            withChangesOn = input.worldVersion.takeIf { fit == VersionFit.WITH_CHANGES },
                        )
                    }
            )
        }
    }

    /** Versions their author has not chosen yet (MCO-640) claim no limit, so they fit any world. */
    private fun fitIn(versionsJson: String?, version: MinecraftVersion): VersionFit =
        if (versionsJson == null) VersionFit.AS_PUBLISHED
        else DesignVersionsJson.decodeOrNull(versionsJson)?.fit(version) ?: VersionFit.OUTSIDE

    private data class Row(
        val ideaId: Int,
        val ideaName: String,
        /** Raw JSON: decoded once per idea in [fitIn], not once per row. Null when not chosen. */
        val versionRange: String?,
        val itemId: String,
        val ratePerHour: Int?,
    )
}
