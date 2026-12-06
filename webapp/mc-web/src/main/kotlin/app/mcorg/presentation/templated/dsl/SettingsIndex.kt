package app.mcorg.presentation.templated.dsl

import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.nav

/** One entry of a settings page's index: the id of the section it jumps to, and its label. */
data class SettingsIndexItem(val id: String, val label: String)

/** An index earns its place from three sections up; fewer fit on the screen without one. */
const val SETTINGS_INDEX_MIN_SECTIONS = 3

/**
 * A settings page's stacked sections with an index of them (MCO-731): a list in a left column on
 * desktop that marks the section in view (`settings-index.js`), and nothing on a phone, where the
 * sections stack and read top to bottom (mobile round). Drawn only from [SETTINGS_INDEX_MIN_SECTIONS] sections up. World settings,
 * project settings and Profile share it.
 *
 * Each section is a [settingsSection] whose id is one of [items].
 */
fun FlowContent.settingsLayout(
    items: List<SettingsIndexItem>,
    contentId: String? = null,
    block: DIV.() -> Unit,
) {
    val indexed = items.size >= SETTINGS_INDEX_MIN_SECTIONS
    div(if (indexed) "settings-layout settings-layout--indexed" else "settings-layout") {
        if (indexed) {
            nav("settings-index") {
                attributes["aria-label"] = "Sections"
                items.forEach { item ->
                    a(classes = "settings-index__link") {
                        href = "#${item.id}"
                        attributes["data-settings-index-link"] = item.id
                        +item.label
                    }
                }
            }
        }
        div("settings-page__sections") {
            if (contentId != null) this.id = contentId
            block()
        }
    }
}

/** A section of a settings page, with the id its index entry jumps to. */
fun FlowContent.settingsSection(
    id: String,
    title: String,
    subtitle: String? = null,
    card: Boolean = false,
    block: DIV.() -> Unit,
) = section(title = title, subtitle = subtitle, card = card, id = id, block = block)
