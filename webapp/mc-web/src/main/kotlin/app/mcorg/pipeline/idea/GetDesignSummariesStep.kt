package app.mcorg.pipeline.idea

import app.mcorg.item.Experience
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.serialization.json.Json
import java.time.ZoneId
import java.time.ZonedDateTime
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.images.GetDesignsImagesStep

/**
 * A design as a row on the designs page says it (MCO-643): who made it, what it makes and how big
 * it is. Not an [app.mcorg.domain.model.idea.Idea]: the row needs the outputs and the material
 * totals, and none of the description, ratings or category data.
 */
data class DesignSummary(
    val id: Int,
    val name: String,
    val category: IdeaCategory,
    /** Null until someone answers "Who made it" (MCO-640); [Author.Unknown] is an answer. */
    val author: Author?,
    /** Null until the design says which versions it works in (MCO-640). */
    val versions: DesignVersions?,
    val visibility: IdeaVisibility,
    /**
     * The worlds it is shared with that the viewer may name (MCO-774): every one for its creator,
     * otherwise those the viewer is a member of. Empty signed out. Labels only — whether the viewer
     * may see the design at all is the SQL's `idea_shared_with`, not this list.
     */
    val sharedWith: List<String>,
    val createdBy: Int,
    val createdAt: ZonedDateTime,
    /** Every mode the design declares, including ones that make nothing on record. */
    val modeCount: Int,
    val outputs: List<DesignOutput>,
    /** The base material list's rows. A design with only build-time variants has no base list, and 0. */
    val materialCount: Int,
    val itemCount: Long,
    /** The first image (MCO-645), or null for a design with none. Its card size is what a row shows. */
    val headpiece: DesignImage? = null,
    /** The post it came from (MCO-455). Searched, so a pasted link finds the design taken from it. */
    val sourceUrl: String? = null,
    /** What it copies (MCO-484): the Designs page's Duping filter, and "dupes blocks" on the card. */
    val dupesTnt: Boolean = false,
    val dupesBlocks: Boolean = false,
    /** Private again because a reviewer sent it back, and not submitted since (MCO-311, R4). */
    val sentBack: Boolean = false,
    /** Everyone its credits name (MCO-837), for search only: a card shows the designer alone. */
    val creditNames: List<String> = emptyList(),
)

/** One item one mode makes. [name] is the catalog's, suffix and all; [ratePerHour] is null when unmeasured. */
data class DesignOutput(
    val modeId: Int,
    val itemId: String,
    val name: String,
    val ratePerHour: Int?,
)

/** Who is looking, and whether only designs with an unknown author are wanted (`?credit=unknown`, MCO-453). */
data class DesignLibraryInput(
    /** Null shows only what is shared, so a caller that forgets the viewer fails closed. */
    val viewerId: Int?,
    val unknownAuthorOnly: Boolean = false,
    /** Only designs shared with everyone that have no source yet (`?source=missing`, MCO-455). */
    val sourceMissingOnly: Boolean = false,
)

/**
 * Every design [DesignLibraryInput.viewerId] may see, newest first: the shared ones, their own
 * private ones (MCO-291, the same rule as `GetIdeaProducersStep`) and private ones shared with a
 * world they are in (MCO-774), never one being edited.
 *
 * The whole visible library, not a page of it. The shelves, the category counts and search by
 * output all read the same set, and splitting them into SQL each would be three queries that have
 * to agree on visibility. This is the place to page when the community shelf grows past what one
 * read should carry.
 */
object GetDesignSummariesStep : Step<DesignLibraryInput, AppFailure.DatabaseError, List<DesignSummary>> {

    private val designs = DatabaseSteps.query<DesignLibraryInput, List<DesignSummary>>(
        sql = SafeSQL.select(
            """
            SELECT i.id, i.name, i.category, i.author, i.minecraft_version_range, i.visibility,
                   i.dupes_tnt, i.dupes_blocks,
                   i.created_by, i.created_at, i.source_url,
                   array_to_json(i.sub_authors)::text AS credits,
                   ARRAY(
                       SELECT w.name
                       FROM idea_shares s
                       JOIN world w ON w.id = s.world_id
                       WHERE s.idea_id = i.id
                         AND (i.created_by = ? OR EXISTS (
                             SELECT 1 FROM world_members m
                             WHERE m.world_id = s.world_id AND m.user_id = ? AND m.world_role <= 100
                         ))
                       ORDER BY w.name
                   ) AS shared_with,
                   (SELECT COUNT(*) FROM idea_production_modes m WHERE m.idea_id = i.id) AS mode_count,
                   req.material_count, req.item_count,
                   i.visibility = 'PRIVATE' AND (
                       SELECT d.decision FROM idea_reviews d
                       WHERE d.idea_id = i.id AND d.decided_at IS NOT NULL
                       ORDER BY d.decided_at DESC, d.id DESC LIMIT 1
                   ) IS NOT DISTINCT FROM 'SENT_BACK' AS sent_back
            FROM ideas i
            -- The base list only: build-time variants own whole lists of their own (V2_61_0), and
            -- summing them would describe none of the variants.
            LEFT JOIN LATERAL (
                SELECT COUNT(*) AS material_count, COALESCE(SUM(r.quantity), 0) AS item_count
                FROM idea_item_requirements r
                WHERE r.idea_id = i.id AND r.mode_id IS NULL
            ) req ON TRUE
            WHERE i.is_active = TRUE
              AND (i.visibility = ? OR i.created_by = ? OR idea_shared_with(i.id, ?))
              AND (? = FALSE OR i.author ->> 'type' = ?)
              AND (? = FALSE OR (i.visibility = ? AND i.source_url IS NULL))
            ORDER BY i.created_at DESC, i.id DESC
            """.trimIndent()
        ),
        parameterSetter = { ps, input ->
            // -1 matches no user and is a member of no world: with no viewer, only what is shared
            // with everyone.
            val viewer = input.viewerId ?: -1
            ps.setInt(1, viewer)
            ps.setInt(2, viewer)
            ps.setString(3, IdeaVisibility.PUBLIC.name)
            ps.setInt(4, viewer)
            ps.setInt(5, viewer)
            ps.setBoolean(6, input.unknownAuthorOnly)
            ps.setString(7, Author.Unknown.serializer().descriptor.serialName)
            ps.setBoolean(8, input.sourceMissingOnly)
            ps.setString(9, IdeaVisibility.PUBLIC.name)
        },
        resultMapper = { rs ->
            buildList {
                while (rs.next()) {
                    add(
                        DesignSummary(
                            id = rs.getInt("id"),
                            name = rs.getString("name"),
                            category = IdeaCategory.valueOf(rs.getString("category")),
                            author = rs.getString("author")?.let { json.decodeFromString(Author.serializer(), it) },
                            versions = DesignVersionsJson.decodeOrNull(rs.getString("minecraft_version_range")),
                            visibility = IdeaVisibility.entries.firstOrNull { it.name == rs.getString("visibility") }
                                ?: IdeaVisibility.PRIVATE,
                            sharedWith = (rs.getArray("shared_with").array as Array<*>).map { it as String },
                            createdBy = rs.getInt("created_by"),
                            createdAt = rs.getTimestamp("created_at").toInstant().atZone(ZoneId.systemDefault()),
                            modeCount = rs.getInt("mode_count"),
                            outputs = emptyList(),
                            materialCount = rs.getInt("material_count"),
                            itemCount = rs.getLong("item_count"),
                            sourceUrl = rs.getString("source_url"),
                            creditNames = DesignCreditsJson.decode(rs.getString("credits")).flatMap { it.names },
                            dupesTnt = rs.getBoolean("dupes_tnt"),
                            dupesBlocks = rs.getBoolean("dupes_blocks"),
                            sentBack = rs.getBoolean("sent_back"),
                        )
                    )
                }
            }
        },
    )

    /**
     * Names are per version and any version's will do for display, so the highest one is taken,
     * as the design page's material list does.
     */
    private val outputs = DatabaseSteps.query<List<Int>, Map<Int, List<DesignOutput>>>(
        sql = SafeSQL.select(
            """
            SELECT m.idea_id, m.id AS mode_id, r.item_id, r.rate_per_hour,
                   (
                       SELECT mi.item_name
                       FROM minecraft_items mi
                       WHERE mi.item_id = r.item_id
                       ORDER BY mi.version DESC
                       LIMIT 1
                   ) AS item_name
            FROM idea_production_rates r
            JOIN idea_production_modes m ON m.id = r.mode_id
            WHERE m.idea_id = ANY(?)
            ORDER BY m.idea_id, m.position, m.id, r.item_id
            """.trimIndent()
        ),
        parameterSetter = { ps, ids ->
            ps.setArray(1, ps.connection.createArrayOf("integer", ids.toTypedArray()))
        },
        resultMapper = { rs ->
            val byIdea = mutableMapOf<Int, MutableList<DesignOutput>>()
            while (rs.next()) {
                val itemId = rs.getString("item_id")
                val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                byIdea.getOrPut(rs.getInt("idea_id")) { mutableListOf() }.add(
                    DesignOutput(
                        modeId = rs.getInt("mode_id"),
                        itemId = itemId,
                        name = rs.getString("item_name") ?: tidyItemId(itemId),
                        ratePerHour = rate,
                    )
                )
            }
            byIdea
        },
    )

    override suspend fun process(input: DesignLibraryInput): Result<AppFailure.DatabaseError, List<DesignSummary>> {
        val found = when (val r = designs.process(input)) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        if (found.isEmpty()) return Result.success(found)
        // Display only: a failed image read draws the rows without images rather than failing the page.
        val images = GetDesignsImagesStep.process(found.map { it.id }).getOrNull().orEmpty()
        return outputs.process(found.map { it.id }).map { byIdea ->
            found.map { it.copy(outputs = byIdea[it.id].orEmpty(), headpiece = images[it.id]?.firstOrNull()) }
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
}

/** "minecraft:slime_ball" as "Slime ball", for an id no ingested version names. */
internal fun tidyItemId(itemId: String): String =
    if (Experience.isExperience(itemId)) Experience.NAME
    else itemId.substringAfter(':').replace('_', ' ').replaceFirstChar { it.uppercase() }
