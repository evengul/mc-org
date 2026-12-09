package app.mcorg.pipeline.idea.extractors

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.idea.RatingSummary
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.pipeline.idea.DesignCreditsJson
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.sql.ResultSet
import java.time.ZoneId

fun ResultSet.toIdea(): Idea {
    return Idea(
        id = getInt("id"),
        name = getString("name"),
        description = getString("description"),
        category = IdeaCategory.valueOf(getString("category")),
        author = getString("author")?.let { Json.decodeFromString(Author.serializer(), it) },
        credits = DesignCreditsJson.decode(getString("credits")),
        labels = emptyList(),
        favouritesCount = getInt("favourites_count"),
        rating = RatingSummary(
            average = getDouble("rating_average"),
            total = getInt("rating_count")
        ),
        difficulty = getString("difficulty")?.let { IdeaDifficulty.valueOf(it) },
        worksIn = getString("minecraft_version_range")?.let { DesignVersionsJson.decode(it) },
        testData = emptyList(),
        categoryData = Json.decodeFromString(MapSerializer(String.serializer(), CategoryValue.serializer()), getString("category_data")),
        createdBy = getInt("created_by"),
        createdAt = getTimestamp("created_at").toInstant().atZone(ZoneId.systemDefault()),
        visibility = IdeaVisibility.valueOf(getString("visibility")),
        dupesTnt = getBoolean("dupes_tnt"),
        dupesBlocks = getBoolean("dupes_blocks"),
    )
}
