package app.mcorg.presentation.handler

import app.mcorg.pipeline.invitation.commonsteps.GetUserInvitationsStep
import app.mcorg.pipeline.minecraftfiles.GetSupportedVersionsStep
import app.mcorg.pipeline.project.handleCreateProject
import app.mcorg.pipeline.project.handleCreateProjectFromSchematic
import app.mcorg.pipeline.project.handleReviewSchematic
import app.mcorg.pipeline.project.handleDeleteProject
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.project.handleGetProjectSettings
import app.mcorg.pipeline.project.handleDecommissionProject
import app.mcorg.pipeline.project.handleSetStorageTracked
import app.mcorg.pipeline.project.handlePauseProject
import app.mcorg.pipeline.project.handleShelveProject
import app.mcorg.pipeline.project.handleGetDetailContent
import app.mcorg.pipeline.world.roadmap.handleClearGatherInstead
import app.mcorg.pipeline.world.roadmap.handleClearRoadmapCycleOrder
import app.mcorg.pipeline.world.roadmap.handleGatherInstead
import app.mcorg.pipeline.world.roadmap.handleGetWorldRoadmap
import app.mcorg.pipeline.world.roadmap.handleMakesNothing
import app.mcorg.pipeline.world.roadmap.handleSaveRoadmapCycleOrder
import app.mcorg.pipeline.world.roadmap.ordering.handleAddManualOrdering
import app.mcorg.pipeline.world.roadmap.ordering.handleDeleteManualOrdering
import app.mcorg.pipeline.world.roadmap.ordering.handleGetOrderingEditForm
import app.mcorg.pipeline.world.roadmap.ordering.handleGetOrderingForm
import app.mcorg.pipeline.world.roadmap.ordering.handlePickOrderingProject
import app.mcorg.pipeline.world.roadmap.ordering.handleSearchOrderingCandidates
import app.mcorg.pipeline.world.roadmap.ordering.handleUpdateManualOrdering
import app.mcorg.pipeline.project.handleRecordExistingFarm
import app.mcorg.pipeline.project.resources.handleAddResourcesFromSchematic
import app.mcorg.pipeline.project.resources.handleDeleteProjectProduction
import app.mcorg.pipeline.project.resources.handleGetProductionsPanel
import app.mcorg.pipeline.project.resources.handleUpsertProjectProduction
import app.mcorg.pipeline.project.resources.handleDeleteProjectUse
import app.mcorg.pipeline.project.resources.handleGetUsesPanel
import app.mcorg.pipeline.project.resources.handleUpsertProjectUse
import app.mcorg.pipeline.project.handleGetChecklist
import app.mcorg.pipeline.project.handleTickChecklistLine
import app.mcorg.pipeline.resources.handleAdoptMeasurement
import app.mcorg.pipeline.resources.handleClearOverride
import app.mcorg.pipeline.resources.handleGetSourceReportForm
import app.mcorg.pipeline.resources.handleSubmitSourceReport
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.plugins.rateLimited
import app.mcorg.pipeline.resources.handleGetDrillChain
import app.mcorg.pipeline.resources.handleGetNodePicker
import app.mcorg.pipeline.resources.handlePinSource
import app.mcorg.pipeline.resources.handleBulkAnswerFoldedQuestions
import app.mcorg.pipeline.resources.handleGetBulkAnswerControl
import app.mcorg.pipeline.resources.handleResolveTagMember
import app.mcorg.pipeline.resources.handleUndoBulkAnswer
import app.mcorg.pipeline.resources.handleGetPlanRow
import app.mcorg.pipeline.resources.handleGetPlanFold
import app.mcorg.pipeline.resources.handleUpdatePlanProgress
import app.mcorg.pipeline.resources.handleClearResourceSource
import app.mcorg.pipeline.resources.handleCreateResourceGatheringItem
import app.mcorg.pipeline.resources.handleDeleteResourceGatheringItem
import app.mcorg.pipeline.resources.handleRestoreResourceGatheringItem
import app.mcorg.pipeline.resources.handleGetResourceDetailPanel
import app.mcorg.pipeline.resources.handleSetResourceSource
import app.mcorg.pipeline.resources.handleSwapResourceGatheringVariant
import app.mcorg.pipeline.resources.handleToggleResourceGatheringIgnored
import app.mcorg.pipeline.resources.handleUpdateResourceRequiredAmount
import app.mcorg.pipeline.task.handleCompleteActionTask
import app.mcorg.pipeline.task.handleCreateActionTask
import app.mcorg.pipeline.task.handleDeleteActionTask
import app.mcorg.pipeline.project.handleStartFarmSuggestionImport
import app.mcorg.pipeline.resources.handleDismissFarmSuggestion
import app.mcorg.pipeline.resources.handleRestoreFarmSuggestion
import app.mcorg.pipeline.project.handleUpdateProjectStateInline
import app.mcorg.pipeline.project.handleUpdateProjectDetails
import app.mcorg.pipeline.world.handleCreateWorld
import app.mcorg.pipeline.world.handleDeleteWorld
import app.mcorg.pipeline.world.handleTogglePin
import app.mcorg.pipeline.world.settings.general.handleGetWorldVersionImpact
import app.mcorg.pipeline.world.settings.general.handleUpdateWorldGeneral
import app.mcorg.pipeline.world.settings.general.handleUpdateWorldVersion
import app.mcorg.pipeline.world.settings.handleConnectDiscord
import app.mcorg.pipeline.world.settings.handleDisconnectDiscord
import app.mcorg.pipeline.world.settings.handleMintReporterToken
import app.mcorg.pipeline.world.settings.handleRevokeReporterToken
import app.mcorg.pipeline.world.settings.handleGetWorldSettings
import app.mcorg.pipeline.world.settings.invitations.handleCancelInvitation
import app.mcorg.pipeline.world.settings.invitations.handleCreateInvitation
import app.mcorg.pipeline.world.commonsteps.GetPermittedWorldsInput
import app.mcorg.pipeline.world.commonsteps.GetPermittedWorldsStep
import app.mcorg.pipeline.world.commonsteps.GetWorldProjectPeekStep
import app.mcorg.pipeline.world.settings.members.handleRemoveWorldMember
import app.mcorg.pipeline.world.settings.members.handleUpdateWorldMemberRole
import app.mcorg.presentation.plugins.ActionTaskParamPlugin
import app.mcorg.pipeline.project.handleDismissReadyOffer
import app.mcorg.pipeline.task.handleMoveGathering
import app.mcorg.pipeline.task.handleMoveTask
import app.mcorg.presentation.plugins.CountsFollowChestsPlugin
import app.mcorg.presentation.plugins.InviteParamPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.ProjectProductionItemParamPlugin
import app.mcorg.presentation.plugins.ProjectProductionUseParamPlugin
import app.mcorg.presentation.plugins.ResourceGatheringIdParamPlugin
import app.mcorg.presentation.plugins.ServerTiming
import app.mcorg.presentation.plugins.limitSchematicUploads
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldAdminPlugin
import app.mcorg.presentation.plugins.WorldMemberParamPlugin
import app.mcorg.presentation.plugins.WorldOwnerPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.presentation.templated.dsl.pages.worldListPage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route

class WorldHandler {
    fun Route.worldRoutes() {
        route("/worlds") {
            method(HttpMethod.Get) {
                install(ServerTiming)
                handle {
                    call.handleGetHome()
                }
            }
            post {
                call.handleCreateWorld()
            }
            // Pin toggle lives on its own /pin/{worldId} subtree (static `pin` beats the
            // `{worldId}` param branch) so it does NOT inherit UpdateActiveWorldPlugin —
            // pinning a world must not hijack the user's active world. Still membership-gated.
            route("/pin/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                post {
                    call.handleTogglePin()
                }
            }
            route("/{worldId}") {
                install(WorldParamPlugin)
                // World-membership gate (MCO-247): WorldParamPlugin above only checks the
                // world *exists*, not that the caller belongs to it — closing that IDOR gap
                // for the entire /{worldId} subtree (projects, resources, tasks, plan, meta,
                // field-log). Must run before UpdateActiveWorldPlugin so a
                // non-member's session never gets its activeWorldId cookie pointed at a world
                // they can't access. /settings below is already WorldAdmin/Owner-gated; this
                // member check is just a harmless, correct precondition for it too.
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                get {
                    val worldId = call.parameters["worldId"]!!.toInt()
                    // A world opens on its roadmap (MCO-474). Deliberately NOT permanent: the
                    // previous 301 to /projects is cached indefinitely in every browser that
                    // ever opened a world, and a second permanent redirect would make the next
                    // change just as unreachable.
                    call.respondRedirect("/worlds/$worldId/roadmap", permanent = false)
                }
                route("/roadmap") {
                    method(HttpMethod.Get) {
                        install(ServerTiming)
                        handle {
                            call.handleGetWorldRoadmap()
                        }
                    }
                }
                // Which of two mutually-supplying projects comes first (MCO-460). Admin-only:
                // it sequences the world's projects for everyone who opens the roadmap, not
                // just the viewer, so it is a world decision like the farm-scale threshold.
                route("/roadmap/cycle-order") {
                    install(WorldAdminPlugin)
                    post {
                        call.handleSaveRoadmapCycleOrder()
                    }
                    post("/clear") {
                        call.handleClearRoadmapCycleOrder()
                    }
                }
                // Take a farm still to build out of the plan, and put it back (MCO-574). Admin-only
                // for the same reason: it changes the roadmap everyone in the world opens.
                route("/roadmap/gather-instead") {
                    install(WorldAdminPlugin)
                    post {
                        call.handleGatherInstead()
                    }
                    post("/clear") {
                        call.handleClearGatherInstead()
                    }
                }
                // "It makes nothing" on the DONE panel (MCO-727). Admin-only like the two above.
                route("/roadmap/makes-nothing") {
                    install(WorldAdminPlugin)
                    post {
                        call.handleMakesNothing()
                    }
                }
                // The manual ordering editor (MCO-302). Admin-only for the reason above it:
                // an ordering somebody asserts sequences the world's projects for everyone who
                // opens the roadmap. The GETs are behind the same gate because they are the
                // editor's own fragments — a member who cannot write has no use for the form.
                route("/roadmap/ordering") {
                    install(WorldAdminPlugin)
                    post {
                        call.handleAddManualOrdering()
                    }
                    get("/form") {
                        call.handleGetOrderingForm()
                    }
                    get("/search") {
                        call.handleSearchOrderingCandidates()
                    }
                    get("/pick") {
                        call.handlePickOrderingProject()
                    }
                    // Keyed by the row's own id rather than by the project pair, because this
                    // is the world's roster: it is reached without a {projectId} in the path,
                    // so ProjectDependencyItemPlugin's (project, dependency) lookup has nothing
                    // to work from. Both writes scope to the world in SQL instead.
                    route("/{orderingId}") {
                        get("/edit") {
                            call.handleGetOrderingEditForm()
                        }
                        post {
                            call.handleUpdateManualOrdering()
                        }
                        method(HttpMethod.Delete) {
                            handle {
                                call.handleDeleteManualOrdering()
                            }
                        }
                    }
                }
                route("/projects") {
                    // Creating a project is an admin's call (MCO-626). On the method node only:
                    // a plugin on `/projects` itself would gate every member route beneath it.
                    method(HttpMethod.Post) {
                        install(WorldAdminPlugin)
                        handle {
                            call.handleCreateProject()
                        }
                    }
                    // Grouped so the role gate and the upload cap both run as plugins, ahead of
                    // the body read: a member is refused before the server buffers the file
                    // (MCO-345, MCO-626). The URLs are unchanged.
                    route("/from-schematic") {
                        install(WorldAdminPlugin)
                        limitSchematicUploads()
                        post("/review") {
                            call.handleReviewSchematic()
                        }
                        post {
                            call.handleCreateProjectFromSchematic()
                        }
                    }
                    route("/farm") {
                        install(WorldAdminPlugin)
                        post {
                            call.handleRecordExistingFarm()
                        }
                    }
                    route("/{projectId}") {
                        install(ProjectParamPlugin)
                        // The project page, its fragments and every mutation on it: the routes
                        // the speed work measures (MCO-635).
                        install(ServerTiming)
                        get {
                            call.handleGetProject()
                        }
                        route("/checklist") {
                            get { call.handleGetChecklist() }
                            route("/tick") {
                                install(CountsFollowChestsPlugin)
                                patch { call.handleTickChecklistLine() }
                            }
                        }
                        get("/detail-content") {
                            call.handleGetDetailContent()
                        }
                        method(HttpMethod.Delete) {
                            install(WorldAdminPlugin)
                            handle {
                                call.handleDeleteProject()
                            }
                        }
                        // Opens the batch review wizard for the designs ticked on the plan
                        // (MCO-459). Creates nothing itself, but every step of the wizard is an
                        // import, which is admin-only, so the way in is too (MCO-626).
                        route("/farm-suggestions/import") {
                            install(WorldAdminPlugin)
                            post {
                                call.handleStartFarmSuggestionImport()
                            }
                        }
                        // Taking an item out of the "Worth a farm" panel for the whole world
                        // (MCO-407). Admin-gated here rather than in the handler, and admin
                        // rather than member because it overrides the world's farm-scale
                        // threshold, which is admin-only to edit for the same reason.
                        route("/farm-suggestions/dismissals/{itemId}") {
                            install(WorldAdminPlugin)
                            post {
                                call.handleDismissFarmSuggestion()
                            }
                            delete {
                                call.handleRestoreFarmSuggestion()
                            }
                        }
                        // Participant-level like /meta: what is here changes how the project
                        // counts, which any member can already do by hand. The page draws its
                        // danger zone for admins only; the DELETE above holds that line.
                        route("/settings") {
                            get { call.handleGetProjectSettings() }
                            patch("/storage-tracked") { call.handleSetStorageTracked() }
                            // Participant-level like /meta/state, which these go through (MCO-732).
                            post("/pause") { call.handlePauseProject() }
                            post("/shelve") { call.handleShelveProject() }
                            post("/decommission") { call.handleDecommissionProject() }
                        }
                        // Participant-level: inside a project, members can do what admins can
                        // (docs-business, "Admin is for the real hard stuff"; MCO-626).
                        route("/meta") {
                            // Name and location from the header's one Edit form (MCO-735).
                            patch { call.handleUpdateProjectDetails() }
                            // The header's state buttons and Next up's Mark done.
                            patch("/state") { call.handleUpdateProjectStateInline() }
                        }
                        route("/productions") {
                            get("/panel") {
                                call.handleGetProductionsPanel()
                            }
                            post {
                                call.handleUpsertProjectProduction()
                            }
                            route("/{productionId}") {
                                install(ProjectProductionItemParamPlugin)
                                delete {
                                    call.handleDeleteProjectProduction()
                                }
                            }
                            // What a built farm uses (MCO-452). Participant-level like what it
                            // makes: inside a project members do what admins do (MCO-626).
                            route("/uses") {
                                get("/panel") { call.handleGetUsesPanel() }
                                post { call.handleUpsertProjectUse() }
                                route("/{useId}") {
                                    install(ProjectProductionUseParamPlugin)
                                    delete { call.handleDeleteProjectUse() }
                                }
                            }
                        }
                        route("/resources") {
                            // World-membership gate (MCO-247) now lives at the /{worldId}
                            // level above, covering this whole resource-mutation family too.
                            // Participant-level like the rest of a project's list: replacing it is
                            // project work, and the old list is one upload away (MCO-626).
                            route("/from-schematic") {
                                limitSchematicUploads()
                                post {
                                    call.handleAddResourcesFromSchematic()
                                }
                            }
                            route("/gathering") {
                                post {
                                    call.handleCreateResourceGatheringItem()
                                }
                                // The undo of a removal (MCO-615): the removed row, put back.
                                post("/restore") {
                                    call.handleRestoreResourceGatheringItem()
                                }
                                route("/{resourceGatheringId}") {
                                    install(ResourceGatheringIdParamPlugin)
                                    post("/adopt") {
                                        call.handleAdoptMeasurement()
                                    }
                                    patch("/required") {
                                        call.handleUpdateResourceRequiredAmount()
                                    }
                                    patch("/ignore") {
                                        call.handleToggleResourceGatheringIgnored()
                                    }
                                    patch("/variant") {
                                        call.handleSwapResourceGatheringVariant()
                                    }
                                    get("/detail-panel") {
                                        call.handleGetResourceDetailPanel()
                                    }
                                    patch("/source") {
                                        call.handleSetResourceSource()
                                    }
                                    delete("/source") {
                                        call.handleClearResourceSource()
                                    }
                                    delete {
                                        call.handleDeleteResourceGatheringItem()
                                    }
                                }
                            }
                        }
                        route("/tasks") {
                            post {
                                call.handleCreateActionTask()
                            }
                            route("/{taskId}") {
                                install(ActionTaskParamPlugin)
                                patch("/complete") {
                                    call.handleCompleteActionTask()
                                }
                                // One step up or down the plan (MCO-736).
                                patch("/move") {
                                    call.handleMoveTask()
                                }
                                delete {
                                    call.handleDeleteActionTask()
                                }
                            }
                        }
                        route("/plan") {
                            // The Gathering block's own step up or down the plan (MCO-736).
                            patch("/order/gathering") { call.handleMoveGathering() }
                            // "Not yet" on the Ready to mark done offer (MCO-737).
                            post("/ready/dismiss") { call.handleDismissReadyOffer() }
                            route("/progress") {
                                install(CountsFollowChestsPlugin)
                                patch { call.handleUpdatePlanProgress() }
                            }
                            // Log / Stop working: the same line in its other form. No write —
                            // the working set is view state (see handleGetPlanRow).
                            get("/row/{itemId}") {
                                call.handleGetPlanRow()
                            }
                            // An "N more" fold's chips, on its first open (MCO-819).
                            get("/fold/{key}") {
                                call.handleGetPlanFold()
                            }
                            route("/chain/{itemId}") {
                                get { call.handleGetDrillChain() }
                                get("/sources") { call.handleGetNodePicker() }
                                post("/pin") { call.handlePinSource() }
                                post("/tag") { call.handleResolveTagMember() }
                                delete("/override") { call.handleClearOverride() }
                                // MCO-249: "Report a wrong source". The form reads the plan; the
                                // POST writes a report, so it is limited per player.
                                get("/report") { call.handleGetSourceReportForm() }
                                rateLimited(SeamRateLimit.SOURCE_REPORT_BURST) {
                                    rateLimited(SeamRateLimit.SOURCE_REPORT_SUSTAINED) {
                                        post("/report") { call.handleSubmitSourceReport() }
                                    }
                                }
                            }
                            // MCO-507: the folded tail of small questions, answered in one
                            // action. Ordinary tag-member overrides — the same writes /chain's
                            // /tag makes, which is the point — so the same world-participant
                            // gate above covers them.
                            route("/attention/bulk") {
                                get { call.handleGetBulkAnswerControl() }
                                post { call.handleBulkAnswerFoldedQuestions() }
                                delete { call.handleUndoBulkAnswer() }
                            }
                        }
                    }
                }
                route("/settings") {
                    install(WorldAdminPlugin)
                    get {
                        call.handleGetWorldSettings()
                    }
                    // The General section's one Save (MCO-731). It replaced the per-field routes
                    // for name, description, threshold and wood species, which are gone.
                    patch("/general") {
                        call.handleUpdateWorldGeneral()
                    }
                    patch("/version") {
                        call.handleUpdateWorldVersion()
                    }
                    get("/version/impact") {
                        call.handleGetWorldVersionImpact()
                    }
                    method(HttpMethod.Delete) {
                        install(WorldOwnerPlugin)
                        handle {
                            call.handleDeleteWorld()
                        }
                    }
                    route("/discord") {
                        post {
                            call.handleConnectDiscord()
                        }
                        delete("/{subscriptionId}") {
                            call.handleDisconnectDiscord()
                        }
                    }
                    route("/reporter") {
                        post {
                            call.handleMintReporterToken()
                        }
                        delete("/{tokenId}") {
                            call.handleRevokeReporterToken()
                        }
                    }
                    route("/members") {
                        route("/invitations") {
                            post {
                                call.handleCreateInvitation()
                            }
                            route("/{inviteId}") {
                                install(InviteParamPlugin)
                                delete {
                                    call.handleCancelInvitation()
                                }
                            }
                        }
                        route("/{memberId}") {
                            install(WorldMemberParamPlugin)
                            patch("/role") {
                                call.handleUpdateWorldMemberRole()
                            }
                            delete {
                                call.handleRemoveWorldMember()
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun ApplicationCall.handleGetHome() {
        val user = getUser()
        val supportedVersions = GetSupportedVersionsStep.getSupportedVersions()

        handlePipeline(
            onSuccess = { (worlds, invitations, heroPeek) ->
                respondHtml(worldListPage(user, worlds, supportedVersions, invitations, heroPeek))
            }
        ) {
            val worlds = GetPermittedWorldsStep.run(GetPermittedWorldsInput(userId = user.id))
            val invitations = GetUserInvitationsStep.run(user.id)
            val heroPeek = worlds.firstOrNull()
                ?.let { GetWorldProjectPeekStep().run(it.id) }
                ?: emptyList()
            Triple(worlds, invitations, heroPeek)
        }
    }
}