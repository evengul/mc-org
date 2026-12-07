package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import io.ktor.http.Parameters
import io.ktor.http.parametersOf
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdeaFilterParserTest {

    @Test
    fun `parse empty parameters returns empty filters`() {
        val params = Parameters.Empty
        val filters = IdeaFilterParser.parse(params)

        assertNull(filters.query)
        assertNull(filters.category)
        assertTrue(filters.difficulties.isEmpty())
        assertNull(filters.minRating)
        assertNull(filters.minecraftVersion)
        assertTrue(filters.categoryFilters.isEmpty())
    }

    @Test
    fun `parse query parameter`() {
        val params = parametersOf("query" to listOf("iron farm"))
        val filters = IdeaFilterParser.parse(params)

        assertEquals("iron farm", filters.query)
    }

    @Test
    fun `parse category parameter`() {
        val params = parametersOf("category" to listOf("FARM"))
        val filters = IdeaFilterParser.parse(params)

        assertEquals(IdeaCategory.FARM, filters.category)
    }

    @Test
    fun `parse multiple difficulty filters`() {
        val params = parametersOf(
            "difficulty[]" to listOf("END_GAME", "TECHNICAL_UNDERSTANDING_REQUIRED")
        )
        val filters = IdeaFilterParser.parse(params)

        assertEquals(2, filters.difficulties.size)
        assertTrue(filters.difficulties.contains(IdeaDifficulty.END_GAME))
        assertTrue(filters.difficulties.contains(IdeaDifficulty.TECHNICAL_UNDERSTANDING_REQUIRED))
    }

    @Test
    fun `parse minimum rating`() {
        val params = parametersOf("minRating" to listOf("4.5"))
        val filters = IdeaFilterParser.parse(params)

        assertEquals(4.5, filters.minRating)
    }

    @Test
    fun `parse minecraft version`() {
        val params = parametersOf("minecraftVersion" to listOf("1.20.1"))
        val filters = IdeaFilterParser.parse(params)

        assertEquals("1.20.1", filters.minecraftVersion)
    }

    /**
     * MCO-440 demoted size and the three toggles. A bookmarked URL that still carries their
     * filters is ignored, not an error — and the toggles must not reach the JSONB query, where
     * they matched ideas nobody had filled in rather than ideas whose author said yes.
     */
    @Test
    fun `ignore the demoted tileable, directional and afkable filters`() {
        IdeaCategory.entries.forEach { category ->
            val params = parametersOf(
                "category" to listOf(category.name),
                "categoryFilters[afkable]" to listOf("true"),
                "categoryFilters[tileable]" to listOf("true"),
                "categoryFilters[directional]" to listOf("true"),
                "categoryFilters[size_min]" to listOf("1"),
            )
            val filters = IdeaFilterParser.parse(params)

            assertTrue(filters.categoryFilters.isEmpty(), "$category kept ${filters.categoryFilters}")
        }
    }

    @Test
    fun `parse select category filter`() {
        val params = parametersOf(
            "category" to listOf("STORAGE"),
            "categoryFilters[storageType]" to listOf("chest_hall")
        )
        val filters = IdeaFilterParser.parse(params)

        assertEquals(1, filters.categoryFilters.size)
        val storageTypeFilter = filters.categoryFilters["storageType"]
        assertTrue(storageTypeFilter is FilterValue.SelectValue)
        assertEquals("chest_hall", storageTypeFilter.value)
    }

    @Test
    fun `parse multi-select category filter`() {
        val params = parametersOf(
            "category" to listOf("BUILD"),
            "categoryFilters[materials][]" to listOf("Stone", "Wood", "Glass")
        )
        val filters = IdeaFilterParser.parse(params)

        assertEquals(1, filters.categoryFilters.size)
        val materialsFilter = filters.categoryFilters["materials"]
        assertTrue(materialsFilter is FilterValue.MultiSelectValue)
        val values = materialsFilter.values
        assertEquals(3, values.size)
        assertTrue(values.contains("Stone"))
        assertTrue(values.contains("Wood"))
        assertTrue(values.contains("Glass"))
    }

    /**
     * The slim schema (MCO-204) retired the speculative typed fields, so filters naming them
     * must be dropped rather than passed through to the JSONB query.
     */
    @Test
    fun `ignore filters for fields the schema no longer defines`() {
        val params = parametersOf(
            "category" to listOf("FARM"),
            "categoryFilters[yLevel_min]" to listOf("-15"),
            "categoryFilters[yLevel_max]" to listOf("120"),
            "categoryFilters[playersRequired]" to listOf("1"),
            "categoryFilters[biomes][]" to listOf("Plains")
        )
        val filters = IdeaFilterParser.parse(params)

        assertTrue(filters.categoryFilters.isEmpty())
    }

    @Test
    fun `parse combined filters`() {
        val params = parametersOf(
            "query" to listOf("iron"),
            "category" to listOf("BUILD"),
            "difficulty[]" to listOf("START_OF_GAME", "END_GAME"),
            "minRating" to listOf("4.0"),
            "categoryFilters[buildStyle]" to listOf("modern"),
            "categoryFilters[materials][]" to listOf("Stone")
        )
        val filters = IdeaFilterParser.parse(params)

        assertEquals("iron", filters.query)
        assertEquals(IdeaCategory.BUILD, filters.category)
        assertEquals(2, filters.difficulties.size)
        assertEquals(4.0, filters.minRating)
        assertEquals(2, filters.categoryFilters.size)
    }

    @Test
    fun `ignore invalid category`() {
        val params = parametersOf("category" to listOf("INVALID_CATEGORY"))
        val filters = IdeaFilterParser.parse(params)

        assertNull(filters.category)
    }

    @Test
    fun `ignore invalid difficulty`() {
        val params = parametersOf("difficulty[]" to listOf("END_GAME", "INVALID_DIFFICULTY"))
        val filters = IdeaFilterParser.parse(params)

        assertEquals(1, filters.difficulties.size)
        assertEquals(IdeaDifficulty.END_GAME, filters.difficulties.first())
    }

    @Test
    fun `ignore invalid rating value`() {
        val params = parametersOf("minRating" to listOf("not_a_number"))
        val filters = IdeaFilterParser.parse(params)

        assertNull(filters.minRating)
    }

    @Test
    fun `coerce rating to valid range`() {
        val paramsLow = parametersOf("minRating" to listOf("-1.0"))
        val filtersLow = IdeaFilterParser.parse(paramsLow)
        assertEquals(0.0, filtersLow.minRating)

        val paramsHigh = parametersOf("minRating" to listOf("10.0"))
        val filtersHigh = IdeaFilterParser.parse(paramsHigh)
        assertEquals(5.0, filtersHigh.minRating)
    }

    @Test
    fun `ignore category filters when no category selected`() {
        val params = parametersOf(
            "categoryFilters[storageType]" to listOf("chest_hall")
        )
        val filters = IdeaFilterParser.parse(params)

        assertTrue(filters.categoryFilters.isEmpty())
    }

    @Test
    fun `carries the viewer through so the hub can include their own private designs`() {
        val filters = IdeaFilterParser.parse(parametersOf(), viewerId = 42)

        assertEquals(42, filters.viewerId)
    }

    @Test
    fun `viewer is never taken from the query string`() {
        // A client that asks to be someone else must not be believed.
        val filters = IdeaFilterParser.parse(parametersOf("viewerId" to listOf("99")))

        assertNull(filters.viewerId)
    }
}

