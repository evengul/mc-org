package app.mcorg.pipeline.auth.domain

import app.mcorg.api.MintedReporterToken
import app.mcorg.api.ReporterTokenRow
import app.mcorg.config.readConfig
import app.mcorg.logging.redacted
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.storage.FileStorageConfig
import app.mcorg.webhook.CreateWebhookSubscriptionInput
import app.mcorg.webhook.DueDelivery
import app.mcorg.webhook.WebhookSubscription
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-340, MCO-423. Every type carrying a token, a signing secret, a verbatim upstream body or
 * user-authored content must have a `toString()` that omits it, so that a future
 * `logger.debug("$thing")` is safe by construction.
 *
 * Each case seeds a distinctive value and asserts it does not survive rendering. The few cases that
 * assert a value *does* survive pin a deliberate decision not to redact, with the reason beside them.
 */
class RedactionTest {

    private val secret = "SEEDED-SECRET-VALUE-do-not-log-me"

    private fun assertRedacted(rendered: String, vararg alsoAbsent: String) {
        assertFalse(rendered.contains(secret), "secret survived toString(): $rendered")
        alsoAbsent.forEach {
            assertFalse(rendered.contains(it), "'$it' survived toString(): $rendered")
        }
        assertContains(rendered, "redacted", message = "expected the redaction marker in: $rendered")
    }

    @Test
    fun `LitematicUpload hides the way's name (MCO-804)`() {
        val upload = app.mcorg.pipeline.idea.createfragments.LitematicUpload(
            files = listOf("$secret.litematic" to ByteArray(0)),
            listed = mapOf("minecraft:stone" to 1),
            wayName = secret,
        )
        assertRedacted(upload.toString())
    }

    @Test
    fun `a design library's answers hide their names and text (MCO-845)`() {
        val upstream = app.mcorg.pipeline.idea.source.RedenMcDesign(
            key = "k", name = secret, author = app.mcorg.pipeline.idea.source.RedenMcAuthor(secret), description = secret,
        )
        assertRedacted(upstream.toString())
        assertRedacted(app.mcorg.pipeline.idea.source.RedenMcAuthor(secret).toString())
        assertRedacted(app.mcorg.pipeline.idea.source.SourceHit("k", secret, secret, emptyList(), null).toString())
        assertRedacted(upstream.toSourceDesignForTest().toString())
        assertRedacted(
            app.mcorg.presentation.templated.idea.createwizard.SourceNotice.Filled(
                app.mcorg.pipeline.idea.source.RedenMc, secret, "https://redenmc.com/litematica/k", onlyBlanks = false, copiesImage = true,
            ).toString()
        )
    }

    private fun app.mcorg.pipeline.idea.source.RedenMcDesign.toSourceDesignForTest() =
        app.mcorg.pipeline.idea.source.SourceDesign(
            source = app.mcorg.pipeline.idea.source.RedenMc, key = key, name = name, description = description,
            author = app.mcorg.domain.model.idea.Author.SingleAuthor(secret), credits = emptyList(), versions = null,
            category = null, references = listOf("https://example.com/$secret"), previewImageUrl = null,
        )

    @Test
    fun `redacted keeps the length and nothing else`() {
        assertEquals("<redacted:5>", redacted("abcde"))
        assertEquals("<redacted:empty>", redacted(""))
        assertEquals("<redacted:null>", redacted(null))
    }

    @Test
    fun `Config hides every secret but keeps the rest`() {
        val env = mapOf(
            "ENV" to "PRODUCTION",
            "DB_URL" to "jdbc:postgresql://db.example.com:5432/mcorg",
            "DB_USER" to "mcorg",
            "DB_PASSWORD" to "$secret-db",
            "MICROSOFT_CLIENT_ID" to "client-id",
            "MICROSOFT_CLIENT_SECRET" to "$secret-microsoft",
            "JWT_SECRET" to "$secret-jwt",
            "PREVIEW_PASSWORD" to "$secret-preview",
            "WEBHOOK_ADMIN_SECRET" to "$secret-webhook-admin",
            "EDGE_ORIGIN_SECRET" to "$secret-edge",
            "SEAM_WEBHOOK_SHARED_SECRET" to "$secret-webhook-shared",
        )
        val rendered = readConfig { env[it] }.config.toString()

        assertRedacted(rendered)
        assertContains(rendered, "db.example.com")
        assertContains(rendered, "client-id")
    }

    @Test
    fun `FileStorageConfig hides both keys`() {
        val rendered = FileStorageConfig(
            endpoint = "https://account.r2.cloudflarestorage.com",
            bucket = "seam-files",
            region = "auto",
            accessKeyId = "SEEDED-ACCESS-KEY-ID",
            secretAccessKey = secret,
        ).toString()

        assertRedacted(rendered, "SEEDED-ACCESS-KEY-ID")
        assertContains(rendered, "seam-files")
    }

    @Test
    fun `MicrosoftAccessTokenResponse hides both tokens`() {
        val rendered = MicrosoftAccessTokenResponse(
            tokenType = "Bearer",
            scope = "XboxLive.signin",
            expiresIn = 3600,
            extExpiresIn = 3600,
            accessToken = secret,
            idToken = "SEEDED-ID-TOKEN",
        ).toString()

        assertRedacted(rendered, "SEEDED-ID-TOKEN")
        // Non-secret fields stay, or the redaction has cost us the debuggability it was meant to keep.
        assertContains(rendered, "Bearer")
    }

    @Test
    fun `XboxTokenResponse hides the token and the user hash`() {
        val rendered = XboxTokenResponse(
            issueInstant = "2026-08-15T00:00:00Z",
            notAfter = "2026-08-16T00:00:00Z",
            token = secret,
            displayClaims = DisplayClaims(listOf(Uhs("SEEDED-USER-HASH"))),
        ).toString()

        // The user hash is nested inside DisplayClaims -> Uhs, so this also proves the nested
        // type's own toString() is doing its job.
        assertRedacted(rendered, "SEEDED-USER-HASH")
        assertContains(rendered, "2026-08-15T00:00:00Z")
    }

    @Test
    fun `ImportCaveats hides the design's note and the world's name`() {
        val rendered = app.mcorg.pipeline.project.ImportCaveats(
            worldName = "SEEDED-WORLD-NAME",
            changesOn = app.mcorg.domain.model.minecraft.MinecraftVersion.Release(1, 20, 4),
            note = secret,
            excludedDupes = "blocks",
        ).toString()

        assertRedacted(rendered, "SEEDED-WORLD-NAME")
        assertContains(rendered, "1.20.4")
    }

    @Test
    fun `Uhs hides the user hash on its own`() {
        assertRedacted(Uhs(secret).toString())
    }

    @Test
    fun `MinecraftTokenResponse hides the access token but keeps the username`() {
        val rendered = MinecraftTokenResponse(
            username = "TestPlayer",
            accessToken = secret,
            expiresIn = 86400,
            tokenType = "Bearer",
        ).toString()

        assertRedacted(rendered)
        assertContains(rendered, "TestPlayer")
    }

    @Test
    fun `TokenData hides both the token and its hash`() {
        assertRedacted(TokenData(token = secret, hash = "SEEDED-HASH").toString(), "SEEDED-HASH")
    }

    @Test
    fun `WebhookSubscription hides the signing secret but keeps the callback url`() {
        val rendered = WebhookSubscription(
            id = 1,
            worldId = 2,
            callbackUrl = "https://example.com/hook",
            secret = secret,
            eventFilter = listOf("*"),
            active = true,
            consecutiveFailures = 0,
        ).toString()

        assertRedacted(rendered)
        assertContains(rendered, "https://example.com/hook")
    }

    @Test
    fun `DueDelivery hides the secret and the payload`() {
        val rendered = DueDelivery(
            id = 1L,
            subscriptionId = 2,
            callbackUrl = "https://example.com/hook",
            secret = secret,
            eventType = "project_created",
            payload = """{"project_name":"SEEDED-PROJECT-NAME"}""",
            attempts = 0,
        ).toString()

        // The payload is a serialised SeamEvent — user-authored content, not a credential, but
        // covered by the same rule (documentation/logging.md).
        assertRedacted(rendered, "SEEDED-PROJECT-NAME")
        assertContains(rendered, "project_created")
    }

    @Test
    fun `CreateWebhookSubscriptionInput hides the secret`() {
        val rendered = CreateWebhookSubscriptionInput(
            worldId = 1,
            callbackUrl = "https://example.com/hook",
            secret = secret,
            eventFilterJson = """["*"]""",
            metadataJson = "{}",
        ).toString()

        assertRedacted(rendered)
    }

    @Test
    fun `HttpError hides the upstream body`() {
        // The case that was already load-bearing: cli/IngestServerFiles interpolates this type
        // into a log line.
        val rendered = AppFailure.ApiError.HttpError(
            statusCode = 400,
            body = """{"error":"invalid_grant","error_description":"$secret"}""",
        ).toString()

        assertFalse(rendered.contains(secret), "upstream body survived toString(): $rendered")
        assertFalse(rendered.contains("invalid_grant"), "upstream body survived toString(): $rendered")
        assertContains(rendered, "400")
    }

    @Test
    fun `HttpError with no body renders zero length rather than null`() {
        assertContains(AppFailure.ApiError.HttpError(statusCode = 500).toString(), "<0 chars>")
    }

    @Test
    fun `MintedReporterToken hides the token but keeps the row`() {
        // MCO-531. This type exists for exactly one HTTP response — the mint that created it — and
        // carries the only plaintext copy of a credential that will live in a server's config file.
        val rendered = MintedReporterToken(
            row = ReporterTokenRow(
                id = 7,
                worldId = 3,
                name = "Mac Mini",
                createdByName = "Even",
                createdAt = Instant.parse("2026-09-08T07:30:00Z"),
                lastUsedAt = null,
                reporterVersion = null,
                expiresAt = Instant.parse("2026-12-07T07:30:00Z"),
            ),
            token = secret,
        ).toString()

        assertRedacted(rendered)
        // The row is the debuggable half and should survive.
        assertContains(rendered, "Mac Mini")
    }

    @Test
    fun `ConvertTokenError hides the claim value but keeps the code and claim name`() {
        // MCO-423. ErrorBoundary logs this at INFO, and incorrectClaim's value is read from a token
        // the client sent.
        val rendered = AppFailure.AuthError.ConvertTokenError.incorrectClaim("iss", secret).toString()

        assertRedacted(rendered)
        assertContains(rendered, "incorrect_claim")
        assertContains(rendered, "iss")
    }

    @Test
    fun `ConvertTokenError for a missing claim still names the claim`() {
        val rendered = AppFailure.AuthError.ConvertTokenError.missingClaim("minecraft_uuid").toString()

        assertContains(rendered, "missing_claim")
        assertContains(rendered, "minecraft_uuid")
    }

    @Test
    fun `FileError hides the filename but keeps the step`() {
        // MCO-423. The field exists to hold an uploaded schematic name: user-authored content.
        @Suppress("UNCHECKED_CAST")
        val rendered = AppFailure.FileError(
            app.mcorg.storage.StoreFileStep::class.java as Class<app.mcorg.pipeline.Step<*, *, *>>,
            filename = secret,
        ).toString()

        assertRedacted(rendered)
        assertContains(rendered, "StoreFileStep")
    }

    @Test
    fun `IllegalConfigurationError keeps its reason, which is ours to write`() {
        // MCO-423, deliberately not redacted: every reason is a message we wrote plus an operator's
        // own environment value, and it is the whole of IngestServerFiles' failure line. If a
        // reason ever starts carrying user-authored content, this is the test to flip.
        val rendered = AppFailure.IllegalConfigurationError("INGEST_VERSIONS names 9.9").toString()

        assertContains(rendered, "INGEST_VERSIONS names 9.9")
    }

    @Test
    fun `ChecksumMismatch keeps both hashes`() {
        // MCO-423, deliberately not redacted: SHA-1s of a public Mojang jar, and the only clue to
        // which download went wrong.
        val rendered = AppFailure.ApiError.ChecksumMismatch(expected = "aaa111", actual = "bbb222").toString()

        assertContains(rendered, "aaa111")
        assertContains(rendered, "bbb222")
    }

    @Test
    fun `ReportFileInput hides the reporter's contact`() {
        val rendered = app.mcorg.storage.ReportFileInput(
            fileId = java.util.UUID.randomUUID(),
            reason = app.mcorg.storage.FileReportReason.OTHER,
            contact = secret,
            reporterUserId = null,
        ).toString()
        assertRedacted(rendered)
        assertTrue(rendered.contains("OTHER"), rendered)
    }

    @Test
    fun `OpenFileReport hides the reporter's contact`() {
        val file = app.mcorg.storage.StoredFile(
            id = java.util.UUID.randomUUID(), ownerId = 1, kind = app.mcorg.storage.FileKind.IMAGE,
            contentType = "image/png", sizeBytes = 1, sha256 = "0".repeat(64),
            createdAt = java.time.Instant.EPOCH, status = app.mcorg.storage.FileStatus.HIDDEN,
        )
        assertRedacted(
            app.mcorg.storage.OpenFileReport(
                id = 1, file = file, reason = app.mcorg.storage.FileReportReason.OTHER,
                contact = secret, reporterUsername = null, createdAt = java.time.Instant.EPOCH,
            ).toString()
        )
    }

    @Test
    fun `a source report hides the note the player typed (MCO-249)`() {
        val snapshot = app.mcorg.pipeline.resources.SourceReportSnapshot(
            minecraftVersion = "1.21", targetItemId = "minecraft:lantern", itemId = "minecraft:lantern",
            itemName = "Lantern", nodeStatus = "RAW_GATHER", chosenSource = null,
            chosenBy = app.mcorg.pipeline.resources.SourceChosenBy.PLANNER,
            alternatives = "", overrides = "None", costBreakdown = null,
        )
        val input = app.mcorg.pipeline.resources.SaveSourceReportInput(
            1, 2, 3, app.mcorg.pipeline.resources.SourceReportKind.OTHER, secret, snapshot,
        ).toString()
        assertRedacted(input)
        assertTrue(input.contains("minecraft:lantern"), input)

        val entry = app.mcorg.pipeline.resources.SourceReportEntry(
            id = 1, kind = app.mcorg.pipeline.resources.SourceReportKind.OTHER, note = secret,
            chosenBy = app.mcorg.pipeline.resources.SourceChosenBy.PLANNER, reporterUsername = null,
            worldId = 1, projectId = 2, projectName = null, reportedAt = java.time.Instant.EPOCH,
        )
        assertRedacted(entry.toString())
        assertRedacted(
            app.mcorg.pipeline.resources.SourceReportGroup(
                "1.21", "minecraft:lantern", "Lantern", "RAW_GATHER", null, "", "None", null, listOf(entry),
            ).toString()
        )
    }

    @Test
    fun `a design image's caption and way are hidden (MCO-843)`() {
        val stored = app.mcorg.storage.StoredFile(
            java.util.UUID.randomUUID(), 2, app.mcorg.storage.FileKind.IMAGE, "image/jpeg", 3, "0".repeat(64),
            java.time.Instant.EPOCH, app.mcorg.storage.FileStatus.OFFERED,
        )
        val image = app.mcorg.pipeline.idea.images.DesignImage(1, 0, stored, 10, 10, stored, caption = secret, wayName = "$secret-way")
        assertRedacted(image.toString(), "$secret-way")
        assertRedacted(
            app.mcorg.pipeline.idea.images.SetDesignImageDetailsStep.Details(1, secret, "$secret-way").toString(),
            "$secret-way",
        )
    }

    @Test
    fun `a design's file names and source link are hidden (MCO-455)`() {
        val id = java.util.UUID.randomUUID()
        val file = app.mcorg.pipeline.idea.schematics.DesignFormFile(id, secret, variant = "$secret-variant")
        assertRedacted(file.toString(), "$secret-variant")
        assertRedacted(app.mcorg.pipeline.idea.schematics.DroppedSchematic(secret, ByteArray(3)).toString())
        assertRedacted(
            app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsInput(1, 2, listOf(file), "https://$secret", filesAtSource = false).toString()
        )
        val stored = app.mcorg.storage.StoredFile(
            id, 2, app.mcorg.storage.FileKind.LITEMATIC, "application/octet-stream", 3, "0".repeat(64),
            java.time.Instant.EPOCH, app.mcorg.storage.FileStatus.OFFERED,
        )
        val schematic = app.mcorg.pipeline.idea.schematics.DesignSchematic(stored, secret, null)
        assertRedacted(schematic.toString())
        assertRedacted(
            app.mcorg.pipeline.idea.schematics.DesignSchematics(listOf(schematic), "https://$secret", false, "creator").toString()
        )
    }
}
