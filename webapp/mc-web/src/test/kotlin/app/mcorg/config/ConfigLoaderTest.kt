package app.mcorg.config

import app.mcorg.domain.Local
import app.mcorg.domain.Production
import app.mcorg.domain.Test
import app.mcorg.pipeline.Result
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Test as JUnitTest

/**
 * Unit tests for the pure configuration loader (MCO-331, MCO-332).
 *
 * Everything goes through a fake `getenv`, so no test touches the real process environment.
 */
private const val PRODUCTION_JWT_SECRET = "0123456789abcdef0123456789abcdef-production"

class ConfigLoaderTest {

    private fun envOf(vararg pairs: Pair<String, String>): (String) -> String? {
        val map = pairs.toMap()
        return { map[it] }
    }

    /** A complete, valid PRODUCTION environment — the baseline the negative cases subtract from. */
    private val productionEnv = arrayOf(
        "ENV" to "PRODUCTION",
        "DB_URL" to "jdbc:postgresql://db.example.com:5432/mcorg",
        "DB_USER" to "mcorg",
        "DB_PASSWORD" to "hunter2",
        "MICROSOFT_CLIENT_ID" to "client-id",
        "MICROSOFT_CLIENT_SECRET" to "client-secret",
        "JWT_SECRET" to PRODUCTION_JWT_SECRET,
        "EDGE_ORIGIN_SECRET" to "edge-secret",
        "FILE_STORAGE_ENDPOINT" to "https://account.r2.cloudflarestorage.com",
        "FILE_STORAGE_BUCKET" to "seam-files",
        "FILE_STORAGE_ACCESS_KEY_ID" to "key-id",
        "FILE_STORAGE_SECRET_ACCESS_KEY" to "secret",
    )

    private fun productionEnvWithout(vararg names: String) =
        envOf(*productionEnv.filterNot { it.first in names }.toTypedArray())

    @Nested
    inner class EnvParsing {

        @JUnitTest
        fun `an unrecognised ENV never yields Local`() {
            // MCO-331: the single riskiest line in the old file. `Local` is the maximally
            // permissive branch, so a typo must not resolve to it.
            for (typo in listOf("PROD", "production", "Production", "prod", "STAGING", "  ")) {
                val load = readConfig(envOf("ENV" to typo, *productionEnv.drop(1).toTypedArray()))
                if (typo.isBlank()) {
                    // Blank is treated as absent — the developer path, see below.
                    assertTrue(load.fatal.isEmpty(), "blank ENV should not be fatal")
                } else {
                    assertTrue(
                        load.fatal.any { it.startsWith("ENV must be one of") },
                        "ENV='$typo' should be a fatal problem, got ${load.fatal}",
                    )
                }
            }
        }

        @JUnitTest
        fun `an unrecognised ENV is fatal in every environment, not just outside Local`() {
            // The whole point: we cannot decide "is this Local?" from a value that did not parse.
            val load = readConfig(envOf("ENV" to "PROD"))
            assertTrue(load.fatal.isNotEmpty())
            assertContains(load.fatal.joinToString(), "ENV must be one of LOCAL, TEST, PRODUCTION")
        }

        @JUnitTest
        fun `the fatal ENV message quotes the offending value`() {
            val load = readConfig(envOf("ENV" to "PROD"))
            assertContains(load.fatal.joinToString(), "'PROD'")
        }

        @JUnitTest
        fun `an absent ENV means Local`() {
            // The documented developer path: local.env genuinely omits ENV.
            val load = readConfig(envOf())
            assertEquals(Local, load.config.env)
            assertTrue(load.fatal.isEmpty())
        }

        @JUnitTest
        fun `surrounding whitespace on a valid ENV is tolerated`() {
            assertEquals(Production, readConfig(envOf("ENV" to " PRODUCTION ")).config.env)
        }

        @JUnitTest
        fun `each recognised ENV maps to its own value`() {
            assertEquals(Local, readConfig(envOf("ENV" to "LOCAL")).config.env)
            assertEquals(Test, readConfig(envOf("ENV" to "TEST")).config.env)
            assertEquals(Production, readConfig(envOf("ENV" to "PRODUCTION")).config.env)
        }
    }

    @Nested
    inner class RequiredValues {

        @JUnitTest
        fun `a complete production environment loads cleanly`() {
            val load = readConfig(envOf(*productionEnv))
            assertFalse(load.hasProblems, "unexpected problems: ${load.all}")
            assertEquals(Production, load.config.env)
            assertEquals("app.seam.gg", load.config.appHost)
        }

        @JUnitTest
        fun `a missing JWT secret in production is reported by name`() {
            val load = readConfig(productionEnvWithout("JWT_SECRET"))
            assertContains(load.errors, "JWT_SECRET is not set")
        }

        @JUnitTest
        fun `missing database credentials are each reported`() {
            val load = readConfig(productionEnvWithout("DB_URL", "DB_USER", "DB_PASSWORD"))
            assertContains(load.errors, "DB_URL is not set")
            assertContains(load.errors, "DB_USER is not set")
            assertContains(load.errors, "DB_PASSWORD is not set")
        }

        @JUnitTest
        fun `problems accumulate rather than short-circuiting on the first one`() {
            val load = readConfig(envOf("ENV" to "PRODUCTION"))
            // DB x3, Microsoft x2, JWT secret, edge origin secret, file storage x4
            assertEquals(11, load.errors.size, "got ${load.errors}")
        }

        @JUnitTest
        fun `Local tolerates an entirely empty environment`() {
            // AC: `ENV=LOCAL` with an empty environment still starts. Problems are still
            // *recorded* — initOrExit downgrades them to warnings — but nothing is fatal.
            val load = readConfig(envOf())
            assertEquals(Local, load.config.env)
            assertTrue(load.fatal.isEmpty())
        }

        @JUnitTest
        fun `Local does not require a JWT secret and signs with the fixed dev secret`() {
            // A constant, so every worktree verifies every other worktree's cookie (MCO-508, MCO-639).
            val load = readConfig(envOf("ENV" to "LOCAL"))
            assertFalse(load.errors.any { it.startsWith("JWT_") }, "got ${load.errors}")
            assertEquals(LOCAL_JWT_SECRET, load.config.jwtSecret)
        }

        @JUnitTest
        fun `skipping Microsoft sign-in drops the credential requirement`() {
            val load = readConfig(
                envOf(
                    "ENV" to "LOCAL",
                    "SKIP_MICROSOFT_SIGN_IN" to "true",
                )
            )
            assertFalse(load.errors.any { it.startsWith("MICROSOFT_") }, "got ${load.errors}")
        }

        @JUnitTest
        fun `not skipping Microsoft sign-in requires both credentials`() {
            val load = readConfig(envOf("ENV" to "LOCAL", "SKIP_MICROSOFT_SIGN_IN" to "false"))
            assertContains(load.errors, "MICROSOFT_CLIENT_ID is not set")
            assertContains(load.errors, "MICROSOFT_CLIENT_SECRET is not set")
        }

        @JUnitTest
        fun `a blank required value counts as unset`() {
            val load = readConfig(envOf(*productionEnv, "JWT_SECRET" to "   "))
            assertContains(load.errors, "JWT_SECRET is not set")
        }
    }

    @Nested
    inner class JwtSecret {

        @JUnitTest
        fun `production signs with the secret it is given`() {
            assertEquals(PRODUCTION_JWT_SECRET, readConfig(envOf(*productionEnv)).config.jwtSecret)
        }

        @JUnitTest
        fun `the TEST preview requires a JWT secret too`() {
            val load = readConfig(envOf("ENV" to "TEST"))
            assertContains(load.errors, "JWT_SECRET is not set")
        }

        @JUnitTest
        fun `a secret shorter than 32 bytes is refused`() {
            // java-jwt accepts any HMAC key length, so nothing else would stop a passphrase.
            val load = readConfig(envOf(*productionEnv, "JWT_SECRET" to "x".repeat(31)))
            assertContains(load.errors, "JWT_SECRET must be at least 32 bytes (got 31)")
        }

        @JUnitTest
        fun `a 32-byte secret is accepted`() {
            val load = readConfig(envOf(*productionEnv, "JWT_SECRET" to "x".repeat(32)))
            assertFalse(load.hasProblems, "got ${load.all}")
        }

        @JUnitTest
        fun `a short secret is refused in Local as well`() {
            val load = readConfig(envOf("ENV" to "LOCAL", "JWT_SECRET" to "short"))
            assertContains(load.errors, "JWT_SECRET must be at least 32 bytes (got 5)")
        }

        @JUnitTest
        fun `the dev secret is refused outside Local`() {
            // It is in the source, so anyone can sign with it.
            for (env in listOf("PRODUCTION", "TEST")) {
                val load = readConfig(envOf(*productionEnv, "ENV" to env, "JWT_SECRET" to LOCAL_JWT_SECRET))
                assertContains(load.errors, "JWT_SECRET is the local development secret, which is public", "ENV=$env")
            }
        }
    }

    @Nested
    inner class AppHost {

        @JUnitTest
        fun `Production defaults to app seam gg`() {
            assertEquals("app.seam.gg", readConfig(envOf(*productionEnv)).config.appHost)
        }

        @JUnitTest
        fun `Production honours an explicit APP_HOST`() {
            val load = readConfig(envOf(*productionEnv, "APP_HOST" to "beta.seam.gg"))
            assertEquals("beta.seam.gg", load.config.appHost)
        }

        @JUnitTest
        fun `Test requires APP_HOST`() {
            val load = readConfig(envOf("ENV" to "TEST"))
            assertContains(load.errors, "APP_HOST is not set")
        }

        @JUnitTest
        fun `Local leaves APP_HOST unused`() {
            assertNull(readConfig(envOf("ENV" to "LOCAL", "APP_HOST" to "ignored")).config.appHost)
        }
    }

    @Nested
    inner class Port {

        @JUnitTest
        fun `defaults to 8080 when PORT is unset`() {
            assertEquals(8080, readConfig(envOf("ENV" to "LOCAL")).config.port)
        }

        @JUnitTest
        fun `defaults to 8080 when PORT is blank`() {
            val load = readConfig(envOf("ENV" to "LOCAL", "PORT" to "  "))
            assertEquals(8080, load.config.port)
            assertTrue(load.errors.none { it.startsWith("PORT") }, "got ${load.errors}")
        }

        @JUnitTest
        fun `honours an explicit PORT`() {
            assertEquals(8093, readConfig(envOf("ENV" to "LOCAL", "PORT" to "8093")).config.port)
        }

        @JUnitTest
        fun `tolerates surrounding whitespace`() {
            assertEquals(8093, readConfig(envOf("ENV" to "LOCAL", "PORT" to " 8093 ")).config.port)
        }

        @JUnitTest
        fun `rejects a non-numeric PORT`() {
            val load = readConfig(envOf("ENV" to "LOCAL", "PORT" to "eighty-eighty"))
            assertContains(load.errors, "PORT must be a number between 1 and 65535 (got 'eighty-eighty')")
            assertEquals(8080, load.config.port)
        }

        @JUnitTest
        fun `rejects a PORT outside the valid range`() {
            // 70000 parses as an Int but is not a port — the range check is what catches it, and
            // without it Netty fails much later with an opaque bind error.
            val load = readConfig(envOf("ENV" to "LOCAL", "PORT" to "70000"))
            assertContains(load.errors, "PORT must be a number between 1 and 65535 (got '70000')")
        }

        @JUnitTest
        fun `a bad PORT is fatal outside LOCAL`() {
            // Not in `fatal` (that bucket is ENV alone), but in `errors`, which initOrExit treats
            // as fatal everywhere except LOCAL.
            val load = readConfig(envOf(*productionEnv, "PORT" to "0"))
            assertTrue(load.errors.any { it.startsWith("PORT") }, "got ${load.errors}")
        }
    }

    @Nested
    inner class PreviewPassword {

        @JUnitTest
        fun `Test requires PREVIEW_PASSWORD`() {
            val load = readConfig(envOf("ENV" to "TEST"))
            assertTrue(load.errors.any { it.startsWith("PREVIEW_PASSWORD is not set") }, "got ${load.errors}")
        }

        @JUnitTest
        fun `Production does not require PREVIEW_PASSWORD`() {
            val load = readConfig(envOf(*productionEnv))
            assertFalse(load.errors.any { it.startsWith("PREVIEW_PASSWORD") })
        }
    }

    @Nested
    inner class EdgeOriginSecret {

        @JUnitTest
        fun `Production requires EDGE_ORIGIN_SECRET`() {
            val load = readConfig(productionEnvWithout("EDGE_ORIGIN_SECRET"))
            assertTrue(load.errors.any { it.startsWith("EDGE_ORIGIN_SECRET is not set") }, "got ${load.errors}")
        }

        @JUnitTest
        fun `Test and Local leave the origin open when EDGE_ORIGIN_SECRET is unset`() {
            for (env in listOf("TEST", "LOCAL")) {
                val load = readConfig(envOf("ENV" to env))
                assertFalse(load.errors.any { it.startsWith("EDGE_ORIGIN_SECRET") }, "ENV=$env got ${load.errors}")
                assertNull(load.config.edgeOriginSecret)
            }
        }

        @JUnitTest
        fun `a blank EDGE_ORIGIN_SECRET counts as unset`() {
            val load = readConfig(envOf(*productionEnv, "EDGE_ORIGIN_SECRET" to "  "))
            assertTrue(load.errors.any { it.startsWith("EDGE_ORIGIN_SECRET is not set") }, "got ${load.errors}")
            assertNull(load.config.edgeOriginSecret)
        }
    }

    @Nested
    inner class OptionalValues {

        @JUnitTest
        fun `base urls fall back to their documented defaults`() {
            val config = readConfig(envOf("ENV" to "LOCAL")).config
            assertEquals("https://login.microsoftonline.com", config.microsoftLoginBaseUrl)
            assertEquals("https://user.auth.xboxlive.com", config.xboxAuthBaseUrl)
            assertEquals("https://xsts.auth.xboxlive.com", config.xstsAuthBaseUrl)
            assertEquals("https://api.minecraftservices.com", config.minecraftBaseUrl)
            assertEquals("https://launchermeta.mojang.com", config.launcherMetaBaseUrl)
        }

        @JUnitTest
        fun `base urls are overridable`() {
            val config = readConfig(envOf("ENV" to "LOCAL", "MINECRAFT_BASE_URL" to "http://localhost:9000")).config
            assertEquals("http://localhost:9000", config.minecraftBaseUrl)
        }

        @JUnitTest
        fun `optional secrets stay null when unset, so their features fail closed`() {
            val config = readConfig(envOf("ENV" to "LOCAL")).config
            assertNull(config.webhookAdminSecret)
            assertNull(config.seamDiscordUrl)
            assertNull(config.webhookSharedSecret)
        }

        @JUnitTest
        fun `FORCE_REINGEST is read through the loader, not System getenv`() {
            // MCO-332: the last stray System.getenv outside this file lived in
            // GetServerFilesPipeline.
            assertEquals("all", readConfig(envOf("ENV" to "LOCAL", "FORCE_REINGEST" to "all")).config.forceReingest)
            assertNull(readConfig(envOf("ENV" to "LOCAL")).config.forceReingest)
        }

        @JUnitTest
        fun `INGEST_VERSIONS is read through the loader`() {
            assertEquals("latest", readConfig(envOf("ENV" to "LOCAL", "INGEST_VERSIONS" to "latest")).config.ingestVersions)
            assertNull(readConfig(envOf("ENV" to "LOCAL")).config.ingestVersions)
        }
    }

    @Nested
    inner class StrictLoad {

        @JUnitTest
        fun `loadConfig succeeds on a complete environment`() {
            val result = loadConfig(envOf(*productionEnv))
            assertTrue(result is Result.Success, "got $result")
            assertEquals(Production, result.value.env)
        }

        @JUnitTest
        fun `loadConfig fails with every problem listed`() {
            val result = loadConfig(productionEnvWithout("JWT_SECRET", "DB_USER"))
            assertTrue(result is Result.Failure, "got $result")
            assertContains(result.error, "JWT_SECRET is not set")
            assertContains(result.error, "DB_USER is not set")
        }

        @JUnitTest
        fun `loadConfig reports a fatal ENV even when nothing else is wrong`() {
            val result = loadConfig(envOf(*productionEnv, "ENV" to "PROD"))
            assertTrue(result is Result.Failure, "got $result")
            assertContains(result.error.joinToString(), "ENV must be one of")
        }

        @JUnitTest
        fun `getOrThrow on a failed load throws rather than returning defaults`() {
            assertThrows<IllegalStateException> { loadConfig(envOf("ENV" to "PRODUCTION")).getOrThrow() }
        }
    }

    @Nested
    inner class FileStorage {

        @JUnitTest
        fun `production reads the bucket from the environment, with R2's region by default`() {
            val config = readConfig(envOf(*productionEnv)).config.fileStorage
            assertEquals("https://account.r2.cloudflarestorage.com", config.endpoint)
            assertEquals("seam-files", config.bucket)
            assertEquals("auto", config.region)
            assertEquals("key-id", config.accessKeyId)
            assertEquals("secret", config.secretAccessKey)
        }

        @JUnitTest
        fun `outside LOCAL every bucket variable is required, never defaulted to the local Garage`() {
            for (name in listOf(
                "FILE_STORAGE_ENDPOINT",
                "FILE_STORAGE_BUCKET",
                "FILE_STORAGE_ACCESS_KEY_ID",
                "FILE_STORAGE_SECRET_ACCESS_KEY",
            )) {
                val load = readConfig(productionEnvWithout(name))
                assertContains(load.errors, "$name is not set")
            }
            val test = readConfig(envOf("ENV" to "TEST"))
            assertContains(test.errors, "FILE_STORAGE_BUCKET is not set")
            assertFalse(test.config.fileStorage.endpoint == LOCAL_FILE_STORAGE.endpoint)
        }

        @JUnitTest
        fun `LOCAL defaults to the local Garage and records no problem`() {
            val load = readConfig(envOf())
            assertEquals(LOCAL_FILE_STORAGE, load.config.fileStorage)
            assertFalse(load.errors.any { it.startsWith("FILE_STORAGE") }, "got ${load.errors}")
        }
    }
}
