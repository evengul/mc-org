package app.mcorg.pipeline.idea.schematics

import io.ktor.http.parametersOf
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ParseDesignFormFilesTest {

    private val base = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val kept = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val removed = UUID.fromString("00000000-0000-0000-0000-000000000003")

    @Test
    fun `a file whose way was not posted goes with the way (MCO-805)`() {
        val files = parseDesignFormFilesOfPostedWays(
            parametersOf(
                DESIGN_FILE_PARAM to listOf(base.toString(), kept.toString(), removed.toString()),
                "productionMode[0][kind]" to listOf("BUILD_TIME"),
                "productionMode[0][name]" to listOf("1 module"),
                designFileVariantParam(kept) to listOf("0"),
                // Way 1 was removed: its inputs are disabled, so only the file's own fields arrive.
                designFileVariantParam(removed) to listOf("1"),
            )
        )

        assertEquals(listOf(base, kept), files.map { it.fileId })
        assertNull(files[0].variant)
        assertEquals("1 module", files[1].variant)
    }

    @Test
    fun `a post with no ways, as a materials summary is, keeps every file`() {
        val files = parseDesignFormFiles(
            parametersOf(
                DESIGN_FILE_PARAM to listOf(kept.toString()),
                designFileVariantParam(kept) to listOf("1"),
            )
        )

        assertEquals(listOf(kept), files.map { it.fileId })
        assertEquals("1", files.single().variantIndex)
    }
}
