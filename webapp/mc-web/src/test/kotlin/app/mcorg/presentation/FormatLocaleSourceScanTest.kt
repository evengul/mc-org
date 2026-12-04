package app.mcorg.presentation

import app.mcorg.presentation.templated.dsl.formatPlainCount
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Numbers on a page read the same whatever machine renders them. `"%,d".format(n)` uses the
 * JVM's default locale: on a Norwegian machine 1728 becomes "1 728" and 4.5 becomes "4,5", so
 * the copy depended on where the server happened to run. Every format call under `src/main`
 * (the CLI excepted: it prints to its own terminal) names its locale, the way dates already
 * name `Locale.ENGLISH`.
 */
class FormatLocaleSourceScanTest {

    /**
     * A one-line string literal followed by `.format(`. It does not see raw `"""…"""` strings, a
     * literal and `.format(` split across lines, a pattern held in a val, or `String.format`; none
     * exists in `src/main` today, and a new one should be written in the form this sees.
     */
    private val formatCall =Regex(""""[^"\r\n]*%[^"\r\n]*"\.format\(\s*([^\s,)]*)""")

    @Test
    fun `every format call in src main names its locale`() {
        val root = sourceRoot()
        val offences = mutableListOf<String>()
        var calls = 0
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (relative.startsWith("app/mcorg/cli/")) return@forEach
            val text = file.readText()
            for (match in formatCall.findAll(text)) {
                calls++
                if (!match.groupValues[1].contains("Locale.")) {
                    val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                    offences += "$relative:$line"
                }
            }
        }
        assertTrue(calls > 0, "the scan matched no format calls at all; the pattern is broken")
        if (offences.isNotEmpty()) {
            fail("format calls without a locale (pass Locale.ROOT):\n" + offences.joinToString("\n"))
        }
    }

    @Test
    fun `a count reads with comma grouping under a Norwegian default locale`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("nb-NO"))
            assertEquals("1,728", formatPlainCount(1728))
        } finally {
            Locale.setDefault(before)
        }
    }

    private fun sourceRoot(): File {
        var dir: File? = File(javaClass.protectionDomain.codeSource.location.toURI())
        while (dir != null) {
            val candidate = File(dir, "src/main/kotlin")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        fail("could not find src/main/kotlin above the test classes directory")
    }
}
