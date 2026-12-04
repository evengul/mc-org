package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines

/** Where the server jar is, and the extraction directory the reports are written under. */
data class DataGeneratorInput(
    val version: MinecraftVersion.Release,
    val serverJar: Path,
    val extractionRoot: Path,
)

/**
 * Runs Mojang's data generator (`net.minecraft.data.Main --reports`) on a server jar, writing its
 * reports to [DataGeneratorReports.reportsDir] inside the extraction directory (MCO-706).
 *
 * The reports carry what the jar's `data/` folder does not: the item registry (`registries.json`,
 * every version) and each item's default components, stack size among them (1.20.5 and later).
 *
 * Everything the run writes, including the libraries the bundler unpacks into its working
 * directory, stays inside the extraction directory, so the existing [app.mcorg.data.minecraft.DeleteFileStep]
 * removes it with the rest.
 *
 * It runs as a second JVM beside the ingest JVM, which is why the heap is capped. At 1 GB, 1.18
 * peaked at 1.25 GB RSS, which does not fit beside the 768 MB ingest JVM on a 2 GB machine. At
 * 256 MB it spent 138 s collecting garbage. 384 MB used no less memory than 512 MB: the run never
 * fills its heap, and most of its footprint is classes, compiled code and the game's data.
 *
 * [JVM_FLAGS] stop at the C1 compiler. A run this short spends much of its time in C2 compiling
 * code that never pays it back. Measured on one unthrottled core, as on the ingest machine's
 * performance-1x, per version:
 *
 * | flags                    | 1.18            | 26.3            |
 * |--------------------------|-----------------|-----------------|
 * | 512 MB, SerialGC         | 425 MB, 9.6 s   | 465 MB, 15.7 s  |
 * | + C1 only, smaller cache | 397 MB, 6.5 s   | 426 MB, 8.3 s   |
 */
data object RunDataGeneratorStep : Step<DataGeneratorInput, ExtractionFailure, Unit> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    private val JVM_FLAGS = listOf(
        "-Xmx512m",
        "-XX:+UseSerialGC",
        "-XX:TieredStopAtLevel=1",
        "-XX:ReservedCodeCacheSize=48m",
        "-Xss512k",
    )
    private const val TIMEOUT_MINUTES = 5L

    /**
     * Every outcome is a Result. An I/O error (a full disk, an unwritable temp dir) must not escape
     * as an exception: the caller records a failed version in the ledger only for a Result, and
     * deletes the extraction directory only for one. Cancellation is the exception, and propagates.
     */
    override suspend fun process(input: DataGeneratorInput): Result<ExtractionFailure, Unit> = try {
        generate(input)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.error("Data generator for {} failed: {}", input.version, e.message)
        Result.failure(ExtractionFailure.DataGeneratorFailed(input.version, "${e.javaClass.simpleName}: ${e.message}"))
    }

    private suspend fun generate(input: DataGeneratorInput): Result<ExtractionFailure, Unit> = withContext(Dispatchers.IO) {
        val workDir = DataGeneratorReports.workDir(input.extractionRoot)
        Files.createDirectories(workDir)
        val log = workDir.resolve("generator.log")

        // The JVM this process runs on, not whatever `java` is on PATH: the image has one JDK,
        // and a developer's shell may point somewhere else.
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val command = listOf(java) + JVM_FLAGS + listOf(
            "-DbundlerMainClass=net.minecraft.data.Main",
            "-jar", input.serverJar.toAbsolutePath().toString(),
            "--reports",
            "--output", DataGeneratorReports.outputDir(input.extractionRoot).toAbsolutePath().toString(),
        )

        val started = System.nanoTime()
        val process = try {
            ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                // To a file, never an undrained pipe: a full pipe buffer blocks the child forever.
                .redirectOutput(log.toFile())
                .start()
        } catch (e: Exception) {
            logger.error("Could not start the data generator for {}", input.version, e)
            return@withContext Result.failure(ExtractionFailure.DataGeneratorFailed(input.version, "could not start: ${e.message}"))
        }

        // Interruptible, so cancelling the ingest interrupts the wait and the finally below kills
        // the child, rather than leaving it to run out its timeout.
        val finished = try {
            runInterruptible { process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES) }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        val seconds = (System.nanoTime() - started) / 1_000_000_000

        when {
            !finished -> failure(input, "timed out after $TIMEOUT_MINUTES minutes", log)
            process.exitValue() != 0 -> failure(input, "exited with ${process.exitValue()}", log)
            !DataGeneratorReports.registries(input.extractionRoot).exists() ->
                failure(input, "finished without writing registries.json", log)
            else -> {
                logger.info("Data generator wrote the reports for {} in {} s.", input.version, seconds)
                Result.success()
            }
        }
    }

    private fun failure(input: DataGeneratorInput, reason: String, log: Path): Result<ExtractionFailure, Unit> {
        // The generator's own output is Minecraft's log: public game data, no user content.
        val tail = runCatching { log.readLines().takeLast(20).joinToString("\n") }.getOrDefault("(no log)")
        logger.error("Data generator for {} {}. Last lines of its log:\n{}", input.version, reason, tail)
        return Result.failure(ExtractionFailure.DataGeneratorFailed(input.version, reason))
    }
}

/** Where [RunDataGeneratorStep] puts things inside an extraction directory. */
object DataGeneratorReports {
    fun workDir(extractionRoot: Path): Path = extractionRoot.resolve("generator")
    fun outputDir(extractionRoot: Path): Path = workDir(extractionRoot).resolve("out")
    fun reportsDir(extractionRoot: Path): Path = outputDir(extractionRoot).resolve("reports")
    fun registries(extractionRoot: Path): Path = reportsDir(extractionRoot).resolve("registries.json")
}
