package app.mcorg.pipeline.idea.form

import app.mcorg.domain.idea.firstItemUsedFasterThanMade
import app.mcorg.domain.idea.forItemLookup
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.CreateIdeaInput
import app.mcorg.pipeline.idea.commonsteps.IdeaProductionModeInput
import kotlinx.serialization.Serializable

/** One mode as the form holds it — named, with its item -> rate map. */
@Serializable
data class DesignFormProductionMode(
    val name: String = "",
    val rates: Map<String, Int?> = emptyMap(),
    /** Whether this is a way of *running* the design or a way of *building* it (MCO-463). */
    val kind: IdeaModeKind = IdeaModeKind.Default,
    /**
     * This variant's own material list, from its own `.litematic` upload(s). Build-time only; a
     * runtime mode does not change what the build cost.
     */
    val requirements: Map<String, Int> = emptyMap(),
    /** What this way of running it eats per hour (MCO-452); null where it is not measured. */
    val uses: Map<String, Int?> = emptyMap(),
)

/**
 * Everything the design form shows and posts, in one value: what a blank "New design" starts from,
 * what an existing design is read back into for editing, and what a submitted form is parsed into.
 *
 * Every field is nullable because the form may leave any of them unanswered; which of them a save
 * needs is [ValidateDesignFormStep]'s question, and which of them sharing needs is [sharingNeeds]'.
 *
 * Serializable because it is built as JSON from the form's field groups (see `parseDesignForm`) and
 * from the database (see [GetDesignFormDataStep]), the shape the drafts it replaces were stored in.
 */
@Serializable
data class DesignFormData(
    val name: String? = null,
    val description: String? = null,
    val difficulty: IdeaDifficulty? = null,
    val category: IdeaCategory? = null,
    val author: Author? = null,
    val versions: DesignVersions? = null,
    val itemRequirements: Map<String, Int>? = null,
    /** What the design produces, by mode (MCO-412). Absent for anything that produces nothing. */
    val productionModes: List<DesignFormProductionMode>? = null,
    val categoryData: Map<String, CategoryValue>? = null,
    /** What it copies (MCO-484). Unticked is "it doesn't", so these are never unanswered. */
    val dupesTnt: Boolean = false,
    val dupesBlocks: Boolean = false,
) {
    /** One range spanning [versions], which item search and the category fields are scoped to. */
    val versionRange: MinecraftVersionRange?
        get() = versions?.widest()?.forItemLookup()

    /**
     * Whether building this takes anything: a base material list, or a build-time variant with its
     * own (MCO-463), which replaces the base list.
     */
    val hasMaterials: Boolean
        get() = !itemRequirements.isNullOrEmpty() ||
            productionModes.orEmpty().any { it.kind == IdeaModeKind.BUILD_TIME && it.requirements.isNotEmpty() }

    /**
     * The item some mode uses faster than it makes, which sharing refuses (MCO-452), or null.
     */
    val itemUsedFasterThanMade: String?
        get() = firstItemUsedFasterThanMade(productionModes.orEmpty().map { it.rates to it.uses })

    /**
     * The write model. Only call after [ValidateDesignFormStep] has passed: a name and a category
     * are the two things a save needs, and they are the only two this asserts.
     */
    fun toCreateInput(): CreateIdeaInput = CreateIdeaInput(
        name = requireNotNull(name) { "a design is saved with a name" },
        description = description.orEmpty(),
        category = requireNotNull(category) { "a design is saved with a category" },
        difficulty = difficulty,
        labels = emptyList(),
        author = author,
        subAuthors = emptyList(),
        versions = versions,
        testData = null,
        itemRequirements = itemRequirements.orEmpty(),
        productionModes = productionModes.orEmpty().map {
            IdeaProductionModeInput(
                name = it.name,
                rates = it.rates,
                kind = it.kind,
                requirements = it.requirements,
                uses = it.uses,
            )
        },
        categoryData = categoryData.orEmpty(),
        dupesTnt = dupesTnt,
        dupesBlocks = dupesBlocks,
    )
}
