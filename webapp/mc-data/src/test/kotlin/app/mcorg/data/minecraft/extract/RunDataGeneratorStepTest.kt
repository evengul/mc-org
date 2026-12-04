package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The failure paths of the generator run. The success path needs a real server jar and is
 * exercised by an ingest (`ingest-locally.sh`), not here.
 */
class RunDataGeneratorStepTest {

    @TempDir
    lateinit var extractionRoot: Path

    private val version = MinecraftVersion.release(21, 11)

    @Test
    fun `a jar the generator cannot run fails the version, with its log inside the extraction directory`() {
        val notAJar = extractionRoot.resolve("server.jar").also { it.writeText("not a jar") }

        val result = runBlocking { RunDataGeneratorStep.process(DataGeneratorInput(version, notAJar, extractionRoot)) }

        val failure = assertIs<Result.Failure<ExtractionFailure>>(result).error
        assertIs<ExtractionFailure.DataGeneratorFailed>(failure)
        assertEquals(version, failure.version)
        assertTrue(
            DataGeneratorReports.workDir(extractionRoot).resolve("generator.log").exists(),
            "everything the run writes stays under the extraction directory, which DeleteFileStep removes",
        )
    }

    /**
     * An I/O error is a failed version, not an exception: only a Result lets the caller mark the
     * version failed in the ledger and delete its extraction directory.
     */
    @Test
    fun `an extraction directory the generator cannot write to fails as a Result, not an exception`() {
        val notADirectory = extractionRoot.resolve("a-file").also { it.writeText("in the way") }
        val jar = extractionRoot.resolve("server.jar").also { it.writeText("not a jar") }

        val result = runBlocking { RunDataGeneratorStep.process(DataGeneratorInput(version, jar, notADirectory)) }

        assertIs<ExtractionFailure.DataGeneratorFailed>(assertIs<Result.Failure<ExtractionFailure>>(result).error)
    }
}
