package app.mcorg.pipeline.idea.source

import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.images.AddDesignImageStep
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import org.slf4j.LoggerFactory

/** Which source a pick names, by its name ("RedenMC"). */
const val SOURCE_NAME_PARAM = "sourceName"

/** The picked design's key at that source. */
const val SOURCE_KEY_PARAM = "sourceKey"

/** The preview image to copy at the first save, as the source gave it. Checked by the source before use. */
const val SOURCE_IMAGE_PARAM = "sourceImage"

private const val REFERENCES = "references"

/**
 * The form filled from [design] (MCO-845). Materials, rates, ways, duping and difficulty are never
 * touched: the source has none of them.
 *
 * [onlyBlanks] is how an existing design takes it: only what is unanswered is filled, so a pasted
 * link never overwrites what its author wrote. A new design takes everything the source says, so
 * picking a second result replaces the first one's answers rather than mixing the two.
 *
 * The credit a source gives its uploader ("Uploaded to RedenMC") replaces any such credit already
 * there, so a second pick does not leave the first uploader credited.
 */
fun DesignFormData.filledFrom(design: SourceDesign, onlyBlanks: Boolean): DesignFormData {
    fun <T> pick(current: T?, fromSource: T?, blank: (T) -> Boolean = { false }): T? =
        if (fromSource == null) current
        else if (onlyBlanks && current != null && !blank(current)) current
        else fromSource

    val uploadRole = uploadCreditRole(design.source)
    val ownCredits = credits.orEmpty()
    val mergedCredits = if (onlyBlanks && ownCredits.any { it.role == uploadRole }) ownCredits
        else ownCredits.filterNot { it.role == uploadRole } + design.credits
    val category = if (onlyBlanks || design.category == null) category ?: design.category else design.category

    return copy(
        name = pick(name, design.name.takeIf { it.isNotBlank() }) { it.isBlank() },
        description = pick(description, design.description) { it.isBlank() },
        author = pick(author, design.author),
        credits = mergedCredits.takeIf { it.isNotEmpty() },
        versions = pick(versions, design.versions),
        category = category,
        // A link goes under the category's reference links, which every category has. Without a
        // category the form shows no such field and would drop it, so it waits for one.
        categoryData = if (category == null || design.references.isEmpty()) categoryData else withReferences(design.references),
    )
}

/** "Uploaded to RedenMC", the role a design's uploader is credited under when they did not make it. */
fun uploadCreditRole(source: DesignSource) = "Uploaded to ${source.name}"

private fun DesignFormData.withReferences(links: List<String>): Map<String, CategoryValue> {
    val data = categoryData.orEmpty()
    val existing = (data[REFERENCES] as? CategoryValue.MultiSelectValue)?.values.orEmpty()
    return data + (REFERENCES to CategoryValue.MultiSelectValue(existing + links))
}

/**
 * Copies a source's preview image into Seam's file store, once, when the design picked from it is
 * saved (MCO-845). Best effort: the design is saved either way, and a failure only means the player
 * adds an image by hand. A design that already has an image keeps it, so a re-save never adds a
 * second copy.
 *
 * The URL is a form field, so the source checks it against its own image paths before anything is
 * fetched ([DesignSource.isPreviewImage]); an unknown one is dropped without a call.
 */
class CopySourceImageStep(
    private val ideaId: Int,
    private val ownerId: Int,
    private val addImage: Step<ByteArray, AppFailure, Int> = AddDesignImageStep(ideaId, ownerId),
) : Step<String, AppFailure, Unit> {
    override suspend fun process(input: String): Result<AppFailure, Unit> {
        val source = DesignSources.all.firstOrNull { it.isPreviewImage(input) }
            ?: return Result.failure(AppFailure.ApiError.UnknownError)
        when (val images = GetDesignImagesStep.process(ideaId)) {
            is Result.Failure -> return images
            is Result.Success -> if (images.value.isNotEmpty()) return Result.success(Unit)
        }
        return when (val bytes = source.previewImage(input)) {
            is Result.Failure -> {
                logger.warn("Could not copy {}'s preview image for design {}: {}", source.name, ideaId, bytes.error::class.simpleName)
                bytes
            }
            is Result.Success -> addImage.process(bytes.value).map { }
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(CopySourceImageStep::class.java)
    }
}
