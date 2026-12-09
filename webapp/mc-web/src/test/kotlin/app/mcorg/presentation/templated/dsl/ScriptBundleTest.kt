package app.mcorg.presentation.templated.dsl

import app.mcorg.presentation.OnSuccess
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The invariants that make one script bundle safe (MCO-547), each replacing a silent failure the
 * per-page `scripts = listOf(...)` had: a file nobody linked, a global defined by two files with
 * the later one winning, a page rendering markup whose behaviour lived in a script it did not load.
 */
class ScriptBundleTest {

    private val scriptsDir: File by lazy {
        val url = javaClass.getResource(ScriptBundle.dir) ?: error("${ScriptBundle.dir} is not on the classpath")
        assertEquals("file", url.protocol, "expected the scripts directory on disk, not in a jar")
        File(url.toURI())
    }

    private val sourceRoot: File by lazy {
        val classes = File(javaClass.protectionDomain.codeSource.location.toURI())
        generateSequence(classes) { it.parentFile }
            .map { File(it, "src/main/kotlin") }
            .first { it.isDirectory }
    }

    @Test
    fun `the list is exactly the scripts on disk`() {
        val onDisk = scriptsDir.listFiles()!!.filter { it.extension == "js" }.map { it.nameWithoutExtension }.toSet()
        val listed = ScriptBundle.files.toSet()
        assertEquals(emptySet(), onDisk - listed, "scripts on disk that no page can ever run — add them to ScriptBundle, or delete them")
        assertEquals(emptySet(), listed - onDisk, "ScriptBundle lists scripts that do not exist")
        assertEquals(ScriptBundle.files.sorted(), ScriptBundle.files, "scripts are out of order; the order is alphabetical because it does not matter")
    }

    @Test
    fun `the bundle carries every script, each in its own IIFE, under a content hash`() {
        val bundle = ScriptBundle.build()
        var at = -1
        for (file in ScriptBundle.files) {
            val marker = bundle.content.indexOf("/* ==== $file.js ==== */\n(function () {\n")
            assertTrue(marker > at, "$file.js is missing from the bundle, unwrapped, or out of order")
            at = marker
        }
        assertTrue(Regex("[0-9a-f]{12}").matches(bundle.version), bundle.version)
        assertEquals("/static/seam.${bundle.version}.js", bundle.href)
        assertEquals("abc123", ScriptBundle.versionOf("/static/seam.abc123.js"))
        assertNull(ScriptBundle.versionOf("/static/seam.abc123.css"), "a stylesheet URL is not this bundle's")
        assertNull(StylesheetBundle.versionOf("/static/seam.abc123.js"), "and the other way round")
    }

    /**
     * A file exposes behaviour by assigning to `window`; wrapped in its own IIFE, nothing else
     * escapes. So two files assigning the same name is the only way one can clobber another —
     * which is exactly how `selectSearchedItem` used to be defined three times.
     */
    @Test
    fun `no window global is defined in two scripts`() {
        val assignment = Regex("""window\.([A-Za-z_]\w*)\s*=\s*(?:function|\()""")
        val definedIn = mutableMapOf<String, MutableSet<String>>()
        for (file in ScriptBundle.files) {
            for (m in assignment.findAll(File(scriptsDir, "$file.js").readText())) {
                definedIn.getOrPut(m.groupValues[1]) { mutableSetOf() }.add(file)
            }
        }
        val clashes = definedIn.filterValues { it.size > 1 }
        assertTrue(clashes.isEmpty(), "A global defined by two scripts keeps only the later one:\n" +
            clashes.entries.joinToString("\n") { (name, files) -> "  window.$name: ${files.sorted()}" })
        assertEquals(setOf("item-search"), definedIn["selectSearchedItem"]?.toSet(), "selectSearchedItem is item-search.js's alone")
    }

    /** Every Kotlin source. The design form was exempt until MCO-549; nothing is now. */
    private fun templates(): List<Pair<String, String>> = sourceRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { it.relativeTo(sourceRoot).invariantSeparatorsPath to it.readText() }
        .toList()

    // Comments name hooks and attributes too (dom-actions.js's vocabulary, HTTP.kt's CSP notes),
    // and naming is not emitting or reading. Whole-line `//` only, so a URL's `//` survives.
    private val blockComment = Regex("""/\*[\s\S]*?\*/""")
    private val lineComment = Regex("""(?m)^\s*//.*$""")
    private fun String.withoutComments() = replace(blockComment, "").replace(lineComment, "")

    /**
     * MCO-789, for MCO-415's CSP: without 'unsafe-inline' the browser runs none of these, and
     * nothing on the server or in CI would notice. A behaviour is a `data-` hook and a listener.
     *
     * MCO-790 added the two htmx evaluates: an `hx-on:*` attribute and a `js:` (or `javascript:`)
     * value. `htmx-no-eval.js` refuses both in the browser; this catches them before that. After a
     * request, use `hxOnSuccess(OnSuccess...)`.
     */
    @Test
    fun `no template carries inline JavaScript`() {
        val inline = mapOf(
            "an on* attribute" to Regex("""attributes\["on[a-z]+"]"""),
            "a kotlinx on* property" to Regex("""\bon[A-Z]\w*\s*=\s*""""),
            // The property above with a computed value (`onClick = addMapRowScript(id)`) never
            // matched; its import always does. Not `on[A-Z]\w* =` alone: `onSuccess = …` is a lambda.
            "a kotlinx on* property's import" to Regex("""import kotlinx\.html\.on[A-Z]"""),
            // A `script { src = … }` is fine; a body (`unsafe { }` or `+"…"`) is not, with or without arguments.
            "an inline script body" to Regex("""\bscript\s*(\([^)]*\))?\s*\{\s*(unsafe\b|\+)"""),
            "an hx-on attribute" to Regex(""""(data-)?hx-on[:-]"""),
            "a js: value for htmx to evaluate" to Regex(""""(js|javascript):"""),
        )
        val offenders = templates().map { (path, text) -> path to text.withoutComments() }.flatMap { (path, text) ->
            inline.filterValues { it.containsMatchIn(text) }.keys.map { "  $path: $it" }
        }
        assertTrue(offenders.isEmpty(), "Inline JavaScript does not run under the CSP; use a data- hook and a listener in the bundle (dom-actions.js):\n" + offenders.joinToString("\n"))
    }

    /**
     * Every `data-` hook a template emits is read by something: a script in the bundle (by name, or
     * through `dataset`), or a stylesheet. A hook nothing reads is a behaviour that silently does
     * nothing — the state an inline handler moved into the bundle is in if its listener is missed.
     */
    @Test
    fun `every data- hook a template emits is read by the bundle`() {
        val scripts = ScriptBundle.files.joinToString("\n") { File(scriptsDir, "$it.js").readText() }.withoutComments()
        val styles = StylesheetBundle.build().content.replace(blockComment, "")
        val emitted = templates()
            .flatMap { (path, text) -> Regex(""""(data-[a-z0-9]+(?:-[a-z0-9]+)*)"""").findAll(text).map { it.groupValues[1] to path } }
            .groupBy({ it.first }, { it.second })
        assertTrue(emitted.keys.containsAll(listOf("data-open-dialog", "data-close-dialog", "data-close-after")), "the scan found none of the shared hooks: ${emitted.keys}")
        val unread = emitted.filterKeys { name ->
            val camel = name.removePrefix("data-").replace(Regex("-([a-z0-9])")) { it.groupValues[1].uppercase() }
            name !in scripts && "dataset.$camel" !in scripts && name !in styles
        }
        assertTrue(unread.isEmpty(), "data- hooks no script or stylesheet reads:\n" +
            unread.entries.joinToString("\n") { (name, paths) -> "  $name (${paths.distinct().joinToString()})" })
    }

    /**
     * Every action `hxOnSuccess` can emit has its entry in dom-actions.js's `ON_SUCCESS`. A token
     * without one does nothing but log, and is not a `data-` attribute, so the hook test above
     * cannot see it.
     */
    @Test
    fun `every on-success token has an action in dom-actions`() {
        val domActions = File(scriptsDir, "dom-actions.js").readText().withoutComments()
        val map = Regex("""const ON_SUCCESS = \{([\s\S]*?)\n};""").find(domActions)?.groupValues?.get(1)
            ?: error("dom-actions.js has no ON_SUCCESS map")
        val handled = Regex("""(?m)^\s*'([a-z-]+)':""").findAll(map).map { it.groupValues[1] }.toSet()
        assertEquals(OnSuccess.tokens.toSet(), handled, "hx.kt's OnSuccess and dom-actions.js's ON_SUCCESS name different actions")
    }

    /** The regression path itself: a template linking a script by hand, beside the bundle. */
    @Test
    fun `no template links a script by hand`() {
        val offenders = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "ScriptBundle.kt" }
            .filter { it.readText().contains("\"${ScriptBundle.dir}/") }
            .map { it.relativeTo(sourceRoot).path }
            .toList()
        assertTrue(offenders.isEmpty(), "Every script is already in the bundle:\n" + offenders.joinToString("\n") { "  $it" })
    }

    /**
     * Every item search is an [itemSearchField], so each looks the same and has the same clear
     * button: no template wires `/items/search` by hand. And every host of one renders the hooks
     * the one `selectSearchedItem` resolves from, so a result click writes somewhere; the two
     * panels in resource-panel.js intercept their own clicks in the capture phase and are exempt.
     */
    @Test
    fun `every item search is an itemSearchField with the class hooks selectSearchedItem resolves`() {
        val sources = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "ItemSearchField.kt" }
            .map { it.relativeTo(sourceRoot).path to it.readText() }
            .toList()

        val wiresSearch = listOf("hx-get\"] = \"/items/search\"", "hxGet(\"/items/search\")")
        val byHand = sources.filter { (_, text) -> wiresSearch.any { text.contains(it) } }.map { it.first }
        assertTrue(byHand.isEmpty(), "These wire an item search by hand instead of itemSearchField:\n" + byHand.joinToString("\n") { "  $it" })

        val hosts = sources.filter { (_, text) -> text.contains("itemSearchField(") }
        assertEquals(5, hosts.size, "expected the draft form, the farm modal, the add-resource form and the two panels: ${hosts.map { it.first }}")
        val missing = hosts.filter { (path, text) ->
            val intercepted = path.endsWith("ProductionPanel.kt") || path.endsWith("ResourceDetailPanel.kt")
            // The input's class is itemSearchField's default unless the host overrides it.
            !intercepted && !(text.contains("item-search-combo") && !text.contains("inputClasses") && text.contains("item-search-selected-id"))
        }.map { it.first }
        assertTrue(missing.isEmpty(), "These render an item search without the hooks item-search.js needs:\n" + missing.joinToString("\n") { "  $it" })
    }

    /**
     * With script on, the `<noscript>` meta refresh is inert, so a forward the script refuses leaves
     * the player on "Signing you in…" for good (MCO-772). The script allows only the chain's path,
     * which it has to spell itself.
     */
    @Test
    fun `the sign-in forward follows the chain's path`() {
        val script = File(scriptsDir, "sign-in-forward.js").readText()
        assertTrue(
            "'${app.mcorg.pipeline.auth.MICROSOFT_COMPLETE_PATH}'" in script,
            "sign-in-forward.js must allow MICROSOFT_COMPLETE_PATH, or every sign-in stops on the pass-through page",
        )
    }
}
