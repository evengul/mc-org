package app.mcorg.pipeline.idea.images

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.createwizard.designImageFieldsHtml
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.storage.FileKind
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlin.math.roundToInt

/*
 * The image routes under /designs/{ideaId}/images (MCO-645). IdeaEditorPlugin on the route is the
 * authorization; every step here is scoped by the idea id as well, so an image id from another
 * design finds nothing. Each answers with the image fields, re-rendered.
 */

/** Adds the posted image; with `?replace=<imageId>`, it takes that image's place and the old one goes. */
suspend fun ApplicationCall.handleAddDesignImage() {
    val ideaId = getIdeaId()
    val ownerId = getUser().id
    val replacing = request.queryParameters["replace"]?.toIntOrNull()
    val input = receiveMultipart()

    handlePipeline(onSuccess = { images -> respondImages(ideaId, images) }) {
        val bytes = ReceiveImageStep.run(input)
        // The replaced image's place, found before the upload: an id that is not this design's
        // (removed in another tab, say) is refused rather than turned into a gallery addition.
        val replacedIndex = replacing?.let { id ->
            GetDesignImagesStep.run(ideaId).indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: notFound().bind()
        }
        val added = AddDesignImageStep(ideaId, ownerId, replacing = replacing != null).run(bytes)
        if (replacing != null && replacedIndex != null) {
            // The caption and the way say what the slot shows, so the new picture keeps them (MCO-843).
            CarryDesignImageDetailsStep.run(CarryDesignImageDetailsStep.Carry(ideaId, from = replacing, to = added))
            PlaceDesignImageStep.run(PlaceDesignImageStep.Placement(ideaId, added, replacedIndex))
            RemoveDesignImageStep().run(RemoveDesignImageStep.Removal(ideaId, replacing))
        }
        GetDesignImagesStep.run(ideaId)
    }
}

suspend fun ApplicationCall.handleRemoveDesignImage() {
    val ideaId = getIdeaId()
    val imageId = parameters["imageId"]?.toIntOrNull()

    handlePipeline(onSuccess = { images -> respondImages(ideaId, images) }) {
        if (imageId == null) notFound().bind()
        RemoveDesignImageStep().run(RemoveDesignImageStep.Removal(ideaId, imageId))
        GetDesignImagesStep.run(ideaId)
    }
}

/** `?index=0` makes the image the headpiece; any other index places it in the gallery's order. */
suspend fun ApplicationCall.handlePlaceDesignImage() {
    val ideaId = getIdeaId()
    val imageId = parameters["imageId"]?.toIntOrNull()
    val index = request.queryParameters["index"]?.toIntOrNull()

    handlePipeline(onSuccess = { images -> respondImages(ideaId, images) }) {
        if (imageId == null || index == null) notFound().bind()
        PlaceDesignImageStep.run(PlaceDesignImageStep.Placement(ideaId, imageId, index))
        GetDesignImagesStep.run(ideaId)
    }
}

/**
 * `?y=NN` sets where the image stays in view, 0 the top and 100 the bottom (MCO-782); no `y` puts it
 * back in the middle. A value outside 0..100 is held to it: it comes from a tap, not from typing.
 */
suspend fun ApplicationCall.handleFocusDesignImage() {
    val ideaId = getIdeaId()
    val editorId = getUser().id
    val imageId = parameters["imageId"]?.toIntOrNull()
    val rawY = request.queryParameters["y"]
    val focalY = rawY?.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()

    handlePipeline(onSuccess = { images -> respondImages(ideaId, images) }) {
        if (imageId == null || (rawY != null && focalY == null)) notFound().bind()
        SetDesignImageFocusStep(ideaId, editorId).run(SetDesignImageFocusStep.Focus(imageId, focalY))
        GetDesignImagesStep.run(ideaId)
    }
}

/**
 * Saves an image's caption and way (MCO-843), posted by either field when it changes. The fields sit
 * inside the design's form under per-image names ([imageCaptionField], [imageWayField]), and only
 * this image's two are sent. A missing field keeps what is stored, so the one that changed is all
 * that has to arrive.
 */
suspend fun ApplicationCall.handleDesignImageDetails() {
    val ideaId = getIdeaId()
    val imageId = parameters["imageId"]?.toIntOrNull()
    val params = receiveParameters()

    handlePipeline(onSuccess = { images -> respondImages(ideaId, images) }) {
        if (imageId == null) notFound().bind()
        val stored = GetDesignImagesStep.run(ideaId).firstOrNull { it.id == imageId } ?: notFound().bind()
        val caption = params[imageCaptionField(imageId)] ?: stored.caption
        val way = params[imageWayField(imageId)] ?: stored.wayName
        SetDesignImageDetailsStep(ideaId).run(SetDesignImageDetailsStep.Details(imageId, caption, way))
        GetDesignImagesStep.run(ideaId)
    }
}

/** A malformed image id or index finds nothing, like an id from another design. */
private fun notFound() = Result.failure<AppFailure>(AppFailure.DatabaseError.NotFound)

private suspend fun ApplicationCall.respondImages(ideaId: Int, images: List<DesignImage>) {
    // The ways an image can be tied to, read fresh: the stored ones, which is what the form offers.
    val ways = GetDesignWayNamesStep.process(ideaId).getOrNull().orEmpty()
    respondHtml(designImageFieldsHtml(ideaId, images, ways))
}

/**
 * The bytes of the request's non-empty `image` part. The whole design form rides along with the post (htmx
 * sends the enclosing form), so every other part is released unread. Reads at most one byte past
 * the image cap, so an oversized file is refused without being held in full; the route's body limit
 * has already bounded the request.
 */
private object ReceiveImageStep : Step<MultiPartData, AppFailure, ByteArray> {
    override suspend fun process(input: MultiPartData): Result<AppFailure, ByteArray> {
        var image: ByteArray? = null
        while (true) {
            val part = input.readPart() ?: break
            try {
                // The form has an image input per slot (Replace, Add another image), and htmx sends
                // all of them: the chosen file is the one part that is not empty.
                if (part is PartData.FileItem && part.name == DESIGN_IMAGE_FIELD && image == null) {
                    image = part.provider().readRemaining(FileKind.IMAGE.maxBytes + 1).readByteArray()
                        .takeIf { it.isNotEmpty() }
                }
            } finally {
                part.release()
            }
        }
        return image?.let { Result.success(it) }
            ?: Result.failure(AppFailure.customValidationError(DESIGN_IMAGE_FIELD, "Choose an image to add."))
    }
}
