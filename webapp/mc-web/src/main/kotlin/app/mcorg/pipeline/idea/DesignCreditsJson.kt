package app.mcorg.pipeline.idea

import app.mcorg.domain.model.idea.DesignCredit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * How a design's credits travel to and from `ideas.sub_authors` (MCO-837), a `jsonb[]` with one
 * [DesignCredit] per element, in order.
 *
 * Written as one JSON array bound to `ARRAY(SELECT jsonb_array_elements(?::jsonb))`, and read as
 * `array_to_json(i.sub_authors)::text`, so neither side has to quote a Postgres array literal.
 */
object DesignCreditsJson {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(DesignCredit.serializer())

    fun encode(credits: List<DesignCredit>): String = json.encodeToString(serializer, credits)

    /** Null (an empty or NULL column) is no credits. */
    fun decode(text: String?): List<DesignCredit> =
        if (text.isNullOrBlank()) emptyList() else json.decodeFromString(serializer, text)
}
