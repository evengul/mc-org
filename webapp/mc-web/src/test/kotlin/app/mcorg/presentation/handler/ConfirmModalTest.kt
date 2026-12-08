package app.mcorg.presentation.handler

import app.mcorg.presentation.templated.dsl.CONFIRM_MODAL_ID
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertTrue

/**
 * Validates that confirmModal() renders with all 10 element IDs expected by
 * confirmation-modal.js. Any drift in IDs silently breaks all delete flows in production,
 * so this test guards the JS contract after the port from the legacy common/modal location.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ConfirmModalTest {

    @Test
    fun `confirmModal renders all 10 element IDs required by confirmation-modal js`() {
        testApplication {
            routing {
                get("/test-modal") {
                    call.respondHtml(pageShell {})
                }
            }

            val response = client.get("/test-modal")
            assertEquals(HttpStatusCode.OK, response.status)

            val body = response.bodyAsText()

            // The dialog itself
            assertContains(body, "id=\"$CONFIRM_MODAL_ID\"",
                message = "dialog#confirm-modal must be present")

            // Title
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-title\"",
                message = "#confirm-modal-title must be present")

            // Description
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-description\"",
                message = "#confirm-modal-description must be present")

            // Warning
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-warning\"",
                message = "#confirm-modal-warning must be present")

            // Input container (initially hidden via is-hidden class)
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-input-container\"",
                message = "#confirm-modal-input-container must be present")

            // Input label
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-input-label\"",
                message = "#confirm-modal-input-label must be present")

            // Input field
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-input\"",
                message = "#confirm-modal-input must be present")

            // Confirm button (disabled by default)
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-confirm-btn\"",
                message = "#confirm-modal-confirm-btn must be present")

            // Cancel button, whose label the trigger can set ("Keep invitation")
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-cancel-btn\"",
                message = "#confirm-modal-cancel-btn must be present")

            // MCO-615: no default verb. The confirm button is empty until a trigger names it.
            assertTrue(Regex("""id="$CONFIRM_MODAL_ID-confirm-btn"[^>]*></button>""").containsMatchIn(body),
                "the confirm button carries no label of its own")

            // Validation error (initially hidden via is-hidden class)
            assertContains(body, "id=\"$CONFIRM_MODAL_ID-validation-error\"",
                message = "#confirm-modal-validation-error must be present")

            // Verify is-hidden class is used instead of inline style display:none
            assertContains(body, "is-hidden",
                message = "is-hidden class must be used instead of inline style display:none")
        }
    }
}
