package app.mcorg.presentation

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * MCO-615: every confirmation goes through the app's dialog, never the browser's.
 *
 * htmx 4 raises `htmx:confirm` only for an element carrying `hx-confirm` (measured), so the
 * attribute stays — but only `hxConfirm` in `hx.kt` may write it, because only `hxConfirm` also
 * writes the `data-confirm*` attributes that make `confirmation-modal.js` take the event over. An
 * `hx-confirm` written by hand falls through to `window.confirm()`, which is what the issue removed.
 */
class ConfirmSourceScanTest {

    /**
     * Path relative to `src/main/kotlin` → why it may still write `hx-confirm` by hand. The idea
     * surfaces moved to the Idea System Overhaul (decided 2026-11-27); MCO-640 rewrites this page.
     */
    private val allowedHxConfirm = mapOf(
        "app/mcorg/presentation/hx.kt" to "hxConfirm itself",
        "app/mcorg/presentation/templated/idea/DraftListPage.kt" to "Discard / Cancel editing: MCO-640",
    )

    @Test
    fun `hx-confirm is written only by hxConfirm`() {
        val offenders = mainRoot("kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { "\"hx-confirm\"" in it.readText() }
            .map { it.relativeTo(mainRoot("kotlin")).invariantSeparatorsPath }
            .filterNot { it in allowedHxConfirm }
            .toList()
        assertEquals(emptyList(), offenders, "write hx-confirm through hxConfirm (hx.kt), not by hand")
    }

    @Test
    fun `no script calls the browser's confirm`() {
        val scripts = File(mainRoot("resources"), "static/scripts")
        val offenders = scripts.walkTopDown()
            .filter { it.isFile && it.extension == "js" }
            .filter { Regex("""window\.confirm\(|(^|[^\w.])confirm\(""").containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals(emptyList(), offenders, "use hxConfirm and the confirm dialog, not window.confirm()")
    }

    private fun mainRoot(kind: String): File {
        var dir: File? = File(javaClass.protectionDomain.codeSource.location.toURI())
        while (dir != null) {
            val candidate = File(dir, "src/main/$kind")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        fail("could not find src/main/$kind above the test classes directory")
    }
}
