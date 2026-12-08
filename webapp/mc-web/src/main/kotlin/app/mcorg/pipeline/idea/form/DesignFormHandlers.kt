package app.mcorg.pipeline.idea.form

import app.mcorg.presentation.templated.idea.createwizard.DESIGN_IMAGES_ID
import app.mcorg.presentation.templated.idea.createwizard.SAVE_THEN_IMAGES
import app.mcorg.presentation.templated.idea.createwizard.SAVE_THEN_PARAM
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.pipeline.idea.schematics.DesignSchematics
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsInput
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.designFilesFailures
import app.mcorg.pipeline.idea.schematics.parseDesignFormFiles
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.parseFilesAtSource
import app.mcorg.pipeline.idea.schematics.parseSourceUrl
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
import app.mcorg.pipeline.idea.commonsteps.giveBaseListToFirstWay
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

/**
 * GET /designs/create — a blank form, every time (MCO-640). There are no drafts to return to: a
 * design that is not finished is saved as a private one.
 */
suspend fun ApplicationCall.handleGetNewDesignForm() {
    val user = getUser()
    respondHtml(designFormPage(user, DesignForm(ideaId = null, data = DesignFormData()), GetSupportedVersionsStep.getSupportedVersions(), emptyMap()))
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
    val files = parseDesignFormFiles(params)
    val sourceUrl = parseSourceUrl(params)
    val filesAtSource = parseFilesAtSource(params)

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
        )
        if (visibility == IdeaVisibility.PUBLIC && needs.isNotEmpty()) {
            errors += ValidationFailure.CustomValidation(
                SHARING_PARAM,
                "This design is shared, so it can't be saved without everything sharing needs. " +
                    "${needs.needsSentence()}. To save it without them, make it private first.",
            )
        }
    }

    if (errors.isNotEmpty()) {
        respondInPlace(
            designFormFragment(
                form = editForm(ideaId, data).copy(files = files, sourceUrl = sourceUrl ?: params[SOURCE_PARAM]?.trim(), filesAtSource = filesAtSource),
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
        // The save gives the base list to the first way when another way has a list of its own
        // (MCO-802); the files dropped on Materials go with it.
        val baseListWay = input.productionModes.giveBaseListToFirstWay(input.itemRequirements).wayName
        val savedFiles = if (baseListWay == null) files
            else files.map { if (it.variantIndex == null) it.copy(variant = baseListWay) else it }
        SaveDesignSchematicsStep().run(SaveDesignSchematicsInput(savedId, user.id, savedFiles, sourceUrl, filesAtSource))
        savedId
    }
}

/**
 * The form for [data] on design [ideaId]: its images (MCO-645) and the Materials summary come
 * along. A new design has no images. The route has already checked the caller may edit the design,
 * which is what lets the image fields sign their URLs.
 */
private suspend fun editForm(ideaId: Int?, data: DesignFormData): DesignForm {
    // Display only: a failed read leaves the image fields empty rather than failing the form.
    val schematics = ideaId?.let { GetDesignSchematicsStep.process(it).getOrNull() } ?: DesignSchematics.NONE
    return DesignForm(
        ideaId = ideaId,
        data = data,
        images = ideaId?.let { GetDesignImagesStep.process(it).getOrNull() }.orEmpty(),
        materials = materialsSummaryOf(data.itemRequirements.orEmpty()),
        files = schematics.formFiles(),
        sourceUrl = schematics.sourceUrl,
        filesAtSource = schematics.filesAtSource,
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
private suspend fun formItemNames(data: DesignFormData): Map<String, String> {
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
