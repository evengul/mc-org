package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.idea.schema.IdeaCategorySchemas
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.utils.label
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.fieldSet
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.p
import kotlinx.html.span


/**
 * The order the boards draw the categories in (F1): what most designs are first, Other last. Every
 * category appears once whatever the enum's own order.
 */
private val FORM_CATEGORY_ORDER: List<IdeaCategory> = run {
    val preferred = listOf("FARM", "STORAGE", "BUILD", "CART_TECH", "TNT", "SLIMESTONE", "OTHER")
    val byName = IdeaCategory.entries.associateBy { it.name }
    preferred.mapNotNull { byName[it] } + IdeaCategory.entries.filter { it.name !in preferred }
}

/** The required "what kind of thing is this" picker. */
fun FlowContent.draftCategorySelect(data: DesignFormData, messages: FieldMessages = emptyMap()) {
    val selectedCategory = data.category
    val versionRange = data.versionRange ?: MinecraftVersionRange.Unbounded

    val versionRangeType = when (versionRange) {
        is MinecraftVersionRange.Bounded -> "bounded"
        is MinecraftVersionRange.LowerBounded -> "lowerBounded"
        is MinecraftVersionRange.UpperBounded -> "upperBounded"
        else -> "unbounded"
    }
    val versionFrom = when (versionRange) {
        is MinecraftVersionRange.Bounded -> versionRange.from.toString()
        is MinecraftVersionRange.LowerBounded -> versionRange.from.toString()
        else -> ""
    }
    val versionTo = when (versionRange) {
        is MinecraftVersionRange.Bounded -> versionRange.to.toString()
        is MinecraftVersionRange.UpperBounded -> versionRange.to.toString()
        else -> ""
    }

    // Radios drawn as buttons (board F1): one answer of seven, said with `--radius`, never pills.
    fieldSet("form-group design-category") {
        id = "draft-category"
        legend("form-label") { +"Category" }
        div("design-category__options") {
            FORM_CATEGORY_ORDER.forEach { category ->
                label("design-category__option") {
                    input(type = InputType.radio) {
                        classes += "category-radio"
                        name = "category"
                        value = category.name
                        checked = category == selectedCategory
                        required = true
                        hxGet("/designs/create/fields/${category.name}?versionRangeType=$versionRangeType&versionFrom=$versionFrom&versionTo=$versionTo")
                        hxTrigger("change")
                        hxTarget("#category-specific-fields")
                        hxSwap("innerHTML")
                    }
                    span { +category.label() }
                }
            }
        }
        fieldError("category", messages["category"])
    }
}

/**
 * The chosen category's own fields. Swapped in by the picker's `hx-get`, so the container id is
 * global and this can live in a different part of the page from the picker.
 */
fun FlowContent.draftCategorySchemaFields(data: DesignFormData) {
    val versionRange = data.versionRange ?: MinecraftVersionRange.Unbounded
    val schema = data.category?.let { IdeaCategorySchemas.getSchema(it) }

    div("wizard-category-fields") {
        id = "category-specific-fields"
        if (schema != null) {
            schema.fields.forEach { field ->
                renderCreateField(versionRange, field, data.categoryData?.get(field.key))
            }
        } else {
            p("form-help-text") { +"Pick a category to see the fields that fit it." }
        }
    }
}
