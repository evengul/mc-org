package app.mcorg.pipeline.idea.form

import app.mcorg.presentation.templated.idea.createwizard.DESIGN_IMAGES_ID
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_LIBRARY_PARAM
import app.mcorg.presentation.templated.idea.createwizard.SAVE_THEN_IMAGES
import app.mcorg.presentation.templated.idea.createwizard.SAVE_THEN_PARAM
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.pipeline.idea.images.GetDesignWayNamesStep
import app.mcorg.pipeline.idea.schematics.DesignSchematics
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsInput
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.designFilesFailures
import app.mcorg.pipeline.idea.schematics.parseDesignFormFilesOfPostedWays
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.parseFilesAtSource
import app.mcorg.pipeline.idea.schematics.parseWorldDownloadAtSource
import app.mcorg.pipeline.idea.schematics.parseSourceUrl
import app.mcorg.pipeline.idea.source.CopySourceImageStep
import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.pipeline.idea.source.SOURCE_IMAGE_PARAM
import app.mcorg.pipeline.idea.validators.CreditAnswer
import app.mcorg.config.CacheManager
import app.mcorg.domain.idea.ideaVisibilityOf
import app.mcorg.domain.idea.needsSentence
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.CreateIdeaStep
import app.mcorg.pipeline.idea.commonsteps.listsToSave
import app.mcorg.pipeline.idea.commonsteps.GetItemDisplayNamesStep
import app.mcorg.pipeline.minecraftfiles.GetSupportedVersionsStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.handler.respondInPlace
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_FORM_ID
import app.mcorg.presentation.templated.idea.createwizard.DesignForm
import app.mcorg.presentation.templated.idea.createwizard.designFormFragment
import app.mcorg.presentation.templated.idea.createwizard.designFormPage
import app.mcorg.presentation.utils.clientRedirect
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_FILES_LIST_ID
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_MATERIALS_ID
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_PRODUCTIONS_ID
import app.mcorg.presentation.templated.idea.createwizard.MaterialsSummary
import app.mcorg.presentation.templated.idea.createwizard.designFileItem
import app.mcorg.presentation.templated.idea.createwizard.designMaterialsField
import app.mcorg.presentation.templated.idea.createwizard.draftProductionFields
import app.mcorg.presentation.templated.idea.createwizard.placedIn
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_SAVE_HINTS_ID
import app.mcorg.presentation.templated.idea.createwizard.saveHints
import io.ktor.http.Parameters
import kotlinx.html.stream.createHTML

/**
 * GET /designs/create — a blank form, every time (MCO-640). There are no drafts to return to: a
 * design that is not finished is saved as a private one.
 */
suspend fun ApplicationCall.handleGetNewDesignForm() {
    val user = getUser()
    // `?library=RedenMC` opens with that library's search, focused (MCO-884); an unknown name is ignored.
    val library = DesignSources.named(request.queryParameters[DESIGN_LIBRARY_PARAM])
    val form = DesignForm(ideaId = null, data = DesignFormData(), library = library, focusLibrary = library != null)
    respondHtml(designFormPage(user, form, GetSupportedVersionsStep.getSupportedVersions(), emptyMap()))
}

/**
 * GET /designs/{ideaId}/edit — the design's own form, filled from what it holds. Editing never
 * hides the design: it stays as it is, for everyone who could see it, until a save replaces it.
 *
 * The route carries IdeaEditorPlugin, so the caller may edit this design.
 */
suspend fun ApplicationCall.handleGetEditDesignForm() {
    val user = getUser()
    val ideaId = getIdeaId()

    val data = when (val result = GetDesignFormDataStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value ?: run { defaultHandleError(AppFailure.DatabaseError.NotFound); return }
    }
    respondHtml(
        designFormPage(
            user,
            editForm(ideaId, data).copy(openImages = request.queryParameters[SAVE_THEN_PARAM] == SAVE_THEN_IMAGES),
            GetSupportedVersionsStep.getSupportedVersions(),
            formItemNames(data),
        )
    )
}

/** POST /designs/create — saves a new design, private, and opens it. */
suspend fun ApplicationCall.handleCreateDesign() = saveDesign(ideaId = null)

/** POST /designs/{ideaId}/edit — saves the design in place. The route carries IdeaEditorPlugin. */
suspend fun ApplicationCall.handleUpdateDesign() = saveDesign(ideaId = getIdeaId())

/**
 * One Save for new and existing designs (MCO-640). It succeeds once the form has a name and a
 * category and nothing malformed in it — see [ValidateDesignFormStep].
 *
 * The one further rule is for a design that is already shared: the save must keep what sharing
 * needs, or it is refused with what is missing. Its author's way out is to make it private first.
 *
 * A refused save re-renders the form in place with the reasons and the author's own input.
 */
private suspend fun ApplicationCall.saveDesign(ideaId: Int?) {
    val user = getUser()
    val params = receiveParameters()
    val data = parseDesignForm(params, user.minecraftUsername)
    // The .litematic files the form lists, and where they came from (MCO-455).
    val files = parseDesignFormFilesOfPostedWays(params)
    val sourceUrl = parseSourceUrl(params)
    // A library's design keeps its file there (MCO-845): its author earns only from downloads on
    // the library's own page, so Seam never keeps a copy, whatever the box says.
    val filesAtSource = parseFilesAtSource(params) || DesignSources.forUrl(sourceUrl) != null
    val worldDownloadAtSource = parseWorldDownloadAtSource(params)
    // A design picked from a source carries its preview image until the first save (MCO-845).
    val sourceImageUrl = params[SOURCE_IMAGE_PARAM]?.takeIf { url -> DesignSources.all.any { it.isPreviewImage(url) } }

    val errors = ValidateDesignFormStep.process(ValidateDesignFormInput(params, user.minecraftUsername)).getOrNull().orEmpty().toMutableList()
    errors += designFilesFailures(params)
    if (errors.isEmpty() && ideaId != null) {
        val visibility = when (val result = GetDesignVisibilityStep.process(ideaId)) {
            is Result.Failure -> { defaultHandleError(result.error); return }
            is Result.Success -> result.value
        }
        val needs = sharingNeeds(
            data.hasMaterials,
            versions = data.versions,
            hasCredit = data.author != null,
            hasSource = sourceUrl != null,
            // "I did" as this form answers it, not a guess from the stored name.
            creditedToCreator = CreditAnswer.of(params[CreditAnswer.PARAM]) == CreditAnswer.SELF,
            usesMoreThanItMakes = data.itemUsedFasterThanMade != null,
            unnamedWays = data.unnamedWays.isNotEmpty(),
        )
        if (visibility == IdeaVisibility.PUBLIC && needs.isNotEmpty()) {
            errors += ValidationFailure.CustomValidation(
                SHARING_PARAM,
                "This design is shared, so it can't be saved without everything sharing needs. " +
                    "${needs.needsSentence()}. To save it without them, make it private first.",
            )
        }
        // A reviewer decides on what is saved now (MCO-311), so it must still be shareable.
        if (visibility == IdeaVisibility.PENDING_REVIEW && needs.isNotEmpty()) {
            errors += ValidationFailure.CustomValidation(
                SHARING_PARAM,
                "This design is waiting for review, so it can't be saved without everything sharing needs. " +
                    "${needs.needsSentence()}. To save it without them, withdraw it from review first.",
            )
        }
    }

    if (errors.isNotEmpty()) {
        respondInPlace(
            designFormFragment(
                // The ways are drawn at their places in the list, so a file follows its way there.
                form = editForm(ideaId, data, files.renumberedFor(data)).copy(
                    sourceUrl = sourceUrl ?: params[SOURCE_PARAM]?.trim(),
                    filesAtSource = filesAtSource,
                    worldDownloadAtSource = worldDownloadAtSource,
                    sourceImageUrl = sourceImageUrl,
                    library = postedLibrary(ideaId, params),
                ),
                supportedVersions = GetSupportedVersionsStep.getSupportedVersions(),
                itemNames = formItemNames(data),
                errors = errors,
                defaultAuthorName = user.minecraftUsername,
            ),
            target = "#$DESIGN_FORM_ID",
        )
        return
    }

    handlePipeline(
        onSuccess = { savedId ->
            CacheManager.onIdeaCreated(savedId)
            // "Save and add images" comes back to the form, at the image field (MCO-645).
            if (params[SAVE_THEN_PARAM] == SAVE_THEN_IMAGES) {
                clientRedirect("/designs/$savedId/edit?$SAVE_THEN_PARAM=$SAVE_THEN_IMAGES#$DESIGN_IMAGES_ID")
            } else {
                clientRedirect("/designs/$savedId")
            }
        }
    ) {
        val input = data.toCreateInput()
        val savedId = if (ideaId == null) CreateIdeaStep(user.id).run(input)
            else UpdateDesignStep.run(UpdateDesignInput(ideaId, input))
        // A file dropped on a way is stored under the name that way is saved as, "Way 2" while it
        // has none (MCO-804).
        val wayFiles = files.map { file -> file.variantIndex?.let(data::savedWayNameOf)?.let { file.copy(variant = it) } ?: file }
        // The save gives the base list to the first way when another way has a list of its own
        // (MCO-802); the files dropped on Materials go with it. A design saved down to one list
        // takes that way's list as its own (MCO-805), and no file names a way.
        val lists = input.productionModes.listsToSave(input.itemRequirements)
        val savedFiles = when {
            lists.baseListWay != null -> wayFiles.map { if (it.variantIndex == null) it.copy(variant = lists.baseListWay) else it }
            lists.oneList -> wayFiles.map { it.copy(variant = null) }
            else -> wayFiles
        }
        SaveDesignSchematicsStep().run(SaveDesignSchematicsInput(savedId, user.id, savedFiles, sourceUrl, filesAtSource, worldDownloadAtSource))
        // Copied once, into Seam's own store, so no page ever loads it from the source (MCO-845).
        // Best effort: a failure leaves the design saved, without an image.
        sourceImageUrl?.let { CopySourceImageStep(savedId, user.id).process(it) }
        savedId
    }
}

/**
 * The form for [data] on design [ideaId]: its images (MCO-645) and the Materials summary come
 * along. A new design has no images. The route has already checked the caller may edit the design,
 * which is what lets the image fields sign their URLs.
 *
 * [postedFiles] are the files a refused save posted; without them, the design's own.
 */
internal suspend fun editForm(ideaId: Int?, data: DesignFormData, postedFiles: List<DesignFormFile>? = null): DesignForm {
    // Display only: a failed read leaves the image fields empty rather than failing the form.
    val schematics = ideaId?.let { GetDesignSchematicsStep.process(it).getOrNull() } ?: DesignSchematics.NONE
    val (shown, files) = materialsByWay(data, (postedFiles ?: schematics.formFiles()).placedIn(data))
    return DesignForm(
        ideaId = ideaId,
        data = shown,
        images = ideaId?.let { GetDesignImagesStep.process(it).getOrNull() }.orEmpty(),
        imageWays = ideaId?.let { GetDesignWayNamesStep.process(it).getOrNull() }.orEmpty(),
        materials = materialsSummaryOf(shown.itemRequirements.orEmpty()),
        files = files,
        sourceUrl = schematics.sourceUrl,
        filesAtSource = schematics.filesAtSource,
        worldDownloadAtSource = schematics.worldDownloadAtSource,
        wayMaterials = wayMaterialsOf(shown),
    )
}

/**
 * Rows per way have no place for a list that is no way's: once Materials is by way, a list in it
 * is the first way's without one (MCO-804), with the files dropped on it. A save would hand it over
 * the same way (MCO-802).
 */
private fun materialsByWay(data: DesignFormData, files: List<DesignFormFile>): Pair<DesignFormData, List<DesignFormFile>> {
    if (!data.materialsByWay) return data to files
    val handed = data.withBaseListOnAWay()
    val owner = handed.baseListOwner ?: return data to files
    // A way put in front moves every way down one.
    val inFront = handed.data.productionModes.orEmpty().size > data.productionModes.orEmpty().size
    return handed.data to files.map { file ->
        when {
            file.variantIndex == null -> file.copy(variantIndex = owner.toString())
            inFront -> file.copy(variantIndex = file.variantIndex.toIntOrNull()?.plus(1)?.toString())
            else -> file
        }
    }
}

/**
 * The files with the index their way has in [data]'s list, which is the index the form draws it
 * under: the posted index is found again through each way's [DesignFormProductionMode.formIndex].
 * A file of the list in Materials goes to [baseListOwner] when that list just became a way's.
 */
internal fun List<DesignFormFile>.renumberedFor(data: DesignFormData, baseListOwner: Int? = null): List<DesignFormFile> {
    val renumbered = data.productionModes.orEmpty().withIndex()
        .mapNotNull { (i, mode) -> mode.formIndex?.let { it to i.toString() } }.toMap()
    return map { file ->
        val index = file.variantIndex
        file.copy(variantIndex = if (index == null) baseListOwner?.toString() else renumbered[index])
    }
}

/** Each way to build it's Materials summary, by its index, for rows per way (board WA3). */
private suspend fun wayMaterialsOf(data: DesignFormData): Map<Int, MaterialsSummary> =
    if (!data.materialsByWay) emptyMap()
    else data.productionModes.orEmpty().withIndex()
        .filter { it.value.kind == IdeaModeKind.BUILD_TIME }
        .associate { (index, mode) -> index to materialsSummaryOf(mode.requirements) }

/**
 * POST /designs/create/ways — "It can be built another way" (MCO-804, board WA4). The form's ways
 * and its Materials come back with one more way to build it, open to be named. The first time, the
 * list already in Materials becomes the first way's, and its files with it.
 *
 * Read from the form as posted, the ways keep their order but not their indices: they are numbered
 * again from 0, and a file's way is found again by the index it was posted under. Nothing is saved.
 */
suspend fun ApplicationCall.handleAddWayToBuildIt() {
    val user = getUser()
    val params = receiveParameters()
    val posted = parseDesignForm(params, user.minecraftUsername, keepEmptyWays = true)
    val (data, owner) = posted.withAnotherWayToBuildIt()
    val modes = data.productionModes.orEmpty()
    val files = parseDesignFormFilesOfPostedWays(params).renumberedFor(data, baseListOwner = owner)
    val form = DesignForm(ideaId = null, data = data, files = files, wayMaterials = wayMaterialsOf(data))
    val itemNames = formItemNames(data)
    // Partials only, so the button's own target is left alone: the ways, Materials, and the files
    // with the indices their ways have now.
    respondHtml(
        createHTML().hxPartial("#$DESIGN_PRODUCTIONS_ID", swap = "outerHTML") {
            draftProductionFields(data, itemNames, openWay = modes.lastIndex, baseListHandedOver = owner != null)
        } +
            createHTML().hxPartial("#$DESIGN_MATERIALS_ID", swap = "outerHTML") { designMaterialsField(form, itemNames) } +
            createHTML().hxPartial("#$DESIGN_FILES_LIST_ID") { files.forEach { designFileItem(it, it.variantIndex) } } +
            createHTML().hxPartial("#$DESIGN_SAVE_HINTS_ID", swap = "outerHTML") {
                saveHints(data, parseSourceUrl(params), user.minecraftUsername, itemNames)
            }
    )
}

/** The parameter a refused shared save is reported against; no field has it. */
const val SHARING_PARAM = "sharing"

private val GetDesignVisibilityStep = DatabaseSteps.query<Int, IdeaVisibility>(
    sql = SafeSQL.select("SELECT visibility FROM ideas WHERE id = ?"),
    parameterSetter = { statement, id -> statement.setInt(1, id) },
    resultMapper = { rs -> ideaVisibilityOf(if (rs.next()) rs.getString("visibility") else "") },
)

/**
 * Catalog names for every item id the form's rows show — materials, production rates and each
 * build-time variant's materials (MCO-445). The form model keeps ids only.
 *
 * Display only, so a failed lookup degrades to tidied ids rather than failing the page.
 */
internal suspend fun formItemNames(data: DesignFormData): Map<String, String> {
    val ids = buildSet {
        data.itemRequirements?.keys?.let(::addAll)
        data.productionModes.orEmpty().forEach { mode ->
            addAll(mode.rates.keys)
            addAll(mode.requirements.keys)
            addAll(mode.uses.keys)
        }
    }
    return GetItemDisplayNamesStep.process(ids).getOrNull().orEmpty()
}

/** The library a new design's form had open, from its hidden field (MCO-884). An existing design has none. */
internal fun postedLibrary(ideaId: Int?, params: Parameters) =
    if (ideaId == null) DesignSources.named(params[DESIGN_LIBRARY_PARAM]) else null
