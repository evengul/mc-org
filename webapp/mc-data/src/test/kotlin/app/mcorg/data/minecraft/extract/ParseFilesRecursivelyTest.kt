package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ParseFilesRecursivelyTest {

    private val version = MinecraftVersion.Release(1, 21, 0)

    @TempDir
    lateinit var tempDir: Path

    private fun walk(path: Path) = runBlocking {
        parseJsonFilesRecursively(version, path) { content, filename -> Result.success(filename to content) }
    }

    @Test
    fun `parses every json file below the base path, by relative name`() {
        tempDir.resolve("a").toFile().mkdirs()
        tempDir.resolve("a/one.json").toFile().writeText("1")
        tempDir.resolve("two.json").toFile().writeText("2")
        tempDir.resolve("ignored.txt").toFile().writeText("x")

        val parsed = assertResultSuccess(walk(tempDir)).toMap()

        assertEquals(mapOf("a/one.json" to "1", "two.json" to "2"), parsed)
    }

    /**
     * MCO-648: a directory that is not there used to read as an empty one, so a version whose
     * `recipe/` or `loot_table/` folder was renamed (as 1.21 renamed both) ingested with no
     * recipes or no loot, and nothing failed.
     */
    @Test
    fun `a base path that does not exist fails instead of reading as empty`() {
        val failure = assertResultFailure(walk(tempDir.resolve("recipes")))

        assertIs<ExtractionFailure.BasePathNotFound>(failure)
    }
}
