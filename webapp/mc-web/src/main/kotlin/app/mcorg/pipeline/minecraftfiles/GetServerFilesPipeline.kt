package app.mcorg.pipeline.minecraftfiles

import app.mcorg.config.AppConfig
import app.mcorg.config.Database
import app.mcorg.config.MojangLauncherMetaApiConfig
import app.mcorg.config.OutboundHttp
import app.mcorg.data.minecraft.DeleteFileStep
import app.mcorg.data.minecraft.ExtractMinecraftDataStep
import app.mcorg.data.minecraft.ExtractionVersion
import app.mcorg.data.minecraft.extract.DataGeneratorInput
import app.mcorg.data.minecraft.extract.ExtractRelevantMinecraftFilesStep
import app.mcorg.data.minecraft.extract.RunDataGeneratorStep
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.item.ItemGlyph
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.pipelineResult
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraft.GetAvailableVersionsStep
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Fixed advisory-lock key guarding a whole ingestion run. Any stable bigint works; this value is
 * arbitrary and shared by every invocation path so they serialise against each other. Today that
 * is exactly one path — `cli/IngestServerFiles.kt` — which is what makes its wall-clock watchdog a
 * complete bound on the lock's lifetime; a second caller must take this lock too, and gets no
 * watchdog for free.
 */
private const val INGESTION_ADVISORY_LOCK_KEY = 7331L

/*
 * Timeouts for the Mojang server.jar download (MCO-346).
 *
 * The download runs inside the ingestion advisory lock, so before these existed a stalled CDN
 * connection did not merely fail one run — it parked the Fly machine forever, and every later run
 * then found the lock held and logged "another ingestion run is in progress, skipping". An
 * indefinite outage that reads as success.
 *
 * Since MCO-552 the transfer streams through the shared client (`OutboundHttp.api`), and these
 * override that client's 30s per request: a server.jar is ~50 MB. The three bounds are layered:
 * connect covers a dead endpoint (the shared constant — a dead endpoint is dead in 10s as much as
 * in 30s), read covers a connection that goes quiet mid-transfer, and the wall clock covers one
 * that dribbles bytes indefinitely without ever tripping the read timeout. Generous, because the
 * machine has no competing work — the point is a ceiling, not a tight SLA.
 *
 * What the wall clock can and cannot preempt (MCO-434). Every read is a suspending channel read,
 * so cancellation lands mid-transfer, not at a chunk boundary, and CIO's connect is suspending
 * too. Hostname resolution is not: it is the JDK's blocking lookup on the I/O thread, so a hung
 * resolver holds `withTimeout` until it returns. The ingest CLI's 45-minute watchdog is the bound
 * on that case, and it is why the watchdog exists alongside these three.
 */
internal data class DownloadTimeouts(
    val connectMs: Long = OutboundHttp.CONNECT_TIMEOUT_MS,
    val readMs: Long = 60_000,
    val wallClockMs: Long = 10L * 60 * 1000,
)

private val ingestionLogger = LoggerFactory.getLogger("app.mcorg.pipeline.minecraftfiles.ServerFilesIngestion")

/**
 * Runs server-files ingestion under a Postgres advisory lock so overlapping triggers become silent
 * no-ops instead of duplicate work. The lock is held on a dedicated connection for the whole run and
 * released on every exit path, including failure and cancellation (MCO-169).
 */
suspend fun executeServerFilesPipeline(): Result<AppFailure, Unit> = withIngestionLock {
    pipelineResult {
        val versions = SelectIngestVersionsStep.run(GetAvailableVersionsStep.run(Unit))
        val urls = GetServerUrlsStep.run(versions)
        val filtered = FilterAlreadyStoredVersionsStep.run(urls)
        ProcessServerFilesStep.run(filtered)
    }
}

/** Whether the lock was taken, and which PostgreSQL backend answered the question. */
internal data class LockAttempt(val acquired: Boolean, val backendPid: Int)

/**
 * Acquires the ingestion advisory lock on a dedicated connection and runs [block]. If another run
 * already holds the lock, logs and returns success without running [block] — overlapping triggers
 * become no-ops. The lock is released and the connection returned on every path; release runs under
 * [NonCancellable] so a cancelled run still frees the lock rather than leaking it on the pooled
 * session (a pg advisory lock is session-scoped and Hikari keeps sessions alive across checkouts).
 *
 * Both acquire and release record `pg_backend_pid()` (MCO-348). A pg advisory lock belongs to a
 * *session*, and production connects through Neon's pooler, so the open question is whether the
 * backend can change underneath a lock we believe we are holding. Comparing the two PIDs answers
 * that directly for any run: equal means one backend held it throughout, different is the failure
 * mode itself, caught in the act.
 *
 * Logged at INFO on the happy path deliberately. Before this the success path was silent, so a
 * run's logs could only ever say "the warning did not appear" — and with Fly retaining roughly
 * half an hour and no drain yet (MCO-343), absence of a warning in a window that short is very
 * weak evidence. Two positive lines make a single run self-evidencing.
 */
internal suspend fun withIngestionLock(block: suspend () -> Result<AppFailure, Unit>): Result<AppFailure, Unit> {
    val connection = try {
        TransactionConnection(withContext(Dispatchers.IO) { Database.getConnection() })
    } catch (e: Exception) {
        ingestionLogger.error("Could not open a connection for the ingestion advisory lock", e)
        return Result.failure(AppFailure.DatabaseError.ConnectionError)
    }

    return connection.connection.use {
        when (val attempt = tryAdvisoryLock(connection)) {
            is Result.Failure -> attempt
            is Result.Success -> if (!attempt.value.acquired) {
                reportContention(connection)
            } else {
                val acquiredPid = attempt.value.backendPid
                val startedAt = System.nanoTime()
                ingestionLogger.info(
                    "Acquired ingestion advisory lock {} on backend pid {}.",
                    INGESTION_ADVISORY_LOCK_KEY,
                    acquiredPid,
                )
                try {
                    block()
                } finally {
                    withContext(NonCancellable) {
                        releaseAdvisoryLock(connection, acquiredPid, startedAt)
                    }
                }
            }
        }
    }
}

/**
 * How long a held lock may plausibly represent a live run before it is treated as stuck.
 *
 * Deliberately longer than the CLI's 45 minute wall clock: past that ceiling a healthy run has
 * already killed itself, so a lock still held is not "another run in progress".
 */
private val STUCK_LOCK_AFTER_MINUTES = 60

/**
 * Reports a lock we could not take, and decides whether that is routine or a fault.
 *
 * The previous version of this logged `pg_backend_pid()` from the *acquire* query — which is this
 * process's own backend, by definition not the one holding the lock. It printed a different
 * meaningless number every run, so an operator reading "lock 7331 held; asked backend pid 4711"
 * had nothing to act on. The holder's pid comes from `pg_locks`, which is the only place it exists.
 *
 * The distinction this draws matters more than the pid. Skipping because a legitimate run is in
 * progress is a success; skipping because a lock has been stranded — the exact failure MCO-346's
 * post-mortem describes, where every nightly run afterwards logged "in progress" and exited 0 — is
 * not, and until now the two were indistinguishable from the outside. A lock older than
 * [STUCK_LOCK_AFTER_MINUTES] fails the run so the scheduled machine's exit code shows it.
 */
private suspend fun reportContention(connection: TransactionConnection): Result<AppFailure, Unit> {
    val holder = DatabaseSteps.query<Long, LockHolder?>(
        // classid/objid are the two halves of the 64-bit advisory key; objsubid = 1 marks the
        // single-argument pg_advisory_lock(bigint) form.
        sql = SafeSQL.select(
            """
            SELECT l.pid,
                   EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - a.xact_start))::bigint AS xact_age_s,
                   EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - a.backend_start))::bigint AS backend_age_s,
                   a.state
            FROM pg_locks l
            LEFT JOIN pg_stat_activity a ON a.pid = l.pid
            WHERE l.locktype = 'advisory'
              AND l.granted
              AND ((l.classid::bigint << 32) | l.objid::bigint) = ?
            LIMIT 1
            """.trimIndent()
        ),
        parameterSetter = { statement, key -> statement.setLong(1, key) },
        resultMapper = { rs ->
            if (rs.next()) {
                LockHolder(
                    pid = rs.getInt("pid"),
                    ageSeconds = rs.getLong("backend_age_s"),
                    state = rs.getString("state") ?: "unknown",
                )
            } else {
                null
            }
        },
        transactionConnection = connection,
    ).process(INGESTION_ADVISORY_LOCK_KEY).getOrNull()

    val ageMinutes = (holder?.ageSeconds ?: 0) / 60
    return when {
        holder == null -> {
            // The lock was taken between our attempt and this query, or is held on a backend this
            // session cannot see. Routine enough not to fail the run, odd enough to say so.
            ingestionLogger.info(
                "Another ingestion run is in progress, skipping (lock {} held; holder not visible in pg_locks).",
                INGESTION_ADVISORY_LOCK_KEY,
            )
            Result.success()
        }

        ageMinutes >= STUCK_LOCK_AFTER_MINUTES -> {
            ingestionLogger.error(
                "Ingestion advisory lock {} looks stuck: held by backend pid {} (state {}) for {} minutes, " +
                    "past the {} minute wall clock a healthy run cannot exceed. No ingestion has run since. " +
                    "Recover with: SELECT pg_terminate_backend({}).",
                INGESTION_ADVISORY_LOCK_KEY, holder.pid, holder.state, ageMinutes,
                STUCK_LOCK_AFTER_MINUTES, holder.pid,
            )
            Result.failure(AppFailure.DatabaseError.UnknownError)
        }

        else -> {
            ingestionLogger.info(
                "Another ingestion run is in progress, skipping (lock {} held by backend pid {}, state {}, for {} minutes).",
                INGESTION_ADVISORY_LOCK_KEY, holder.pid, holder.state, ageMinutes,
            )
            Result.success()
        }
    }
}

private data class LockHolder(val pid: Int, val ageSeconds: Long, val state: String)

private suspend fun tryAdvisoryLock(connection: TransactionConnection): Result<AppFailure.DatabaseError, LockAttempt> =
    DatabaseSteps.query<Long, LockAttempt>(
        sql = SafeSQL.select("SELECT pg_try_advisory_lock(?), pg_backend_pid()"),
        parameterSetter = { statement, key -> statement.setLong(1, key) },
        resultMapper = { rs ->
            if (rs.next()) LockAttempt(rs.getBoolean(1), rs.getInt(2)) else LockAttempt(false, -1)
        },
        transactionConnection = connection,
    ).process(INGESTION_ADVISORY_LOCK_KEY)

private suspend fun releaseAdvisoryLock(
    connection: TransactionConnection,
    acquiredPid: Int,
    startedAt: Long,
) {
    val heldMs = (System.nanoTime() - startedAt) / 1_000_000
    DatabaseSteps.query<Long, LockAttempt>(
        sql = SafeSQL.select("SELECT pg_advisory_unlock(?), pg_backend_pid()"),
        parameterSetter = { statement, key -> statement.setLong(1, key) },
        resultMapper = { rs ->
            if (rs.next()) LockAttempt(rs.getBoolean(1), rs.getInt(2)) else LockAttempt(false, -1)
        },
        transactionConnection = connection,
    ).process(INGESTION_ADVISORY_LOCK_KEY).fold(
        onSuccess = { release ->
            when {
                !release.acquired -> ingestionLogger.warn(
                    "Ingestion advisory lock {} was not held at release time (acquired on backend pid {}, released from {}, held {} ms).",
                    INGESTION_ADVISORY_LOCK_KEY, acquiredPid, release.backendPid, heldMs,
                )
                // Released fine, but from a different backend than acquired it. The unlock
                // succeeding here would be surprising, so treat the mismatch itself as the
                // finding — it is the exact mechanism MCO-348 hypothesises.
                release.backendPid != acquiredPid -> ingestionLogger.warn(
                    "Ingestion advisory lock {} changed backend mid-run: acquired on pid {}, released from pid {} after {} ms. The pooler swapped the session underneath a session-scoped lock (MCO-348).",
                    INGESTION_ADVISORY_LOCK_KEY, acquiredPid, release.backendPid, heldMs,
                )
                else -> ingestionLogger.info(
                    "Released ingestion advisory lock {} on backend pid {} after {} ms.",
                    INGESTION_ADVISORY_LOCK_KEY, acquiredPid, heldMs,
                )
            }
        },
        onFailure = { ingestionLogger.error("Failed to release ingestion advisory lock: $it") },
    )
}


/** A Minecraft release resolved to its server.jar download URL and the SHA1 Mojang advertises for it. */
data class ResolvedServerJar(
    val version: MinecraftVersion.Release,
    val url: URI,
    val sha1: String,
)

/** A 429 from Mojang, or the provider's gate refusing a call because of an earlier one (MCO-425). */
internal fun AppFailure.isThrottle(): Boolean =
    this == AppFailure.ApiError.RateLimitExceeded ||
        (this is AppFailure.ApiError.HttpError && statusCode == HttpStatusCode.TooManyRequests.value)

/**
 * Runs [process] over [items] in order, and stops after the first one that fails with a throttle
 * (MCO-425). The shared client no longer retries a 429, so carrying on would send the next
 * server.jar request straight into the same throttle. The ledger picks up the rest next run.
 */
internal suspend fun <T> processUntilThrottled(
    items: List<T>,
    onThrottle: (T) -> Unit,
    process: suspend (T) -> Result<AppFailure, Unit>,
): List<Result<AppFailure, Unit>> {
    val results = mutableListOf<Result<AppFailure, Unit>>()
    for (item in items) {
        val result = process(item)
        results += result
        if (result is Result.Failure && result.error.isThrottle()) {
            onThrottle(item)
            break
        }
    }
    return results
}

data object GetServerUrlsStep : Step<List<MinecraftVersion.Release>, AppFailure, List<ResolvedServerJar>> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override suspend fun process(input: List<MinecraftVersion.Release>): Result<AppFailure, List<ResolvedServerJar>> = pipelineResult {
        val provider = MojangLauncherMetaApiConfig.getProvider()

        val manifest = provider.get<Unit, VersionManifest>(
            url = MojangLauncherMetaApiConfig.getVersionManifestUrl(),
        ).run(Unit)

        // Index manifest entries by parsed Release for O(1) lookup
        val entryByVersion: Map<MinecraftVersion.Release, VersionManifest.ManifestEntry> =
            manifest.versions
                .filter { it.type == "release" }
                .mapNotNull { entry ->
                    runCatching { MinecraftVersion.Release.fromString(entry.id) }.getOrNull()
                        ?.let { it to entry }
                }
                .toMap()

        input.mapNotNull { version ->
            val entry = entryByVersion[version]
            if (entry == null) {
                logger.warn("Version $version not found in Mojang manifest, skipping")
                return@mapNotNull null
            }
            val meta = provider.get<Unit, VersionMeta>(url = entry.url).process(Unit)
            if (meta is Result.Failure && meta.error.isThrottle()) {
                // MCO-425. Every later GET would be refused by the closed gate and read below as
                // "no server.jar", dropping those versions silently. Stop instead; the ingest is
                // ledger-driven, so the next run resolves what this one did not reach.
                logger.warn("Mojang is throttling the ingest; stopping at {} of {} versions", version, input.size)
                Result.failure<AppFailure>(meta.error).bind()
            }
            val server = meta.getOrNull()?.downloads?.server
            if (server == null) {
                logger.warn("No server.jar download for $version in Mojang metadata, skipping")
                return@mapNotNull null
            }
            ResolvedServerJar(version, URI.create(server.url), server.sha1)
        }
    }
}

internal data object FilterAlreadyStoredVersionsStep : Step<List<ResolvedServerJar>, AppFailure, List<ResolvedServerJar>> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override suspend fun process(input: List<ResolvedServerJar>): Result<AppFailure, List<ResolvedServerJar>> {
        val ledger = LoadIngestionStatusStep.process(Unit)
        if (ledger is Result.Failure) {
            logger.error("Failed to load ingestion status from the ledger.")
            return ledger
        }
        val byVersion = ledger.getOrNull().orEmpty()
        val forced = forcedPredicate(AppConfig.forceReingest)

        return Result.success(
            input.filter { jar ->
                val force = forced(jar.version)
                val ingest = force || shouldIngest(jar, byVersion[jar.version])
                when {
                    force -> logger.info("Version ${jar.version} forced for re-ingest via FORCE_REINGEST (storage is idempotent: it deletes and re-inserts this version's sources).")
                    ingest -> logger.info("Version ${jar.version} will be downloaded and processed (ledger=${byVersion[jar.version]}, manifest sha=${jar.sha1}).")
                    else -> logger.info("Version ${jar.version} already ingested, skipping download.")
                }
                ingest
            }
        )
    }

    /**
     * Parses the `FORCE_REINGEST` toggle into a per-version predicate. The freshness check
     * skips a version whose stored SHA still matches Mojang's, which is correct in production
     * but blocks re-running an unchanged version after an *extraction-code* change (new
     * synthetic sources, parser fixes). Setting `FORCE_REINGEST` overrides the skip — re-ingest
     * is safe because [app.mcorg.pipeline.minecraft.StoreMinecraftDataStep] deletes and
     * re-inserts a version's sources rather than appending.
     *
     * - unset / `false` → force nothing (normal freshness behaviour);
     * - `true` / `all` → force every resolved version;
     * - a comma-separated version list (e.g. `26.2.0,1.21.8`) → force just those.
     */
    internal fun forcedPredicate(rawEnv: String?): (MinecraftVersion.Release) -> Boolean {
        val raw = rawEnv?.trim().orEmpty()
        return when {
            raw.isEmpty() || raw.equals("false", ignoreCase = true) -> { _ -> false }
            raw.equals("true", ignoreCase = true) || raw.equals("all", ignoreCase = true) -> { _ -> true }
            else -> {
                // Parsed, not string-compared: Release.toString() is always three-part, so the
                // short form "1.21" never matched 1.21.0. Same parsing as INGEST_VERSIONS.
                val versions = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    .mapNotNull { runCatching { MinecraftVersion.Release.fromString(it) }.getOrNull() }
                    .toSet()
                ({ version -> version in versions })
            }
        }
    }

    /**
     * Decide whether a resolved server.jar needs ingesting, given its current ledger entry (or null
     * if there is no row). Ingest when: there is no row (incl. post-truncate recreate), the previous
     * run did not complete, the **extraction code changed** since this version was ingested (stored
     * extraction_version older than [ExtractionVersion.CURRENT]), or the SHA has changed. A completed,
     * extraction-current row whose stored SHA is unknown (NULL) is NOT re-ingested — re-ingesting
     * would duplicate resource_source rows, and the existing data already came from this immutable
     * release jar. The pre-ledger versions had their SHAs backfilled by migration `V2_36_0`; any NULL
     * that slips through (environment drift) is simply skipped. Skip when a completed row is on the
     * current extraction version and its stored SHA matches Mojang's advertised SHA (MCO-168).
     */
    internal fun shouldIngest(jar: ResolvedServerJar, entry: IngestionLedgerEntry?): Boolean = when {
        entry == null -> true
        entry.status != IngestionStatus.COMPLETED -> true
        entry.extractionVersion < ExtractionVersion.CURRENT -> true
        entry.serverJarSha == null -> false
        else -> entry.serverJarSha != jar.sha1
    }
}

private data object ProcessServerFilesStep : Step<List<ResolvedServerJar>, AppFailure, Unit> {
    private val logger = LoggerFactory.getLogger(this.javaClass)
    override suspend fun process(input: List<ResolvedServerJar>): Result<AppFailure, Unit> {
        if (input.isEmpty()) {
            logger.info("No new server files to process.")
            return Result.success()
        }

        val result = processUntilThrottled(
            input,
            onThrottle = { jar ->
                logger.warn("Mojang is throttling the ingest; stopping after the {} server.jar", jar.version)
            },
        ) { jar ->
            MDC.put("minecraftVersion", jar.version.toString())
            val stepResult = processServerFile(jar)
            // The only thing delay() can throw is CancellationException; catching it here (as this
            // did until MCO-553) swallowed a cancelled run for one more iteration.
            delay(500)
            stepResult
        }

        val errors = result.filterIsInstance<Result.Failure<AppFailure>>().map { it.error }.distinctBy { it.javaClass }

        if (errors.isNotEmpty()) {
            return Result.failure(errors.first())
        }

        return Result.success()
    }

    private suspend fun processServerFile(jar: ResolvedServerJar): Result<AppFailure, Unit> {
        val version = jar.version

        val marked = MarkIngestionInProgressStep.process(version)
        if (marked is Result.Failure) {
            logger.error("Could not mark ingestion in progress for version $version, skipping.")
            return marked
        }

        // Ends on the glyph-gap check rather than on the store, so the ledger update below carries
        // it. Reading the catalog back out of `minecraft_items` rather than checking the in-memory
        // extraction result is deliberate: the report should describe what the app will actually
        // render, and `StoreMinecraftDataStep` folds tag contents in and retires absent ids, so the
        // stored set is not the list that went in.
        val result: Result<AppFailure, List<String>> = pipelineResult {
            val serverJar = GetServerFileStep.run(jar)
            // The jar outlives extraction because the data generator runs on it afterwards, so it
            // is deleted here on every path rather than when extraction closes its stream.
            val extracted = try {
                val unpacked = ExtractRelevantMinecraftFilesStep().process(version to Files.newInputStream(serverJar))
                    .mapError { AppFailure.FileError(ProcessServerFilesStep.javaClass) }
                    .bind()
                RunDataGeneratorStep.process(DataGeneratorInput(version, serverJar, unpacked.second))
                    .onFailureDelete(unpacked.second)
                    .mapError { AppFailure.FileError(ProcessServerFilesStep.javaClass) }
                    .bind()
                unpacked
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { Files.deleteIfExists(serverJar) }
            }
            // Deletes the extraction directory, generator output included, on every path.
            val data = ExtractMinecraftDataStep.process(extracted)
                .mapError { AppFailure.FileError(ProcessServerFilesStep.javaClass) }
                .bind()
            StoreMinecraftDataStep.run(data)
            ComputeUnmappedItemsStep.run(version)
        }

        return when (result) {
            is Result.Success -> {
                reportUnmappedItems(version, result.value)
                MarkIngestionCompletedStep.process(CompletedIngestion(jar, result.value))
            }
            is Result.Failure -> {
                // Best-effort: record the failure so a rerun retries this version only. If the ledger
                // write itself fails we still surface the original, more informative error.
                MarkIngestionFailedStep.process(version to result.error.toString())
                result
            }
        }
    }

    /**
     * The ingestion summary line for one version, carrying `unmappedItemCount` (MCO-475).
     *
     * The count is written as a `key=value` token inside the message rather than pushed into the
     * MDC, because logback's text encoder renders only `%X{call-id}` today — an MDC entry would go
     * nowhere, and adding a key to `ALLOWED_MDC_KEYS` is a publish decision that belongs with the
     * log-drain work, not here. As a token it is already matchable (`unmappedItemCount=(\d+)`), so
     * MCO-343 can build the monitor on it and promote it to a real field at the same time.
     *
     * Item ids are Minecraft registry names — public game data, not user-authored content — so
     * naming them in full is within documentation/logging.md's posture.
     */
    /**
     * Until [ExtractMinecraftDataStep] takes the extraction directory over, a failure here is the
     * last chance to remove it.
     */
    private suspend fun <E, S> Result<E, S>.onFailureDelete(dir: Path): Result<E, S> {
        if (this is Result.Failure) DeleteFileStep.process(dir)
        return this
    }

    private fun reportUnmappedItems(version: MinecraftVersion.Release, unmapped: List<String>) {
        logger.info("Ingestion summary for {}: unmappedItemCount={}.", version, unmapped.size)
        if (unmapped.isNotEmpty()) {
            logger.warn(
                "Minecraft {} has {} item(s) with no Seam glyph; they render as the unmapped mark " +
                    "until a rule is added to ItemGlyph: {}",
                version,
                unmapped.size,
                unmapped.joinToString(", "),
            )
        }
    }
}

/**
 * Downloads a server.jar to a temp file, verifying it against the SHA1 Mojang advertises in the
 * version metadata, and returns the verified file. The caller owns it and deletes it: extraction
 * reads it and the data generator then runs on it (MCO-706). A failed download deletes its own
 * temp file.
 */
data object GetServerFileStep : Step<ResolvedServerJar, AppFailure, Path> {
    private val logger = LoggerFactory.getLogger(GetServerFileStep::class.java)

    override suspend fun process(input: ResolvedServerJar): Result<AppFailure, Path> =
        download(input, DownloadTimeouts())

    /**
     * Timeouts are a parameter rather than a constant so the timeout branches are testable in
     * milliseconds instead of minutes. Production always takes the defaults.
     */
    internal suspend fun download(
        input: ResolvedServerJar,
        timeouts: DownloadTimeouts,
    ): Result<AppFailure, Path> {
        return try {
            withTimeout(timeouts.wallClockMs) {
                withContext(Dispatchers.IO) {
                    val tempFile = Files.createTempFile("server-${input.version}", ".jar")
                    try {
                        // SHA-1 is not a choice made here, and "use SHA-256 instead" cannot be
                        // acted on: the digest we are checking against is
                        // Mojang's, and their version manifest publishes only `sha1`. Verified
                        // against the live manifest — `downloads.server` carries exactly
                        // {sha1, size, url}, with no sha256 anywhere in the document. Hashing with
                        // SHA-256 would leave nothing to compare the result to.
                        //
                        // It is also the right strength for what this defends against. Both the
                        // JAR and the digest arrive from Mojang over TLS, so this is an integrity
                        // check against a truncated or corrupted download, not a signature and not
                        // a trust boundary we own. A collision attack needs an adversary who
                        // authors *both* colliding files; here the honest one is authored by
                        // Mojang. An attacker able to substitute the JAR could substitute the
                        // manifest's digest with it, which defeats the check at any hash strength.
                        //
                        // Every algorithm this codebase does choose is already SHA-256 or
                        // HmacSHA256 (ApiCrypto, WebhookSigner, ProjectDemandStore, ChoiceTag).
                        // If Mojang ever publishes a stronger digest, switch to it here and in
                        // MojangManifestModels.ServerDownload.
                        val digest = MessageDigest.getInstance("SHA-1")
                        // The shared client, called directly (MCO-552): what this wants from it is
                        // the engine and the bounded retry on a 5xx or a refused connection, not
                        // ApiProvider's JSON-in-memory shape. The timeouts are per request because
                        // a ~50 MB transfer does not fit the client's 30s; the request timeout is
                        // left infinite because the wall clock above is the total ceiling and one
                        // owner for it is enough.
                        val status = OutboundHttp.api.prepareGet(input.url.toString()) {
                            header(HttpHeaders.UserAgent, OutboundHttp.USER_AGENT)
                            timeout {
                                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                                connectTimeoutMillis = timeouts.connectMs
                                socketTimeoutMillis = timeouts.readMs
                            }
                        }.execute { response ->
                            if (response.status.isSuccess()) {
                                copyDigesting(response.bodyAsChannel(), digest, tempFile)
                            }
                            response.status
                        }
                        val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                        when {
                            !status.isSuccess() -> {
                                logger.error("Mojang answered {} for the {} server.jar at {}", status.value, input.version, input.url)
                                Files.deleteIfExists(tempFile)
                                Result.failure(AppFailure.ApiError.HttpError(status.value))
                            }
                            !actualSha.equals(input.sha1, ignoreCase = true) -> {
                                logger.error("SHA-1 mismatch for ${input.version} server.jar from ${input.url}: expected ${input.sha1}, got $actualSha")
                                Files.deleteIfExists(tempFile)
                                Result.failure(AppFailure.ApiError.ChecksumMismatch(expected = input.sha1, actual = actualSha))
                            }
                            else -> Result.success(tempFile)
                        }
                    } catch (e: Exception) {
                        Files.deleteIfExists(tempFile)
                        throw e
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            // Deliberately caught rather than propagated. This coroutine's cancellation must not
            // escape into withIngestionLock, which needs to unwind normally so the advisory lock
            // is released — an ingest that dies holding lock 7331 makes every subsequent nightly
            // run a silent no-op.
            logger.error(
                "Timed out after {} ms downloading the {} server.jar; abandoning this version",
                timeouts.wallClockMs,
                input.version,
            )
            Result.failure(AppFailure.ApiError.TimeoutError)
        } catch (e: CancellationException) {
            // Anything else cancelling this coroutine is structured concurrency asking it to stop,
            // not a download outcome (MCO-434): recording it as a failure and moving on to the
            // next version is how a cancelled run would keep downloading. Rethrow.
            throw e
        } catch (e: Exception) {
            if (e.isTimeout()) {
                logger.error("Connection to Mojang stalled while downloading the ${input.version} server.jar (connect ${timeouts.connectMs} ms, read ${timeouts.readMs} ms)")
                Result.failure(AppFailure.ApiError.TimeoutError)
            } else {
                logger.error("Failed to download server file for version ${input.version} from ${input.url}: ${e.message}", e)
                Result.failure(AppFailure.ApiError.UnknownError)
            }
        }
    }

    /**
     * A socket timeout mid-body does not arrive as a `SocketTimeoutException`: CIO cancels the
     * body channel with it, and what the read throws is a `ClosedByteChannelException` wrapping
     * another, six deep, with the `java.net.SocketTimeoutException` at the root (measured on
     * Ktor 3.5.2). A connect timeout arrives directly. Walking the chain covers both without
     * pinning the depth.
     */
    private fun Throwable.isTimeout(): Boolean =
        generateSequence(this) { it.cause }.any { it is SocketTimeoutException || it is ConnectTimeoutException }

    /**
     * Copies [source] to [target] a chunk at a time, feeding [digest] as it goes.
     *
     * Every read is a suspension point, so the enclosing [withTimeout] can fire mid-transfer
     * rather than only between chunks — a connection that dribbles bytes slowly enough to stay
     * under the socket timeout forever is cut off by the wall clock. `Files.copy` would loop
     * entirely inside one uninterruptible call.
     */
    private suspend fun copyDigesting(source: ByteReadChannel, digest: MessageDigest, target: Path) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        Files.newOutputStream(target, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
            while (true) {
                val read = source.readAvailable(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                out.write(buffer, 0, read)
            }
        }
    }
}

/** Ledger status values, mirrored from the `minecraft_version_ingestion.status` CHECK constraint. */
object IngestionStatus {
    const val IN_PROGRESS = "in_progress"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
}

/**
 * A row of the ingestion ledger relevant to the freshness decision: status, last-ingested SHA,
 * and the extraction-code version it ran under. [extractionVersion] defaults to the current code
 * version (used only by tests focused on the SHA path); [LoadIngestionStatusStep] always reads the
 * real stored value.
 */
internal data class IngestionLedgerEntry(
    val status: String,
    val serverJarSha: String?,
    val extractionVersion: Int = ExtractionVersion.CURRENT,
)

/**
 * Reads the ingestion ledger into a `version -> entry` map. A version absent from the map has no
 * ledger row and is treated as "never ingested" by the caller. Replaces the legacy 4-table EXISTS
 * proxy as the source of truth for ingestion decisions (MCO-167); carries the stored server.jar SHA
 * for the freshness check (MCO-168).
 */
internal data object LoadIngestionStatusStep : Step<Unit, AppFailure.DatabaseError, Map<MinecraftVersion.Release, IngestionLedgerEntry>> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Map<MinecraftVersion.Release, IngestionLedgerEntry>> =
        DatabaseSteps.query<Unit, Map<MinecraftVersion.Release, IngestionLedgerEntry>>(
            sql = SafeSQL.select("SELECT version, status, server_jar_sha, extraction_version FROM minecraft_version_ingestion"),
            resultMapper = { resultSet ->
                buildMap {
                    while (resultSet.next()) {
                        val versionString = resultSet.getString("version")
                        try {
                            put(
                                MinecraftVersion.Release.fromString(versionString),
                                IngestionLedgerEntry(
                                    resultSet.getString("status"),
                                    resultSet.getString("server_jar_sha"),
                                    resultSet.getInt("extraction_version"),
                                ),
                            )
                        } catch (e: IllegalArgumentException) {
                            logger.error("Invalid version format in ingestion ledger: $versionString", e)
                        }
                    }
                }
            }
        ).process(Unit)
}

/**
 * Marks a version's ingestion as started: upserts an `in_progress` row, stamps `started_at`,
 * bumps `attempt_count`, and clears any stale `last_error`. No FK to minecraft_version, so this is
 * safe for brand-new versions whose data does not exist yet (MCO-167).
 */
internal data object MarkIngestionInProgressStep : Step<MinecraftVersion.Release, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: MinecraftVersion.Release): Result<AppFailure.DatabaseError, Unit> =
        DatabaseSteps.update<MinecraftVersion.Release>(
            sql = SafeSQL.insert("""
                INSERT INTO minecraft_version_ingestion (version, status, started_at, attempt_count)
                VALUES (?, 'in_progress', now(), 1)
                ON CONFLICT (version) DO UPDATE SET
                    status = 'in_progress',
                    started_at = now(),
                    attempt_count = minecraft_version_ingestion.attempt_count + 1,
                    last_error = NULL
            """.trimIndent()),
            parameterSetter = { statement, version -> statement.setString(1, version.toString()) }
        ).process(input).map { }
}

/**
 * A version's stored item ids that no [ItemGlyph] rule covers (MCO-475).
 *
 * Reads the catalog back from `minecraft_items` — the resolver is a pure function over the id, so
 * the check itself costs nothing beyond this one indexed SELECT. Technical ids (block-states,
 * `air`, potted variants) are filtered out by [ItemGlyph.unmapped], so a non-empty result is always
 * a genuine gap rather than noise.
 *
 * A DB failure here fails the version's ingestion rather than being swallowed. That is not the
 * "never fail a run over a cosmetic icon" case: a SELECT that fails immediately after the store
 * transaction committed means the database is gone, and the ledger update on the next line would
 * fail anyway. Swallowing it would write `'{}'` — an all-clear the run did not actually establish.
 */
internal data object ComputeUnmappedItemsStep : Step<MinecraftVersion.Release, AppFailure.DatabaseError, List<String>> {
    override suspend fun process(input: MinecraftVersion.Release): Result<AppFailure.DatabaseError, List<String>> =
        DatabaseSteps.query<MinecraftVersion.Release, List<String>>(
            sql = SafeSQL.select("SELECT item_id FROM minecraft_items WHERE version = ?"),
            parameterSetter = { statement, version -> statement.setString(1, version.toString()) },
            resultMapper = { resultSet ->
                buildList { while (resultSet.next()) add(resultSet.getString("item_id")) }
            },
        ).process(input).map { ItemGlyph.unmapped(it) }
}

/** A finished version plus the glyph gaps found in it, the two halves of the completed ledger row. */
internal data class CompletedIngestion(
    val jar: ResolvedServerJar,
    val unmappedItems: List<String>,
)

/**
 * Marks a version's ingestion as completed, records the server.jar SHA + URL it was ingested from,
 * the item ids no glyph rule covers, and clears any prior error. The stored SHA is what the next
 * run's freshness check compares against (MCO-167 set status; MCO-168 adds the SHA/URL; MCO-475
 * adds `unmapped_items`).
 *
 * `unmapped_items` is written unconditionally, including as an empty array. That overwrite is the
 * whole self-healing property: adding a rule to [ItemGlyph] clears the gap on the next completed
 * ingestion of that version, with no separate resolution step and nothing to remember to tidy up.
 */
internal data object MarkIngestionCompletedStep : Step<CompletedIngestion, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: CompletedIngestion): Result<AppFailure.DatabaseError, Unit> =
        DatabaseSteps.update<CompletedIngestion>(
            sql = SafeSQL.update("""
                UPDATE minecraft_version_ingestion
                SET status = 'completed', completed_at = now(), last_error = NULL,
                    server_jar_sha = ?, server_jar_url = ?, extraction_version = ?,
                    unmapped_items = ?
                WHERE version = ?
            """.trimIndent()),
            parameterSetter = { statement, completed ->
                statement.setString(1, completed.jar.sha1)
                statement.setString(2, completed.jar.url.toString())
                statement.setInt(3, ExtractionVersion.CURRENT)
                statement.setArray(
                    4,
                    statement.connection.createArrayOf("text", completed.unmappedItems.toTypedArray()),
                )
                statement.setString(5, completed.jar.version.toString())
            }
        ).process(input).map { }
}

/** Records an ingestion failure with its error message, leaving completed_at untouched (MCO-167). */
internal data object MarkIngestionFailedStep : Step<Pair<MinecraftVersion.Release, String>, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: Pair<MinecraftVersion.Release, String>): Result<AppFailure.DatabaseError, Unit> =
        DatabaseSteps.update<Pair<MinecraftVersion.Release, String>>(
            sql = SafeSQL.update("""
                UPDATE minecraft_version_ingestion
                SET status = 'failed', last_error = ?
                WHERE version = ?
            """.trimIndent()),
            parameterSetter = { statement, (version, error) ->
                statement.setString(1, error)
                statement.setString(2, version.toString())
            }
        ).process(input).map { }
}
