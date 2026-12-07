package app.mcorg.pipeline.minecraftfiles

import app.mcorg.config.MojangLauncherMetaApiConfig
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class GetServerUrlsStepTest {

    private fun loadFixture(path: String): String =
        this::class.java.classLoader.getResource(path)!!.readText()

    @BeforeEach
    fun setup() {
        MojangLauncherMetaApiConfig.resetProvider()
    }

    @AfterEach
    fun tearDown() {
        MojangLauncherMetaApiConfig.resetProvider()
    }

    /**
     * Set up the fake provider to route requests based on URL:
     * - Manifest URL returns the top-level manifest fixture.
     * - Per-version URLs return the matching per-version fixture.
     * - Any URL not mapped returns a 404 failure.
     */
    private fun routeFixtures(metaOverrides: Map<String, String?> = emptyMap()) {
        val defaults = mapOf(
            MojangLauncherMetaApiConfig.getVersionManifestUrl() to "fixtures/mojang/version_manifest_v2.json",
            "https://piston-meta.mojang.com/v1/packages/bbbbbbbb/1.21.3.json" to "fixtures/mojang/version_1_21_3.json",
            "https://piston-meta.mojang.com/v1/packages/cccccccc/1.20.4.json" to "fixtures/mojang/version_1_20_4.json",
            "https://piston-meta.mojang.com/v1/packages/aaaaaaaa/26.1.1.json" to "fixtures/mojang/version_26_1_1.json",
            "https://piston-meta.mojang.com/v1/packages/dddddddd/1.19.json" to "fixtures/mojang/version_1_19.json",
            "https://piston-meta.mojang.com/v1/packages/eeeeeeee/1.19.2.json" to "fixtures/mojang/version_1_19_2.json",
        )
        val merged = defaults + metaOverrides
        MojangLauncherMetaApiConfig.useFakeProvider { _, url ->
            val fixturePath = merged[url]
            if (fixturePath == null) {
                Result.failure(AppFailure.ApiError.HttpError(404, "Not found: $url"))
            } else {
                Result.success(loadFixture(fixturePath))
            }
        }
    }

    @Test
    fun `happy path resolves server URLs for requested versions`() = runBlocking {
        routeFixtures()

        val input = listOf(
            MinecraftVersion.Release(1, 21, 3),
            MinecraftVersion.Release(1, 20, 4)
        )

        val result = GetServerUrlsStep.process(input)
        val jars = assertIs<Result.Success<List<ResolvedServerJar>>>(result).value

        assertEquals(
            listOf(
                ResolvedServerJar(MinecraftVersion.Release(1, 21, 3), URI.create("https://piston-data.mojang.com/v1/objects/bbbbbbbb/server.jar"), "bbbbbbbb"),
                ResolvedServerJar(MinecraftVersion.Release(1, 20, 4), URI.create("https://piston-data.mojang.com/v1/objects/cccccccc/server.jar"), "cccccccc")
            ),
            jars
        )
    }

    @Test
    fun `a throttled metadata GET stops the step instead of dropping the rest as missing`() = runBlocking {
        // MCO-425. After a 429 the provider's gate refuses every later call with
        // RateLimitExceeded; read as "no server.jar", each of those versions used to vanish
        // from the run without a word about throttling.
        val requested = mutableListOf<String>()
        val manifestUrl = MojangLauncherMetaApiConfig.getVersionManifestUrl()
        MojangLauncherMetaApiConfig.useFakeProvider { _, url ->
            requested += url
            when (url) {
                manifestUrl -> Result.success(loadFixture("fixtures/mojang/version_manifest_v2.json"))
                else -> Result.failure(AppFailure.ApiError.HttpError(429))
            }
        }

        val result = GetServerUrlsStep.process(listOf(MinecraftVersion.Release(1, 21, 3), MinecraftVersion.Release(1, 20, 4)))

        assertEquals(AppFailure.ApiError.HttpError(429), assertIs<Result.Failure<AppFailure>>(result).error)
        assertEquals(listOf(manifestUrl, "https://piston-meta.mojang.com/v1/packages/bbbbbbbb/1.21.3.json"), requested)
    }

    @Test
    fun `a call refused by the closed gate stops the step too`() = runBlocking {
        routeFixtures()
        val manifestUrl = MojangLauncherMetaApiConfig.getVersionManifestUrl()
        MojangLauncherMetaApiConfig.useFakeProvider { _, url ->
            if (url == manifestUrl) Result.success(loadFixture("fixtures/mojang/version_manifest_v2.json"))
            else Result.failure(AppFailure.ApiError.RateLimitExceeded)
        }

        val result = GetServerUrlsStep.process(listOf(MinecraftVersion.Release(1, 21, 3)))

        assertEquals(AppFailure.ApiError.RateLimitExceeded, assertIs<Result.Failure<AppFailure>>(result).error)
    }

    @Test
    fun `resolves year-based release version`() = runBlocking {
        routeFixtures()

        val input = listOf(MinecraftVersion.Release(26, 1, 1))

        val result = GetServerUrlsStep.process(input)
        val jars = assertIs<Result.Success<List<ResolvedServerJar>>>(result).value

        assertEquals(1, jars.size)
        assertEquals(MinecraftVersion.Release(26, 1, 1), jars[0].version)
        assertEquals(
            URI.create("https://piston-data.mojang.com/v1/objects/aaaaaaaa/server.jar"),
            jars[0].url
        )
        assertEquals("aaaaaaaa", jars[0].sha1)
    }

    @Test
    fun `skips versions not present in the manifest`() = runBlocking {
        routeFixtures()

        val input = listOf(
            MinecraftVersion.Release(1, 21, 3),
            MinecraftVersion.Release(99, 99, 99)
        )

        val result = GetServerUrlsStep.process(input)
        val jars = assertIs<Result.Success<List<ResolvedServerJar>>>(result).value

        assertEquals(1, jars.size)
        assertEquals(MinecraftVersion.Release(1, 21, 3), jars[0].version)
    }

    @Test
    fun `drops versions whose metadata lacks a server download`() = runBlocking {
        routeFixtures(
            metaOverrides = mapOf(
                "https://piston-meta.mojang.com/v1/packages/cccccccc/1.20.4.json" to "fixtures/mojang/version_no_server.json"
            )
        )

        val input = listOf(
            MinecraftVersion.Release(1, 21, 3),
            MinecraftVersion.Release(1, 20, 4)
        )

        val result = GetServerUrlsStep.process(input)
        val jars = assertIs<Result.Success<List<ResolvedServerJar>>>(result).value

        assertEquals(1, jars.size)
        assertEquals(MinecraftVersion.Release(1, 21, 3), jars[0].version)
        assertNull(jars.firstOrNull { it.version == MinecraftVersion.Release(1, 20, 4) })
    }

    @Test
    fun `returns failure when manifest fetch fails`() {
        runBlocking {
            MojangLauncherMetaApiConfig.useFakeProvider { _, _ ->
                Result.failure(AppFailure.ApiError.NetworkError)
            }

            val input = listOf(MinecraftVersion.Release(1, 21, 3))
            val result = GetServerUrlsStep.process(input)
            assertIs<Result.Failure<AppFailure>>(result)
        }
    }
}
