package app.mcorg.presentation.handler

import app.mcorg.pipeline.idea.form.handleGetMaterialsSummary
import app.mcorg.pipeline.idea.form.handleAddWayToBuildIt
import app.mcorg.pipeline.idea.images.handleAddDesignImage
import app.mcorg.pipeline.idea.images.handleDesignImageDetails
import app.mcorg.pipeline.idea.images.handleFocusDesignImage
import app.mcorg.pipeline.idea.images.handlePlaceDesignImage
import app.mcorg.pipeline.idea.images.handleRemoveDesignImage
import app.mcorg.presentation.plugins.limitFileUploads
import app.mcorg.storage.FileKind
import app.mcorg.pipeline.idea.createfragments.handleGetCreateCategoryFields
import app.mcorg.pipeline.idea.createfragments.handleGetCreditNameField
import app.mcorg.pipeline.idea.createfragments.handleAcceptLitematicReview
import app.mcorg.pipeline.idea.createfragments.handleParseLitematica
import app.mcorg.pipeline.idea.form.handleCreateDesign
import app.mcorg.pipeline.idea.form.handleOpenDesignLibrary
import app.mcorg.pipeline.idea.form.handleGetEditDesignForm
import app.mcorg.pipeline.idea.form.handleGetNewDesignForm
import app.mcorg.pipeline.idea.form.handleUpdateDesign
import app.mcorg.pipeline.idea.handleGetIdeas
import app.mcorg.pipeline.idea.review.handleApproveDesign
import app.mcorg.pipeline.idea.review.handleGetReviewQueue
import app.mcorg.pipeline.idea.review.handleGetReviewSection
import app.mcorg.pipeline.idea.review.handleGetSendBackForm
import app.mcorg.pipeline.idea.review.handleSendBackDesign
import app.mcorg.pipeline.idea.review.handleSubmitDesignForReview
import app.mcorg.pipeline.idea.review.handleWithdrawDesignFromReview
import app.mcorg.presentation.plugins.IdeaReviewerPlugin
import app.mcorg.pipeline.idea.single.handleCreateIdeaComment
import app.mcorg.pipeline.idea.single.handleDeleteIdea
import app.mcorg.pipeline.idea.single.handleDeleteIdeaComment
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.pipeline.idea.single.handleMakeIdeaPrivate
import app.mcorg.pipeline.idea.single.handlePublishIdeaToHub
import app.mcorg.pipeline.idea.single.handleShareWithWorld
import app.mcorg.pipeline.idea.single.handleStopSharingWithWorld
import app.mcorg.pipeline.project.handleImportIdea
import app.mcorg.pipeline.project.handleReviewIdeaImport
import app.mcorg.presentation.plugins.IdeaCommentAuthorPlugin
import app.mcorg.presentation.plugins.IdeaCommentParamPlugin
import app.mcorg.presentation.plugins.IdeaEditorPlugin
import app.mcorg.presentation.plugins.IdeaOwnerPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.presentation.plugins.IdeaPublisherPlugin
import app.mcorg.presentation.plugins.IdeaVisibilityPlugin
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.presentation.plugins.limitSchematicUploads
import app.mcorg.presentation.plugins.rateLimited
import app.mcorg.presentation.plugins.readableSignedOut
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import app.mcorg.pipeline.idea.form.handleSearchDesignSource
import app.mcorg.pipeline.idea.form.handleFillNewDesignFromSource
import app.mcorg.pipeline.idea.form.handleFillDesignFromSource
import io.ktor.server.routing.method
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

class IdeaHandler {
    fun Route.ideaRoutes() {
        // The library moved from /ideas to /designs (MCO-642). There is no redirect from the old
        // address: no one outside Seam linked to it yet.
        //
        // The catalog and a shared design can be read signed out (MCO-691): `readableSignedOut`
        // marks those two GETs, and every other route here keeps AuthPlugin's redirect. Each is a
        // database read for anyone, so the limit sits on all of /designs, above IdeaParamPlugin
        // and IdeaVisibilityPlugin, where a refused call has read nothing yet. It counts only
        // calls with no player (rate-limiting.md).
        rateLimited(SeamRateLimit.DESIGN_READ_SIGNED_OUT) {
            route("/designs") {
                readableSignedOut {
                    call.handleGetIdeas()
                }

                // Open to every signed-in user (MCO-291): a new design is private, and gating creation is
                // what kept the idea bank empty. Sharing with the community is the privileged step.
                // There are no drafts (MCO-640): GET is always a blank form, and POST saves a design.
                route("/create") {
                    get {
                        call.handleGetNewDesignForm()
                    }
                    post {
                        call.handleCreateDesign()
                    }
                    // Fragment endpoints the create form swaps in as you change category or add a credit
                    // name. Not legacy — the single-page form drives all of these.
                    get("/fields/{category}") {
                        call.handleGetCreateCategoryFields()
                    }
                    get("/credit-name-field") {
                        call.handleGetCreditNameField()
                    }
                    // The Materials summary, re-rendered as the list changes (MCO-645).
                    post("/materials-summary") {
                        call.handleGetMaterialsSummary()
                    }
                    // "It can be built another way": the ways and Materials, with one more (MCO-804).
                    post("/ways") {
                        call.handleAddWayToBuildIt()
                    }
                    // A design library searched from the form, and the form filled from a pick or a
                    // pasted link (MCO-845). Every call here is a call to the library.
                    rateLimited(SeamRateLimit.DESIGN_SOURCE) {
                        route("/source") {
                            get("/search") {
                                call.handleSearchDesignSource()
                            }
                            post {
                                call.handleFillNewDesignFromSource()
                            }
                        }
                    }
                    // The library button (MCO-884): the form back with a library's search open. It
                    // calls no library, so it is not behind the library's rate limit.
                    post("/library") {
                        call.handleOpenDesignLibrary()
                    }
                    route("/litematic") {
                        limitSchematicUploads()
                        post {
                            call.handleParseLitematica()
                        }
                        post("/accept") {
                            call.handleAcceptLitematicReview()
                        }
                    }
                }

                // The review queue (MCO-311, RV2). A literal segment, so it wins over /{ideaId}.
                route("/review") {
                    install(IdeaReviewerPlugin)
                    get {
                        call.handleGetReviewQueue()
                    }
                }

                route("/{ideaId}") {
                    install(IdeaParamPlugin)
                    // Must come after IdeaParamPlugin — it reads the id that plugin resolves.
                    install(IdeaVisibilityPlugin)
                    readableSignedOut {
                        call.handleGetIdea()
                    }
                    route("/import") {
                        get("/review") {
                            call.handleReviewIdeaImport()
                        }
                        post {
                            call.handleImportIdea()
                        }
                    }
                    // Edited in place (MCO-640): the design stays visible throughout.
                    route("/edit") {
                        install(IdeaEditorPlugin)
                        get {
                            call.handleGetEditDesignForm()
                        }
                        post {
                            call.handleUpdateDesign()
                        }
                        // A pasted Source link that is a library's design page (MCO-845).
                        rateLimited(SeamRateLimit.DESIGN_SOURCE) {
                            post("/source") {
                                call.handleFillDesignFromSource()
                            }
                        }
                    }
                    // A design's images (MCO-645). Changed at once, not with the form's Save. The
                    // editor check is installed ahead of the body limit's read, so nobody but the
                    // editor gets a file buffered.
                    route("/images") {
                        install(IdeaEditorPlugin)
                        route("") {
                            limitFileUploads(FileKind.IMAGE)
                            post {
                                call.handleAddDesignImage()
                            }
                        }
                        route("/{imageId}") {
                            post("/remove") {
                                call.handleRemoveDesignImage()
                            }
                            post("/place") {
                                call.handlePlaceDesignImage()
                            }
                            post("/focus") {
                                call.handleFocusDesignImage()
                            }
                            post("/details") {
                                call.handleDesignImageDetails()
                            }
                        }
                    }
                    route("/public") {
                        install(IdeaEditorPlugin)
                        install(IdeaPublisherPlugin)
                        patch {
                            call.handlePublishIdeaToHub()
                        }
                    }
                    // Review (MCO-311). Submitting and withdrawing are the author's call alone; a
                    // decision is a reviewer's. IdeaVisibilityPlugin above already lets a reviewer
                    // reach a waiting design and nobody else's private one.
                    route("/review") {
                        method(HttpMethod.Patch) {
                            install(IdeaOwnerPlugin)
                            handle {
                                call.handleSubmitDesignForReview()
                            }
                        }
                        route("/withdraw") {
                            install(IdeaOwnerPlugin)
                            patch {
                                call.handleWithdrawDesignFromReview()
                            }
                        }
                        method(HttpMethod.Get) {
                            install(IdeaReviewerPlugin)
                            handle {
                                call.handleGetReviewSection()
                            }
                        }
                        route("/approve") {
                            install(IdeaReviewerPlugin)
                            patch {
                                call.handleApproveDesign()
                            }
                        }
                        route("/send-back") {
                            install(IdeaReviewerPlugin)
                            get {
                                call.handleGetSendBackForm()
                            }
                            post {
                                call.handleSendBackDesign()
                            }
                        }
                    }
                    // Back to private. No publishing role needed: taking your own design off the hub
                    // is never the privileged step, and it is how a shared design gets out of what
                    // sharing needs.
                    route("/private") {
                        install(IdeaEditorPlugin)
                        patch {
                            call.handleMakeIdeaPrivate()
                        }
                    }
                    // A world share (MCO-774): the creator only, never a superadmin — handing a
                    // design to a world is its owner's call. Sharing also needs the creator in that
                    // world; withdrawing does not, so a world they have left can still lose it.
                    route("/shares/{worldId}") {
                        install(IdeaOwnerPlugin)
                        install(WorldParamPlugin)
                        method(HttpMethod.Put) {
                            install(WorldParticipantPlugin)
                            handle {
                                call.handleShareWithWorld()
                            }
                        }
                        delete {
                            call.handleStopSharingWithWorld()
                        }
                    }
                    patch("/archive") {
                        // Archive idea
                    }
                    // Owner only (MCO-624). Scoped to the delete, like the comment delete below: the
                    // routes beside it are open to other readers.
                    method(HttpMethod.Delete) {
                        install(IdeaOwnerPlugin)
                        handle {
                            call.handleDeleteIdea()
                        }
                    }

                    route("/comments") {
                        post {
                            call.handleCreateIdeaComment()
                        }
                        route("/{commentId}") {
                            install(IdeaCommentParamPlugin)
                            patch {
                                // Update comment
                            }
                            patch("/like") {
                                // Like comment
                            }
                            // Author / idea-owner / superadmin only (MCO-351). Scoped to the delete
                            // rather than the whole {commentId} route because a future "like" must
                            // stay open to any reader — but an edit, when it lands, belongs in here.
                            method(HttpMethod.Delete) {
                                install(IdeaCommentAuthorPlugin)
                                handle {
                                    call.handleDeleteIdeaComment()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
