package app.mcorg.config

import app.mcorg.domain.Env
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import app.mcorg.domain.Test
import app.mcorg.logging.redacted
import app.mcorg.pipeline.Result
import app.mcorg.storage.FileStorageConfig

/** Port Netty binds when `PORT` is unset. Matches Dockerfile `EXPOSE` and fly.toml `internal_port`. */
const val DEFAULT_PORT = 8080

/**
 * The Garage `webapp/scripts/start-db.sh` runs next to the local database. Its keys are constants
 * because the container is throwaway and reachable only from this machine; they match the
 * `garage` service in `webapp/docker-compose-local.yaml`.
 */
val LOCAL_FILE_STORAGE = FileStorageConfig(
    endpoint = "http://localhost:3900",
    bucket = "seam-local",
    region = "garage",
    accessKeyId = "GK5ea10ca15ea10ca15ea10ca1",
    secretAccessKey = "5ea10ca15ea10ca15ea10ca15ea10ca15ea10ca15ea10ca15ea10ca15ea10ca1",
)

/**
 * Signs session tokens in LOCAL and in tests, where no `JWT_SECRET` is set (MCO-639). A constant
 * rather than a generated file or a per-boot random value: every worktree verifies every other's
 * cookie (localhost cookies are not port-scoped, MCO-508), and a restart does not sign you out. It
 * is public by being in the source, which is why [readConfig] refuses it outside LOCAL.
 */
const val LOCAL_JWT_SECRET = "seam-local-development-jwt-secret-not-for-production"

/**
 * The shortest `JWT_SECRET` accepted: 256 bits, HMAC-SHA256's key size. java-jwt takes any length,
 * so without this a passphrase would sign tokens.
 */
const val MIN_JWT_SECRET_BYTES = 32

/**
 * The application's configuration, resolved once from the environment (MCO-332).
 *
 * Immutable by construction: everything that reads configuration goes through [AppConfig], which
 * holds one of these. Building it is a pure function of `getenv` ([readConfig]/[loadConfig]), so
 * every environment/variable combination is unit-testable without touching the real process
 * environment.
 */
data class Config(
    val dbUrl: String,
    val dbUsername: String,
    val dbPassword: String,
    val env: Env,
    val port: Int,
    val microsoftClientId: String,
    val microsoftClientSecret: String,
    val skipMicrosoftSignIn: Boolean,
    val jwtSecret: String,
    val appHost: String?,
    val microsoftLoginBaseUrl: String,
    val xboxAuthBaseUrl: String,
    val xstsAuthBaseUrl: String,
    val minecraftBaseUrl: String,
    val launcherMetaBaseUrl: String,
    val demoUser: String?,
    val previewPassword: String?,
    val webhookAdminSecret: String?,
    val edgeOriginSecret: String?,
    val seamDiscordUrl: String?,
    val webhookSharedSecret: String?,
    val forceReingest: String?,
    val ingestVersions: String?,
    val fileStorage: FileStorageConfig,
) {
    // Seven of these are secrets (mc-web/CLAUDE.md → Secret-bearing types). A test failure message
    // that interpolates a ConfigLoad would otherwise print them all.
    override fun toString(): String =
        "Config(dbUrl=$dbUrl, dbUsername=$dbUsername, dbPassword=${redacted(dbPassword)}, env=$env, " +
            "port=$port, microsoftClientId=$microsoftClientId, " +
            "microsoftClientSecret=${redacted(microsoftClientSecret)}, skipMicrosoftSignIn=$skipMicrosoftSignIn, " +
            "jwtSecret=${redacted(jwtSecret)}, appHost=$appHost, microsoftLoginBaseUrl=$microsoftLoginBaseUrl, " +
            "xboxAuthBaseUrl=$xboxAuthBaseUrl, xstsAuthBaseUrl=$xstsAuthBaseUrl, " +
            "minecraftBaseUrl=$minecraftBaseUrl, launcherMetaBaseUrl=$launcherMetaBaseUrl, demoUser=$demoUser, " +
            "previewPassword=${redacted(previewPassword)}, webhookAdminSecret=${redacted(webhookAdminSecret)}, " +
            "edgeOriginSecret=${redacted(edgeOriginSecret)}, seamDiscordUrl=$seamDiscordUrl, " +
            "webhookSharedSecret=${redacted(webhookSharedSecret)}, forceReingest=$forceReingest, " +
            "ingestVersions=$ingestVersions, fileStorage=$fileStorage)"
}

/**
 * The outcome of reading the environment: a best-effort [Config] plus whatever was wrong with it.
 *
 * Two error buckets, because they are not equally fatal:
 *
 * - [fatal] — wrong in *every* environment, including LOCAL. Only one thing qualifies: an `ENV`
 *   value that does not parse. Before MCO-331 that downgraded silently to [Local], and since every
 *   security control in the app is written as "is this Production?", LOCAL is the maximally
 *   permissive branch — a typo like `PROD` in `fly.toml` yielded a production deployment with
 *   insecure cookies, no HSTS, bypassed API bearer auth and demo sign-in enabled. There is no
 *   environment in which continuing is right, because the environment is precisely what is unknown.
 * - [errors] — fatal outside LOCAL. Missing secrets, hosts and credentials: boot-time-detectable,
 *   and previously turned into runtime mysteries (a missing signing key booted fine and threw
 *   on the first sign-in attempt). LOCAL warns and continues so `test.sh` and `mvn exec:java` work
 *   without a sourced env file.
 */
internal data class ConfigLoad(
    val config: Config,
    val fatal: List<String>,
    val errors: List<String>,
) {
    val hasProblems: Boolean get() = fatal.isNotEmpty() || errors.isNotEmpty()
    val all: List<String> get() = fatal + errors
}

/**
 * Reads configuration from [getenv], returning the resolved [Config] or the accumulated problems.
 *
 * This is the strict form. [AppConfig] uses [readConfig] directly, because it needs the
 * best-effort config *and* the errors in order to warn-and-continue in LOCAL.
 */
internal fun loadConfig(getenv: (String) -> String? = System::getenv): Result<List<String>, Config> {
    val load = readConfig(getenv)
    return if (load.hasProblems) Result.Failure(load.all) else Result.Success(load.config)
}

/**
 * Pure environment read. Never throws, never logs, never exits — the caller decides what a problem
 * means. Order matters in two places: `ENV` is resolved first because the `JWT_SECRET` and `APP_HOST` rules
 * depend on it, and `SKIP_MICROSOFT_SIGN_IN` before the Microsoft credentials for the same reason.
 */
internal fun readConfig(getenv: (String) -> String? = System::getenv): ConfigLoad {
    val fatal = mutableListOf<String>()
    val errors = mutableListOf<String>()

    fun required(name: String, default: String): String {
        val value = getenv(name)
        if (value.isNullOrBlank()) {
            errors.add("$name is not set")
            return default
        }
        return value
    }

    // ENV first: the rules below branch on it.
    //
    // Absent ENV means LOCAL — that is the documented developer path and `local.env` genuinely
    // omits it. Present-but-unparseable is fatal (MCO-331): we cannot pick a safe default for a
    // value whose whole job is to select the security posture.
    val rawEnv = getenv("ENV")
    val env: Env = when {
        rawEnv == null -> Local
        rawEnv.isBlank() -> Local
        else -> when (rawEnv.trim()) {
            "LOCAL" -> Local
            "TEST" -> Test
            "PRODUCTION" -> Production
            else -> {
                fatal.add("ENV must be one of LOCAL, TEST, PRODUCTION (got '$rawEnv')")
                Local
            }
        }
    }

    // The HTTP port Netty binds (MCO-476). Defaults to 8080 — what the Dockerfile's EXPOSE and both
    // fly.toml `internal_port` values assume, so production sets nothing. Worktrees set it so two
    // `run.sh` invocations can hold a server at once; see webapp/scripts/worktree-port.sh.
    //
    // An unparseable value is an error rather than a silent fall back to 8080: outside LOCAL that
    // would bind a port the platform is not routing to, which reads as "the deploy is down".
    val rawPort = getenv("PORT")
    val port: Int = if (rawPort.isNullOrBlank()) DEFAULT_PORT else {
        rawPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: run {
            errors.add("PORT must be a number between 1 and 65535 (got '$rawPort')")
            DEFAULT_PORT
        }
    }

    val dbUrl = required("DB_URL", "jdbc:postgresql://localhost:5432/postgres")
    val dbUsername = required("DB_USER", "postgres")
    val dbPassword = required("DB_PASSWORD", "supersecret")

    val skipMicrosoftSignIn = getenv("SKIP_MICROSOFT_SIGN_IN")?.toBoolean() ?: false

    var microsoftClientId = ""
    var microsoftClientSecret = ""
    if (!skipMicrosoftSignIn) {
        microsoftClientId = required("MICROSOFT_CLIENT_ID", "")
        microsoftClientSecret = required("MICROSOFT_CLIENT_SECRET", "")
    }

    // The session-token signing secret (MCO-639). LOCAL falls back to LOCAL_JWT_SECRET; everywhere
    // else it is required, and may not be that public constant.
    val jwtSecret = if (env == Local) {
        getenv("JWT_SECRET")?.takeIf { it.isNotBlank() } ?: LOCAL_JWT_SECRET
    } else {
        required("JWT_SECRET", "")
    }
    if (env != Local && jwtSecret == LOCAL_JWT_SECRET) {
        errors.add("JWT_SECRET is the local development secret, which is public")
    }
    val jwtSecretBytes = jwtSecret.toByteArray(Charsets.UTF_8).size
    if (jwtSecret.isNotBlank() && jwtSecretBytes < MIN_JWT_SECRET_BYTES) {
        errors.add("JWT_SECRET must be at least $MIN_JWT_SECRET_BYTES bytes (got $jwtSecretBytes)")
    }

    val rawAppHost = getenv("APP_HOST")
    val appHost: String? = when (env) {
        Production -> if (rawAppHost.isNullOrBlank()) "app.seam.gg" else rawAppHost
        Test -> {
            if (rawAppHost.isNullOrBlank()) errors.add("APP_HOST is not set")
            rawAppHost
        }
        Local -> null // host is not used in LOCAL — getHost() returns null
    }

    val previewPassword = getenv("PREVIEW_PASSWORD")
    if (env == Test && previewPassword.isNullOrBlank()) {
        errors.add("PREVIEW_PASSWORD is not set (required in TEST to gate the public preview)")
    }

    // The origin lock (MCO-274). Production sits behind Cloudflare, but Fly answers anyone who asks
    // for app.seam.gg directly, so without this every per-IP limit could be sidestepped — and the
    // client address it keys on forged — by skipping the edge. Required in PRODUCTION, where it is
    // the only thing that makes CF-Connecting-IP trustworthy; optional elsewhere, and set only to
    // exercise the gate locally. See EdgeOriginGate.
    val edgeOriginSecret = getenv("EDGE_ORIGIN_SECRET")?.takeIf { it.isNotBlank() }
    if (env == Production && edgeOriginSecret == null) {
        errors.add("EDGE_ORIGIN_SECRET is not set (required in PRODUCTION to lock the origin to Cloudflare)")
    }

    fun optional(name: String, default: String): String = getenv(name)?.takeIf { it.isNotBlank() } ?: default

    // Where uploaded files' bytes live (MCO-776, documentation/file-storage.md). Required outside
    // LOCAL: production's is R2's `seam-files`, a preview's is `seam-files-preview`, and nothing
    // may fall back to a default that could be another environment's bucket. LOCAL defaults to
    // the Garage that start-db.sh runs on localhost, whose keys are throwaway constants.
    val fileStorage = if (env == Local) {
        FileStorageConfig(
            endpoint = optional("FILE_STORAGE_ENDPOINT", LOCAL_FILE_STORAGE.endpoint),
            bucket = optional("FILE_STORAGE_BUCKET", LOCAL_FILE_STORAGE.bucket),
            region = optional("FILE_STORAGE_REGION", LOCAL_FILE_STORAGE.region),
            accessKeyId = optional("FILE_STORAGE_ACCESS_KEY_ID", LOCAL_FILE_STORAGE.accessKeyId),
            secretAccessKey = optional("FILE_STORAGE_SECRET_ACCESS_KEY", LOCAL_FILE_STORAGE.secretAccessKey),
        )
    } else {
        FileStorageConfig(
            endpoint = required("FILE_STORAGE_ENDPOINT", ""),
            bucket = required("FILE_STORAGE_BUCKET", ""),
            region = optional("FILE_STORAGE_REGION", "auto"),
            accessKeyId = required("FILE_STORAGE_ACCESS_KEY_ID", ""),
            secretAccessKey = required("FILE_STORAGE_SECRET_ACCESS_KEY", ""),
        )
    }

    return ConfigLoad(
        config = Config(
            dbUrl = dbUrl,
            dbUsername = dbUsername,
            dbPassword = dbPassword,
            env = env,
            port = port,
            microsoftClientId = microsoftClientId,
            microsoftClientSecret = microsoftClientSecret,
            skipMicrosoftSignIn = skipMicrosoftSignIn,
            jwtSecret = jwtSecret,
            appHost = appHost,
            microsoftLoginBaseUrl = optional("MICROSOFT_LOGIN_BASE_URL", "https://login.microsoftonline.com"),
            xboxAuthBaseUrl = optional("XBOX_AUTH_BASE_URL", "https://user.auth.xboxlive.com"),
            xstsAuthBaseUrl = optional("XSTS_AUTH_BASE_URL", "https://xsts.auth.xboxlive.com"),
            minecraftBaseUrl = optional("MINECRAFT_BASE_URL", "https://api.minecraftservices.com"),
            launcherMetaBaseUrl = optional("LAUNCHER_META_BASE_URL", "https://launchermeta.mojang.com"),
            // No default (MCO-333). This used to fall back to the literal "evegul" — a personal
            // username baked into every environment's defaults. Demo sign-in now fails closed
            // when it is unset, which is the right posture for a sign-in bypass anyway.
            demoUser = getenv("DEMO_USER")?.takeIf { it.isNotBlank() },
            previewPassword = previewPassword,
            webhookAdminSecret = getenv("WEBHOOK_ADMIN_SECRET"),
            edgeOriginSecret = edgeOriginSecret,
            seamDiscordUrl = getenv("SEAM_DISCORD_URL"),
            webhookSharedSecret = getenv("SEAM_WEBHOOK_SHARED_SECRET"),
            forceReingest = getenv("FORCE_REINGEST"),
            ingestVersions = getenv("INGEST_VERSIONS"),
            fileStorage = fileStorage,
        ),
        fatal = fatal,
        errors = errors,
    )
}
