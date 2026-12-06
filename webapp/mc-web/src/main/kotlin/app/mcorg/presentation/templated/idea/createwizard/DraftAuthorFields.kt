package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.Author
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.idea.IdeaDraft
import app.mcorg.pipeline.idea.draft.DraftData
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.idea.createwizard.singleAuthorFields
import app.mcorg.presentation.templated.idea.createwizard.teamAuthorFields
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

fun FlowContent.draftAuthorFields(draft: IdeaDraft, defaultName: String = "") {
    val data = runCatching { json.decodeFromString(DraftData.serializer(), draft.data) }.getOrDefault(DraftData())
    val author = data.author
    val authorType = when (author) {
        is Author.Team -> "team"
        else -> "single"
    }

    div {
        label {
            htmlFor = "draft-author-type"
            +"Author type"
        }
        select(classes = "form-control") {
            id = "draft-author-type"
            name = "authorType"
            hxGet("/designs/create/author-fields")
            hxTrigger("change")
            hxTarget("#author-fields-container")
            hxSwap("outerHTML")
            hxInclude("this")
            option {
                value = "single"
                selected = authorType == "single"
                +"Single author"
            }
            option {
                value = "team"
                selected = authorType == "team"
                +"Team"
            }
        }
        fieldError("authorType")
    }

    div {
        id = "author-fields-container"
        when (author) {
            is Author.Team -> teamAuthorFields(author)
            is Author.SingleAuthor -> singleAuthorFields(author, defaultName)
            else -> singleAuthorFields(defaultName = defaultName)
        }
    }
}
