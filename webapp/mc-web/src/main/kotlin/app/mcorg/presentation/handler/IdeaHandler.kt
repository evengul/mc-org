package app.mcorg.presentation.handler

import app.mcorg.pipeline.idea.createfragments.handleGetAuthorFields
import app.mcorg.pipeline.idea.createfragments.handleGetCreateCategoryFields
import app.mcorg.pipeline.idea.createfragments.handleGetItemRequirementFields
import app.mcorg.pipeline.idea.createfragments.handleGetTeamMemberField
import app.mcorg.pipeline.idea.createfragments.handleGetVersionFields
import app.mcorg.pipeline.idea.createfragments.handleParseLitematica
import app.mcorg.pipeline.idea.draft.handleCreateDraft
import app.mcorg.pipeline.idea.draft.handleDeleteDraft
import app.mcorg.pipeline.idea.draft.handleGetDraftList
import app.mcorg.pipeline.idea.draft.handleGetDraftWizard
import app.mcorg.pipeline.idea.draft.handlePublishDraft
import app.mcorg.pipeline.idea.draft.handleSaveDraftForm
import app.mcorg.pipeline.idea.draft.handleRevertIdeaToDraft
import app.mcorg.pipeline.idea.handleClearCategoryFilters
import app.mcorg.pipeline.idea.handleGetCategoryFilters
import app.mcorg.pipeline.idea.handleGetIdeas
import app.mcorg.pipeline.idea.handleSearchIdeas
import app.mcorg.pipeline.idea.single.handleCreateIdeaComment
import app.mcorg.pipeline.idea.single.handleDeleteIdea
import app.mcorg.pipeline.idea.single.handleDeleteIdeaComment
import app.mcorg.pipeline.idea.single.handleFavouriteIdea
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.pipeline.idea.single.handlePublishIdeaToHub
import app.mcorg.pipeline.project.handleGetSelectWorldForIdeaImportFragment
import app.mcorg.pipeline.project.handleImportIdea
import app.mcorg.pipeline.project.handleReviewIdeaImport
import app.mcorg.presentation.plugins.IdeaCommentAuthorPlugin
import app.mcorg.presentation.plugins.IdeaCommentParamPlugin
import app.mcorg.presentation.plugins.IdeaOwnerPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.presentation.plugins.IdeaPublisherPlugin
import app.mcorg.presentation.plugins.IdeaVisibilityPlugin
import app.mcorg.presentation.plugins.limitSchematicUploads
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.method
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

class IdeaHandler {
    fun Route.ideaRoutes() {
        // The library moved from /ideas to /designs (MCO-642). There is no redirect from the old
        // address: no one outside Seam linked to it yet.
        route("/designs") {
            get {
                call.handleGetIdeas()
            }

            get("/search") {
                call.handleSearchIdeas()
            }

            route("/filters") {
                get("/clear") {
                    call.handleClearCategoryFilters()
                }
                get("/{category}") {
                    call.handleGetCategoryFilters()
                }
            }

            // Draft-based creation flow (replaces session-based wizard).
            // Open to every signed-in user (MCO-291): a draft is personal, and gating creation is
            // what kept the idea bank empty. Publishing to the hub is the privileged step instead.
            route("/create") {
                get {
                    call.handleGetDraftList()
                }
                post {
                    call.handleCreateDraft()
                }
                // Fragment endpoints the create form swaps in as you change category, author type
                // or version range. Not legacy — the single-page form drives all of these.
                get("/fields/{category}") {
                    call.handleGetCreateCategoryFields()
                }
                get("/author-fields") {
                    call.handleGetAuthorFields()
                }
                get("/team-member-field") {
                    call.handleGetTeamMemberField()
                }
                get("/version-fields") {
                    call.handleGetVersionFields()
                }
                get("/item-requirement-field") {
                    call.handleGetItemRequirementFields()
                }
                route("/litematic") {
                    limitSchematicUploads()
                    post {
                        call.handleParseLitematica()
                    }
                }
            }

            // Draft routes. Every handler here scopes its query by the calling user's id, so a
            // draft is only ever reachable by its owner.
            route("/drafts") {
                route("/{draftId}") {
                    get("/edit") {
                        call.handleGetDraftWizard()
                    }
                    post("/save") {
                        call.handleSaveDraftForm()
                    }
                    post("/publish") {
                        call.handlePublishDraft()
                    }
                    delete {
                        call.handleDeleteDraft()
                    }
                }
            }

            route("/{ideaId}") {
                install(IdeaParamPlugin)
                // Must come after IdeaParamPlugin — it reads the id that plugin resolves.
                install(IdeaVisibilityPlugin)
                get {
                    call.handleGetIdea()
                }
                route("/import") {
                    get("/select") {
                        call.handleGetSelectWorldForIdeaImportFragment()
                    }
                    get("/review") {
                        call.handleReviewIdeaImport()
                    }
                    post {
                        call.handleImportIdea()
                    }
                }
                put("/favourite") {
                    call.handleFavouriteIdea()
                }
                route("/public") {
                    install(IdeaPublisherPlugin)
                    patch {
                        call.handlePublishIdeaToHub()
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

                // Ownership is enforced inside the handler; no role needed to pull your own idea
                // back to a draft.
                route("/revert") {
                    post {
                        call.handleRevertIdeaToDraft()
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
