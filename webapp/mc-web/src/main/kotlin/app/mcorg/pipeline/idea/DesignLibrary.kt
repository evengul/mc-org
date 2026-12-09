package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.utils.label
import io.ktor.http.Parameters

/** The shelves of the designs page (MCO-643, MCO-774). */
enum class Shelf(val param: String) {
    /** Every design the viewer made, private or shared. */
    YOURS("yours"),

    /**
     * Someone else's private designs, shared with a world the viewer is in (MCO-774). Shown only
     * when it holds something: most players are in no world that shares one.
     */
    WORLDS("worlds"),

    /** Shared designs someone else made. A design of yours is on your shelf, not twice. */
    COMMUNITY("community");

    companion object {
        fun fromParam(value: String?): Shelf? = entries.firstOrNull { it.param == value }
    }
}

/**
 * The Designs page's Duping filter (MCO-484, D3), kept in the URL as `duping=`. The page belongs to
 * no world, so a world's "Designs Seam suggests" setting does not reach it; this does instead.
 */
enum class DupingFilter(val param: String, val label: String) {
    ANY("", "Any"),
    /** Leaves out designs that dupe blocks; TNT dupers stay. */
    NO_BLOCK_DUPING("no-block-duping", "No block duping"),
    /** Leaves out every duper. */
    NO_DUPING("none", "No duping");

    fun admits(design: DesignSummary): Boolean = when (this) {
        ANY -> true
        NO_BLOCK_DUPING -> !design.dupesBlocks
        NO_DUPING -> !design.dupesBlocks && !design.dupesTnt
    }

    companion object {
        fun fromParam(value: String?): DupingFilter = entries.firstOrNull { it.param.isNotEmpty() && it.param == value } ?: ANY
    }
}

/**
 * What the designs page was asked for. Everything here lives in the URL, so reload and back keep it.
 *
 * The filter sidebar's difficulty, rating, version and per-category filters are gone with the
 * sidebar (MCO-643, MCO-440): every design had 0 ratings, nothing read the difficulty, and search
 * by what a design makes answers the question the per-category fields were standing in for.
 */
data class DesignFilters(
    /** A name, an item a design makes, or the link it came from (MCO-455). */
    val query: String? = null,
    val category: IdeaCategory? = null,
    /** The shelf "Show all" opened. The other shelf still shows its first rows. */
    val expanded: Shelf? = null,
    /**
     * Only designs whose author is unknown (`?credit=unknown`, MCO-453), so the ones still waiting
     * for a credit can be found. It is reached by address; the page has no control for it.
     */
    val unknownAuthorOnly: Boolean = false,
    /**
     * Only designs shared with everyone that have no source yet (`?source=missing`, MCO-455), so the
     * ones that cannot be traced back to their post can be found and filled in. Reached by address,
     * like [unknownAuthorOnly].
     */
    val sourceMissingOnly: Boolean = false,
    val duping: DupingFilter = DupingFilter.ANY,
) {
    companion object {
        fun parse(parameters: Parameters): DesignFilters = DesignFilters(
            query = parameters["query"]?.trim()?.takeIf { it.isNotEmpty() },
            category = parameters["category"]?.takeIf { it.isNotBlank() }?.let { raw ->
                IdeaCategory.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            },
            expanded = Shelf.fromParam(parameters["shelf"]),
            unknownAuthorOnly = parameters["credit"] == "unknown",
            sourceMissingOnly = parameters["source"] == "missing",
            duping = DupingFilter.fromParam(parameters["duping"]),
        )
    }
}

data class CategoryCount(val category: IdeaCategory, val count: Int)

/** How many designs each Duping option keeps, out of the whole library, as the category counts are. */
data class DupingCount(val filter: DupingFilter, val count: Int)

/** A design found by a search, and the output it was found by, if it was found by one. */
data class DesignMatch(val design: DesignSummary, val madeItem: DesignOutput?)

/** What the page shows: two shelves, or, once something is searched, one ranked list. */
sealed interface DesignLibraryView {
    /** Every design in view before category and search, for the "All N" button. */
    val total: Int
    /** Only the categories that occur, most designs first. */
    val categories: List<CategoryCount>
    /** Every Duping option, in order. */
    val duping: List<DupingCount>

    data class Shelves(
        override val total: Int,
        override val categories: List<CategoryCount>,
        override val duping: List<DupingCount>,
        val yours: List<DesignSummary>,
        val worlds: List<DesignSummary>,
        val community: List<DesignSummary>,
    ) : DesignLibraryView

    data class Search(
        override val total: Int,
        override val categories: List<CategoryCount>,
        override val duping: List<DupingCount>,
        val matches: List<DesignMatch>,
        /** How many of [matches] make a matching item. */
        val makeCount: Int,
        /** The item they make, when every one of them makes the same one. */
        val itemName: String?,
    ) : DesignLibraryView
}

/** How many rows a shelf shows before "Show all N". */
const val SHELF_PREVIEW = 3

object DesignLibrary {

    fun view(library: List<DesignSummary>, filters: DesignFilters, viewerId: Int?): DesignLibraryView {
        val categories = library.groupingBy { it.category }.eachCount()
            .map { (category, count) -> CategoryCount(category, count) }
            .sortedWith(compareByDescending<CategoryCount> { it.count }.thenBy { it.category.label() })
        val duping = DupingFilter.entries.map { f -> DupingCount(f, library.count { f.admits(it) }) }
        val inCategory = library
            .filter { filters.category == null || it.category == filters.category }
            .filter { filters.duping.admits(it) }

        val query = filters.query
        if (query == null) {
            return DesignLibraryView.Shelves(
                total = library.size,
                categories = categories,
                duping = duping,
                yours = inCategory.filter { viewerId != null && it.createdBy == viewerId },
                // Not public and not the viewer's, yet in the library: the SQL let it in through a
                // world share, which is the only other way in.
                worlds = inCategory.filter {
                    viewerId != null && it.createdBy != viewerId && it.visibility != IdeaVisibility.PUBLIC
                },
                community = inCategory.filter { it.createdBy != viewerId && it.visibility == IdeaVisibility.PUBLIC },
            )
        }
        return search(inCategory, query, library.size, categories, duping)
    }

    /**
     * Name, output, source link and the people it credits all match, case-insensitively, anywhere in the text. Designs that make a
     * matching item come first, fastest first, so "Gravel" puts the farm that makes the most of it
     * on top; designs that only match by name follow in library order.
     */
    private fun search(
        designs: List<DesignSummary>,
        query: String,
        total: Int,
        categories: List<CategoryCount>,
        duping: List<DupingCount>,
    ): DesignLibraryView.Search {
        val needle = query.lowercase()
        val makers = mutableListOf<DesignMatch>()
        val named = mutableListOf<DesignMatch>()
        designs.forEach { design ->
            val made = design.outputs
                .filter { itemKind(it.name).first.lowercase().contains(needle) }
                .sortedWith(byRateThenName)
                .firstOrNull()
            when {
                made != null -> makers += DesignMatch(design, made)
                design.name.lowercase().contains(needle) -> named += DesignMatch(design, null)
                // A pasted link finds the design taken from that post (MCO-455).
                design.sourceUrl?.lowercase()?.contains(needle) == true -> named += DesignMatch(design, null)
                // A person finds what they made or had a hand in (MCO-837).
                design.peopleNamed().any { it.lowercase().contains(needle) } -> named += DesignMatch(design, null)
            }
        }
        makers.sortWith(compareBy(byRateThenName) { it.madeItem!! })
        val itemNames = makers.map { itemKind(it.madeItem!!.name).first }.distinct()
        return DesignLibraryView.Search(
            total = total,
            categories = categories,
            duping = duping,
            matches = makers + named,
            makeCount = makers.size,
            itemName = itemNames.singleOrNull(),
        )
    }

    /** The designer's names, then everyone the credits name. */
    private fun DesignSummary.peopleNamed(): List<String> = when (val a = author) {
        is Author.SingleAuthor -> listOf(a.name)
        is Author.Team -> a.members.map { it.name }
        is Author.TeamAuthor -> listOf(a.name)
        Author.Unknown, null -> emptyList()
    } + creditNames

    private val byRateThenName: Comparator<DesignOutput> =
        compareByDescending<DesignOutput> { it.ratePerHour ?: -1 }.thenBy { it.name }
}

/**
 * What a design's row says it makes. Null when it makes nothing on record, and then the row says
 * nothing about it: "If it doesn't produce, then it doesn't" (owner, MCO-613).
 */
sealed interface MakesLine {
    /** One way of running it: its top outputs, then "and N more". */
    data class Items(val shown: List<DesignOutput>, val more: Int) : MakesLine

    /**
     * Several modes that make different things at different rates: "logs, 37,600–71,700 / hour,
     * in 7 modes". [item] is set when every mode's main output is the same item, and then it is
     * drawn instead of [noun].
     */
    data class Modes(
        val noun: String,
        val item: DesignOutput?,
        val minRate: Int?,
        val maxRate: Int?,
        val modeCount: Int,
    ) : MakesLine
}

/** How many outputs the Items line names before "and N more". */
const val MAKES_SHOWN = 2

fun DesignSummary.makesLine(): MakesLine? {
    if (outputs.isEmpty()) return null
    val byRate = compareByDescending<DesignOutput> { it.ratePerHour ?: -1 }.thenBy { it.name }
    val modes = outputs.groupBy { it.modeId }

    if (modes.size <= 1) {
        // Per item, its best rate: a design whose one mode lists an item once makes this a no-op.
        val items = outputs.groupBy { it.itemId }.values.map { it.sortedWith(byRate).first() }.sortedWith(byRate)
        return MakesLine.Items(shown = items.take(MAKES_SHOWN), more = (items.size - MAKES_SHOWN).coerceAtLeast(0))
    }

    val mains = modes.values.map { it.sortedWith(byRate).first() }
    val rates = mains.mapNotNull { it.ratePerHour }
    val sameItem = mains.map { it.itemId }.distinct().size == 1
    return MakesLine.Modes(
        noun = collectiveNoun(mains.map { itemKind(it.name).first }),
        item = if (sameItem) mains.sortedWith(byRate).first() else null,
        minRate = rates.minOrNull(),
        maxRate = rates.maxOrNull(),
        modeCount = modes.size,
    )
}

/**
 * The word several items share, as a plural: Oak Log, Birch Log and Cherry Log are "logs". Items
 * with nothing in common are "items" — honest, if plain, and never a guess at a category.
 */
internal fun collectiveNoun(names: List<String>): String {
    val last = names.map { it.trim().substringAfterLast(' ').lowercase() }.distinct()
    val word = last.singleOrNull()?.takeIf { it.isNotEmpty() } ?: return "items"
    return if (word.endsWith("s")) word else "${word}s"
}
