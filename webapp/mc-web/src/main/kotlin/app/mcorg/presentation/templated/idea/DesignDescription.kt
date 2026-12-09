package app.mcorg.presentation.templated.idea

import kotlinx.html.FlowContent
import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.a
import kotlinx.html.br
import kotlinx.html.div
import kotlinx.html.em
import kotlinx.html.h3
import kotlinx.html.h4
import kotlinx.html.li
import kotlinx.html.ol
import kotlinx.html.p
import kotlinx.html.strong
import kotlinx.html.ul
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.autolink.AutolinkType
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser

/**
 * A design's description, rendered as a small subset of Markdown (MCO-839), so a post from an
 * archive can be pasted nearly as it was written: paragraphs, a single line break kept as one,
 * bullet and numbered lists, `**bold**`, `*italic*`, `##`/`###` headings and http(s) links.
 *
 * CommonMark only parses. The HTML comes from our own walk over its tree, into kotlinx.html, so
 * every piece of text goes through kotlinx.html's escaping and nothing reaches the page as markup.
 * Any node the walk does not know is shown as its text. That is what makes raw HTML inert: the
 * parser hands `<script>` over as an [HtmlInline] node, and it is printed as the characters it is.
 *
 * The block parsers are cut down to headings and lists. A pasted post indented by four spaces would
 * otherwise turn into a code block, and a `>` into a quote.
 */
private val parser: Parser = Parser.builder()
    .enabledBlockTypes(setOf(Heading::class.java, ListBlock::class.java))
    // URLs only: an email address stays text, since a mailto: link is not one we make.
    .extensions(listOf(AutolinkExtension.builder().linkTypes(AutolinkType.URL).build()))
    .build()

/** The text is user content on our domain: we don't vouch for where its links lead. */
private const val LINK_REL = "ugc nofollow noopener"

fun FlowContent.designDescription(text: String) {
    val document = parser.parse(preprocess(text))
    div("design-description") {
        children(document).forEach { block(it) }
    }
}

/**
 * Two adjustments for posts written for Discord rather than for CommonMark.
 *
 * A list ends at the first unindented line that is not an item. CommonMark lets an item's last
 * line run on into the next one ("lazy continuation"), so a post pasted as `Positives:` / `- Cheap`
 * / `Negatives:` / `- Loud`, with no blank lines, would put "Negatives:" inside the last positive,
 * and its items in the same list. Archive posts are written that way often enough that a blank line
 * is put in for them. A line indented under an item still continues it.
 *
 * A separator line is escaped, so it shows as the characters it is.
 */
internal fun preprocess(text: String): String {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val out = ArrayList<String>(lines.size + 4)
    var inList = false
    for (raw in lines) {
        // Unescaped, `---` turns the line above it into a heading, and `- - -` is a list of lists.
        val line = if (SEPARATOR.matches(raw)) raw.replaceFirst(Regex("""[-*_]"""), """\\$0""") else raw
        when {
            line.isBlank() -> inList = false
            LIST_ITEM.matches(line) -> inList = true
            inList && !line.first().isWhitespace() -> {
                out += ""
                inList = false
            }
        }
        out += line
    }
    return out.joinToString("\n")
}

private val SEPARATOR = Regex("""^ {0,3}([-*_])(\s*\1){2,}\s*$""")

private val LIST_ITEM = Regex("""^ {0,3}([-*+]|\d{1,9}[.)])(\s.*)?$""")

private fun FlowContent.block(node: Node) {
    when (node) {
        is Paragraph -> p { inlines(node) }
        is Heading ->
            // The page's own sections are h2, so a `##` in the description is an h3. A `#` is
            // clamped up to it rather than competing with the design's name, and anything below
            // `###` down to h4.
            if (node.level <= 2) {
                h3("design-description__heading") { inlines(node) }
            } else {
                h4("design-description__heading design-description__heading--minor") { inlines(node) }
            }
        is BulletList -> ul("design-description__list") {
            children(node).forEach { child -> li { item(child, node.isTight) } }
        }
        is OrderedList -> ol("design-description__list") {
            node.markerStartNumber?.takeIf { it != 1 }?.let { attributes["start"] = it.toString() }
            children(node).forEach { child -> li { item(child, node.isTight) } }
        }
        else -> p { inlines(node) }
    }
}

/** A list's children are all [ListItem]s; anything else is still shown, as a block of its own. */
private fun FlowContent.item(node: Node, tight: Boolean) {
    if (node !is ListItem) return block(node)
    children(node).forEach { child ->
        // A tight list's items hold their text in a paragraph the HTML leaves out.
        if (tight && child is Paragraph) inlines(child) else block(child)
    }
}

private fun FlowOrPhrasingContent.inlines(parent: Node) {
    children(parent).forEach { inline(it) }
}

private fun FlowOrPhrasingContent.inline(node: Node) {
    when (node) {
        is Text -> +node.literal
        is SoftLineBreak, is HardLineBreak -> br()
        is StrongEmphasis -> strong { inlines(node) }
        is Emphasis -> em { inlines(node) }
        is Code -> +"`${node.literal}`"
        is HtmlInline -> +node.literal
        is Link -> link(node.destination, node)
        // Never embedded: a picture from anywhere would be fetched by every reader's browser.
        is Image -> link(node.destination, node)
        else -> inlines(node)
    }
}

private fun FlowOrPhrasingContent.link(destination: String?, label: Node) {
    val href = destination?.trim()
    if (href == null || !isWebUrl(href)) {
        inlines(label)
        if (!href.isNullOrEmpty()) +" ($href)"
        return
    }
    a(href = href, target = "_blank", classes = "design-description__link") {
        rel = LINK_REL
        inlines(label)
    }
}

/** Only http and https are links. Every other scheme, and a relative or `//` address, is text. */
private fun isWebUrl(href: String): Boolean =
    href.startsWith("https://", ignoreCase = true) || href.startsWith("http://", ignoreCase = true)

private fun children(parent: Node): Sequence<Node> = generateSequence(parent.firstChild) { it.next }
