package app.mcorg.pipeline.idea.form

import app.mcorg.domain.idea.firstItemUsedFasterThanMade
import app.mcorg.domain.idea.forItemLookup
import app.mcorg.domain.idea.isUnnamedWayName
import app.mcorg.domain.idea.unnamedWayName
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.IdeaProductionMode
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
    /**
     * The index the way's fields were posted under (`productionMode[i]`), when it came from the
     * form. A dropped file names its way by it (`designFileVariant`), so the index has to be kept
     * to find the way again once the list is in order.
     */
    val formIndex: String? = null,
)

/**
 * What each way is saved as, in order: its name, or once there is more than one way, "Way 2" for
 * one left unnamed, by where it stands (MCO-804, board WA4). A name typed as "Way 2" keeps it, and
 * the unnamed way takes the next one free. A lone unnamed way stays blank: it is saved as Default,
 * because an author who was never asked about ways has not chosen one.
 */
fun List<DesignFormProductionMode>.savedWayNames(): List<String> {
    val names = map { it.name.trim() }
    if (size <= 1) return names
    val used = names.filter { it.isNotEmpty() }.toMutableSet()
    return names.mapIndexed { position, name ->
        name.ifEmpty {
            val preferred = unnamedWayName(position + 1)
            val pick = if (preferred !in used) preferred
                else generateSequence(1) { it + 1 }.map(::unnamedWayName).first { it !in used }
            used += pick
            pick
        }
    }
}

/**
 * A stored design's ways as the form shows them: a name that is only a stand-in reads as unnamed,
 * so the form says "Way 2, not named yet" rather than presenting it as chosen, and saving it
 * unchanged gives it the same name back. The stand-ins are [unnamedWayName]'s, once there is more
 * than one way, and [IdeaProductionMode.DEFAULT_MODE_NAME] for a lone way, which nobody was asked
 * to name: it becomes "Way 1" when a second way comes (board WA4), not "Default".
 */
fun List<DesignFormProductionMode>.withStandInNamesBlank(): List<DesignFormProductionMode> = when {
    isEmpty() -> this
    size == 1 -> map { if (it.name.trim() == IdeaProductionMode.DEFAULT_MODE_NAME) it.copy(name = "") else it }
    else -> map { if (isUnnamedWayName(it.name)) it.copy(name = "") else it }
}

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
    /** Who did which part, beside [author] (MCO-837). Null when there are none. */
    val credits: List<DesignCredit>? = null,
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

    /** The names the unnamed ways will be saved as, "Way 1" and "Way 2". Empty with one way (MCO-804). */
    val unnamedWays: List<String>
        get() {
            val modes = productionModes.orEmpty()
            if (modes.size < 2) return emptyList()
            val saved = modes.savedWayNames()
            return modes.indices.filter { modes[it].name.isBlank() }.map { saved[it] }
        }

    /** The name the way posted as `productionMode[formIndex]` is saved under, or null. */
    fun savedWayNameOf(formIndex: String): String? {
        val modes = productionModes.orEmpty()
        val at = modes.indexOfFirst { it.formIndex == formIndex }
        if (at < 0) return null
        return modes.savedWayNames()[at].takeIf { it.isNotEmpty() }
    }

    /**
     * Whether Materials holds one row per way to build it (board WA3) rather than one list: once it
     * is built two ways, or a way to build it has a list of its own, which has nowhere else to show.
     */
    val materialsByWay: Boolean
        get() {
            val build = productionModes.orEmpty().filter { it.kind == IdeaModeKind.BUILD_TIME }
            return build.size >= 2 || build.any { it.requirements.isNotEmpty() }
        }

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
        // A row with no role is refused before a save; it is in the form only to be drawn again.
        credits = credits.orEmpty().filter { it.role.isNotBlank() },
        versions = versions,
        testData = null,
        itemRequirements = itemRequirements.orEmpty(),
        productionModes = productionModes.orEmpty().zip(productionModes.orEmpty().savedWayNames()) { it, name ->
            IdeaProductionModeInput(
                name = name,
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

/**
 * The form once "It can be built another way" is pressed, and the position of the way that took the
 * list already in Materials, if one did (MCO-804, board WA4).
 */
data class AnotherWayToBuildIt(val data: DesignFormData, val baseListOwner: Int?)

/**
 * This design with one more way to build it, added last (board WA4).
 *
 * The way that was there becomes a way to build it when it is the only one, or when Materials holds
 * a list: "it can be built another way" says the first is a way to build it too. The list already in
 * Materials then becomes that way's, the handover the save makes ([giveBaseListToFirstWay][
 * app.mcorg.pipeline.idea.commonsteps.giveBaseListToFirstWay]) made in the form, so the author sees
 * both lists where they will be. Several ways to run it and no list stay as they are, and the new
 * way joins them.
 */
fun DesignFormData.withAnotherWayToBuildIt(): AnotherWayToBuildIt {
    val modes = productionModes.orEmpty()
    val first = when {
        modes.any { it.kind == IdeaModeKind.BUILD_TIME } -> modes
        modes.size <= 1 || !itemRequirements.isNullOrEmpty() -> {
            val ways = modes.ifEmpty { listOf(DesignFormProductionMode()) }
            listOf(ways.first().copy(kind = IdeaModeKind.BUILD_TIME)) + ways.drop(1)
        }
        else -> modes
    }
    val handed = copy(productionModes = first).withBaseListOnAWay()
    return AnotherWayToBuildIt(
        handed.data.copy(productionModes = handed.data.productionModes.orEmpty() + DesignFormProductionMode(kind = IdeaModeKind.BUILD_TIME)),
        handed.baseListOwner,
    )
}

/**
 * The list in Materials given to a way, by the rule the save follows ([giveBaseListToFirstWay][
 * app.mcorg.pipeline.idea.commonsteps.giveBaseListToFirstWay], MCO-802): the first way takes it,
 * and becomes a way to build it, when it has no list of its own; otherwise it is a new way in front.
 * Rows per way (board WA3) have no place for a list that is no way's, so the form calls this
 * whenever it shows them, and shows what the save would store. Unchanged while Materials is empty
 * or no way is a way to build it.
 */
fun DesignFormData.withBaseListOnAWay(): AnotherWayToBuildIt {
    val base = itemRequirements.orEmpty()
    val modes = productionModes.orEmpty()
    if (base.isEmpty() || modes.none { it.kind == IdeaModeKind.BUILD_TIME }) return AnotherWayToBuildIt(this, null)
    val first = modes.first()
    val ways = if (first.requirements.isEmpty()) listOf(first.copy(kind = IdeaModeKind.BUILD_TIME, requirements = base)) + modes.drop(1)
        else listOf(DesignFormProductionMode(kind = IdeaModeKind.BUILD_TIME, requirements = base)) + modes
    return AnotherWayToBuildIt(copy(itemRequirements = null, productionModes = ways), 0)
}
