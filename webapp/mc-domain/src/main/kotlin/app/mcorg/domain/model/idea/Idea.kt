package app.mcorg.domain.model.idea

import app.mcorg.domain.model.idea.schema.CategoryValue
import java.time.ZonedDateTime

data class Idea(
    val id: Int,
    val name: String,
    val description: String,
    val category: IdeaCategory,
    /** Null until its author answers "Who made it" — a private design may not have yet (MCO-640). */
    val author: Author?,
    /** Who did which part, beside the designer [author] (MCO-837). In the order they were given. */
    val credits: List<DesignCredit> = emptyList(),
    val labels: List<String>,
    val favouritesCount: Int,
    val rating: RatingSummary,
    /** Optional, also for sharing (MCO-447). */
    val difficulty: IdeaDifficulty?,
    /** Null until its author chooses; "all versions" is a choice, not a default (MCO-640). */
    val worksIn: DesignVersions?,
    val testData: List<PerformanceTestData>,
    val categoryData: Map<String, CategoryValue>,
    val createdBy: Int,
    val createdAt: ZonedDateTime,
    /** How widely this idea is visible. Private by default — see [IdeaVisibility] (MCO-291). */
    val visibility: IdeaVisibility = IdeaVisibility.PRIVATE,
    /** It copies TNT: flying machines, world eaters, tunnel bores (MCO-484). False is "it doesn't". */
    val dupesTnt: Boolean = false,
    /** It copies other blocks: sand, gravel, rails, carpets (MCO-484). */
    val dupesBlocks: Boolean = false,
)
