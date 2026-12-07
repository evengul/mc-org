package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.idea.schema.IdeaCategorySchemas

/**
 * Builds dynamic SQL WHERE clauses for idea filtering
 */
object IdeaSqlBuilder {

    /**
     * All valid filterable field keys derived from IdeaCategorySchemas.
     * Only these keys are permitted in JSONB path interpolation to prevent SQL injection.
     */
    private val ALLOWED_CATEGORY_FIELD_KEYS: Set<String> by lazy {
        IdeaCategorySchemas.getAllSchemas().values
            .flatMap { schema -> schema.fields.map { it.key } }
            .toSet()
    }

    /**
     * Builds WHERE clause and parameter list from filters
     */
    fun buildWhereClause(filters: IdeaSearchFilters): SqlWhereClause {
        val conditions = mutableListOf<String>()
        val parameters = mutableListOf<Any>()

        // Always filter ideas that are inactive (being edited)
        conditions.add("i.is_active = TRUE")

        // Visibility (MCO-291): the hub is public ideas plus the viewer's own private designs.
        // With no viewer we show only what is public — never fall open.
        if (filters.viewerId != null) {
            conditions.add("(i.visibility = ? OR i.created_by = ?)")
            parameters.add(IdeaVisibility.PUBLIC.name)
            parameters.add(filters.viewerId)
        } else {
            conditions.add("i.visibility = ?")
            parameters.add(IdeaVisibility.PUBLIC.name)
        }

        // Base filters
        filters.category?.let {
            conditions.add("i.category = ?")
            parameters.add(it.name)
        }

        if (filters.difficulties.isNotEmpty()) {
            conditions.add("i.difficulty = ANY(?)")
            parameters.add(filters.difficulties.map { it.name }.toTypedArray())
        }

        filters.minRating?.let {
            conditions.add("i.rating_average >= ?")
            parameters.add(it)
        }

        if (filters.unknownAuthorOnly) {
            conditions.add("i.author->>'type' = ?")
            parameters.add(Author.Unknown.serializer().descriptor.serialName)
        }

        // Full-text search on name and description
        filters.query?.let {
            conditions.add("to_tsvector('english', i.name || ' ' || i.description) @@ plainto_tsquery('english', ?)")
            parameters.add(it)
        }

        // Category-specific JSONB filters
        filters.categoryFilters.forEach { (key, value) ->
            val (condition, params) = buildJsonbCondition(key, value)
            if (condition.isNotEmpty()) {
                conditions.add(condition)
                parameters.addAll(params)
            }
        }

        return SqlWhereClause(
            whereClause = if (conditions.isEmpty()) "" else "WHERE ${conditions.joinToString(" AND ")}",
            parameters = parameters,
            page = filters.page,
            pageSize = filters.pageSize
        )
    }

    /**
     * Builds JSONB filter condition based on field type.
     * The key is validated against a compile-time allowlist of known filterable schema fields.
     */
    private fun buildJsonbCondition(key: String, value: FilterValue): Pair<String, List<Any>> {
        require(key in ALLOWED_CATEGORY_FIELD_KEYS) { "Invalid category field key: $key" }
        return when (value) {
            is FilterValue.TextValue -> {
                // Case-insensitive text search in JSONB field
                "i.category_data->'$key'->>'value' ILIKE ?" to listOf("%${value.value}%")
            }

            is FilterValue.NumberRange -> {
                val conditions = mutableListOf<String>()
                val params = mutableListOf<Any>()

                value.min?.let {
                    conditions.add("(i.category_data->'$key'->>'value')::numeric >= ?")
                    params.add(it)
                }
                value.max?.let {
                    conditions.add("(i.category_data->'$key'->>'value')::numeric <= ?")
                    params.add(it)
                }

                if (conditions.isEmpty()) {
                    "" to emptyList()
                } else {
                    "(${conditions.joinToString(" AND ")})" to params
                }
            }

            is FilterValue.BooleanValue -> {
                // JSONB boolean comparison (stored as JSON boolean)
                "(i.category_data->'$key'->>'value')::boolean = ?" to listOf(value.value)
            }

            is FilterValue.SelectValue -> {
                // Exact match for select field
                "i.category_data->'$key'->>'value' = ?" to listOf(value.value)
            }

            is FilterValue.MultiSelectValue -> {
                // Check if JSONB array contains any of the selected values
                // Use EXISTS with jsonb_array_elements_text to check for overlap
                val placeholders = value.values.joinToString(",") { "?" }
                "EXISTS (SELECT 1 FROM jsonb_array_elements_text(i.category_data->'$key'->'values') AS elem WHERE elem IN ($placeholders))" to value.values
            }
        }
    }
}

/**
 * Container for SQL WHERE clause, its parameters, and pagination info
 */
data class SqlWhereClause(
    val whereClause: String,
    val parameters: List<Any>,
    val page: Int = 1,
    val pageSize: Int = 20
)
