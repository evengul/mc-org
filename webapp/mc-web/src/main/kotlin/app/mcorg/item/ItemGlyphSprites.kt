package app.mcorg.item

import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.util.Locale

/**
 * The 74 glyph drawings, read once from `static/icons/items/` on the classpath.
 *
 * A glyph is drawn with `<use>` into [sprite], never as `<img src>`: an SVG loaded through `<img>`
 * is an isolated document and cannot inherit `currentColor`, and inheriting the surrounding colour
 * is the entire tint mechanism. `<use>` content does inherit it. Item glyphs are drawn hundreds of
 * times per page, so they share one sprite; [app.mcorg.presentation.templated.dsl.lucideSvg]
 * icons appear a few times each and stay inline.
 *
 * The files are also served as static assets, so anything that wants a plain URL still has one.
 */
object ItemGlyphSprites {

    private val logger = LoggerFactory.getLogger(ItemGlyphSprites::class.java)

    private const val DIR = "/static/icons/items"

    /** Inner markup of each glyph, keyed by glyph name — the outer `<svg>` wrapper removed. */
    private val bodies: Map<String, String> by lazy {
        ItemGlyph.ALL.mapNotNull { glyph ->
            val body = load(glyph.name)
            if (body == null) {
                logger.error("Item glyph '{}' has no SVG at {}/{}.svg", glyph.name, DIR, glyph.name)
                null
            } else {
                glyph.name to body
            }
        }.toMap()
    }

    private fun load(name: String): String? {
        val raw = javaClass.getResourceAsStream("$DIR/$name.svg")
            ?.bufferedReader()?.use { it.readText() }
            ?: return null
        // Keep only what sits between the outer <svg …> and </svg>; the wrapper is re-emitted per
        // call site with its own sizing and classes.
        val open = raw.indexOf('>')
        val close = raw.lastIndexOf("</svg>")
        if (open < 0 || close <= open) {
            logger.error("Item glyph '{}' is not a well-formed SVG document", name)
            return null
        }
        return raw.substring(open + 1, close).trim()
    }

    /** Inner markup for [name], or null when no such glyph is bundled. */
    fun body(name: String): String? = bodies[name]

    /**
     * The symbol drawn when no rule covers an id. Deliberately reads as *missing*, a crossed box,
     * rather than as a plausible generic item; see `itemGlyph`.
     */
    const val UNMAPPED = "unmapped"

    private const val UNMAPPED_BODY = """<path d="M8 8h32v32H8z"/><path d="m8 8 32 32M40 8 8 40"/>"""

    class Sprite(val content: String, val version: String, val href: String)

    /**
     * Every glyph as a `<symbol>` in one SVG document, which a glyph on the page draws with
     * `<use href="…#name">` (MCO-655).
     *
     * A 554-material plan drew 644 glyphs inline, 205 KB of the page's 724, from 73 drawings. The
     * sprite is 12 KB, fetched once and held for a year under its content hash, the same way as
     * the stylesheet and script bundles. Tinting still works: a `<use>`'s content inherits
     * `color`, `stroke` and `fill` from the `<svg>` it sits in, which is all `currentColor` needs.
     * The paint the drawings share sits on `.item-glyph` in item-glyph.css, not here, so a symbol
     * carries only its own geometry and the few exceptions to that paint.
     *
     * Always memoised, unlike the asset bundles in `LOCAL`: every glyph on a page asks for [href],
     * and the drawings are classpath resources that do not change under a running JVM.
     */
    val sprite: Sprite by lazy {
        val symbols = bodies + (UNMAPPED to UNMAPPED_BODY)
        val content = buildString {
            append("""<svg xmlns="http://www.w3.org/2000/svg">""")
            symbols.toSortedMap().forEach { (name, body) ->
                append("""<symbol id="""").append(name).append("""" viewBox="0 0 48 48">""")
                append(body)
                append("</symbol>")
            }
            append("</svg>")
        }
        val version = MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
            .take(12)
        Sprite(content, version, "$HREF_PREFIX$version.svg")
    }

    /** The URL a glyph's `<use>` points at for [name]. */
    fun symbolHref(name: String): String = "${sprite.href}#$name"

    /** The version a sprite URL names, or null when [path] is not one. Any version serves the current sprite. */
    fun versionOf(path: String): String? {
        if (!path.startsWith(HREF_PREFIX) || !path.endsWith(".svg")) return null
        return path.removePrefix(HREF_PREFIX).removeSuffix(".svg").takeIf { it.isNotEmpty() }
    }

    /** Shared with the stylesheet and script bundles: the routes and the caching rule key off it. */
    private const val HREF_PREFIX = "/static/seam."

    /** Glyph names that actually loaded. */
    fun names(): Set<String> = bodies.keys

    /**
     * Filenames present in the sprite directory, for the test that catches an SVG no rule can ever
     * select. Returns null when the resources are inside a jar, where a directory cannot be listed
     * — tests and local runs read from a directory, which is where the check matters.
     */
    fun filesOnDisk(): List<String>? {
        val url = javaClass.getResource(DIR) ?: return null
        if (url.protocol != "file") return null
        return java.io.File(url.toURI()).listFiles()
            ?.filter { it.name.endsWith(".svg") }
            ?.map { it.name.removeSuffix(".svg") }
            ?.sorted()
    }
}
