package app.mcorg.presentation.plugins

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.setIdeaCommentId
import app.mcorg.presentation.utils.setIdeaId
import app.mcorg.presentation.utils.setInviteId
import app.mcorg.presentation.utils.setProjectDependencyId
import app.mcorg.presentation.utils.setProjectId
import app.mcorg.presentation.utils.setProjectProductionItemId
import app.mcorg.presentation.utils.setProjectProductionUseId
import app.mcorg.presentation.utils.setResourceGatheringId
import app.mcorg.presentation.utils.setTaskId
import app.mcorg.presentation.utils.setWorldId
import app.mcorg.presentation.utils.setWorldMemberId
import com.github.benmanes.caffeine.cache.Cache
import io.ktor.server.application.createRouteScopedPlugin

/*
 * An id that is not a number is answered exactly like one that does not exist (MCO-158). Nothing
 * lives at `/worlds/1/projects/settings`, and a 400 tells the person who typed it nothing.
 */

val WorldParamPlugin = createRouteScopedPlugin("WorldParamPlugin") {
    onUnansweredCall { call ->
        val worldId = call.parameters["worldId"]?.toIntOrNull()
        if (worldId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val checkResult = cachedEnsureExists(
                CacheManager.worldExists,
                worldId,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM world WHERE id = ?)"),
                worldId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setWorldId(worldId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val ProjectParamPlugin = createRouteScopedPlugin("ParamPlugin") {
    onUnansweredCall { call ->
        val worldId = call.getWorldId()
        val projectId = call.parameters["projectId"]?.toIntOrNull()
        if (projectId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$worldId:$projectId"
            val checkResult = cachedEnsureExists(
                CacheManager.projectExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM projects WHERE id = ? AND world_id = ?)"),
                projectId, worldId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setProjectId(projectId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val ActionTaskParamPlugin = createRouteScopedPlugin("TaskParamPlugin") {
    onUnansweredCall { call ->
        val projectId = call.getProjectId()
        val taskId = call.parameters["taskId"]?.toIntOrNull()
        if (taskId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$projectId:$taskId"
            val checkResult = cachedEnsureExists(
                CacheManager.taskExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM action_task WHERE id = ? AND project_id = ?)"),
                taskId, projectId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setTaskId(taskId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val ResourceGatheringIdParamPlugin = createRouteScopedPlugin("ResourceGatheringIdParamPlugin") {
    onUnansweredCall { call ->
        val projectId = call.getProjectId()
        val resourceGatheringId = call.parameters["resourceGatheringId"]?.toIntOrNull()
        if (resourceGatheringId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$projectId:$resourceGatheringId"
            val checkResult = cachedEnsureExists(
                CacheManager.resourceGatheringExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM resource_gathering WHERE id = ? AND project_id = ?)"),
                resourceGatheringId, projectId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setResourceGatheringId(resourceGatheringId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val InviteParamPlugin = createRouteScopedPlugin("InviteParamPlugin") {
    onUnansweredCall { call ->
        val inviteId = call.parameters["inviteId"]?.toIntOrNull()
        if (inviteId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val checkResult = cachedEnsureExists(
                CacheManager.inviteExists,
                inviteId,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM invites WHERE id = ?)"),
                inviteId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setInviteId(inviteId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val WorldMemberParamPlugin = createRouteScopedPlugin("MemberParamPlugin") {
    onUnansweredCall { call ->
        val worldId = call.getWorldId()
        val memberId = call.parameters["memberId"]?.toIntOrNull()
        if (memberId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$memberId:$worldId"
            val checkResult = cachedEnsureExists(
                CacheManager.worldMemberExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM world_members WHERE user_id = ? AND world_id = ?)"),
                memberId, worldId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setWorldMemberId(memberId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val ProjectProductionItemParamPlugin = createRouteScopedPlugin("ProjectProductionItemParamPlugin") {
    onUnansweredCall { call ->
        val projectId = call.getProjectId()
        val itemId = call.parameters["productionId"]?.toIntOrNull()
        if (itemId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$itemId:$projectId"
            val checkResult = cachedEnsureExists(
                CacheManager.projectProductionItemExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM project_productions WHERE id = ? AND project_id = ?)"),
                itemId, projectId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setProjectProductionItemId(itemId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

/**
 * One row of what a project's farm uses (MCO-452), which must belong to the project in the path.
 * Uncached, unlike the production rows: a use is removed far more often than it is looked up, and
 * a positive cache would answer for a row already deleted.
 */
val ProjectProductionUseParamPlugin = createRouteScopedPlugin("ProjectProductionUseParamPlugin") {
    onUnansweredCall { call ->
        val projectId = call.getProjectId()
        val useId = call.parameters["useId"]?.toIntOrNull()
        if (useId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val exists = DatabaseSteps.query<Pair<Int, Int>, Boolean>(
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM project_production_uses WHERE id = ? AND project_id = ?)"),
                { statement, (use, project) ->
                    statement.setInt(1, use)
                    statement.setInt(2, project)
                },
                resultMapper = { rs -> rs.next() && rs.getBoolean(1) }
            ).process(useId to projectId)
            when {
                exists is Result.Success && exists.value -> call.setProjectProductionUseId(useId)
                exists is Result.Failure -> call.defaultHandleError(exists.error)
                else -> call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            }
        }
    }
}

val ProjectDependencyItemPlugin = createRouteScopedPlugin("ProjectDependencyItemPlugin") {
    onUnansweredCall { call ->
        val projectId = call.getProjectId()
        val dependencyId = call.parameters["dependencyId"]?.toIntOrNull()
        if (dependencyId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val cacheKey = "$projectId:$dependencyId"
            val checkResult = cachedEnsureExists(
                CacheManager.projectDependencyExists,
                cacheKey,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM project_dependencies WHERE project_id = ? AND depends_on_project_id = ?)"),
                projectId, dependencyId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setProjectDependencyId(dependencyId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

val IdeaParamPlugin = createRouteScopedPlugin("IdeaParamPlugin") {
    onUnansweredCall { call ->
        val ideaId = call.parameters["ideaId"]?.toIntOrNull()
        if (ideaId == null) {
            call.respondDesignNotFound()
        } else {
            val checkResult = cachedEnsureExists(
                CacheManager.ideaExists,
                ideaId,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM ideas WHERE id = ? AND is_active = TRUE)"),
                ideaId
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setIdeaId(ideaId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.respondDesignNotFound()
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

/**
 * Resolves `{commentId}` and verifies it belongs to the `{ideaId}` in the same path.
 *
 * The `AND idea_id = ?` is load-bearing (MCO-351). Without it any visible idea id paired with any
 * comment id resolved, so `/designs/1/comments/{n}` in a loop reached every comment in the hub. It
 * only bounds *reachability* — who may act on a comment they can reach is [IdeaCommentAuthorPlugin].
 */
val IdeaCommentParamPlugin = createRouteScopedPlugin("IdeaCommentParamPlugin") {
    onUnansweredCall { call ->
        val commentId = call.parameters["commentId"]?.toIntOrNull()
        val ideaId = call.parameters["ideaId"]?.toIntOrNull()
        if (commentId == null || ideaId == null) {
            call.defaultHandleError(AppFailure.DatabaseError.NotFound)
        } else {
            val checkResult = cachedEnsureExists(
                CacheManager.ideaCommentExists,
                ideaId to commentId,
                SafeSQL.select("SELECT EXISTS(SELECT 1 FROM idea_comments WHERE id = ? AND idea_id = ?)"),
                commentId,
                ideaId,
            )
            if (checkResult is Result.Success && checkResult.value) {
                call.setIdeaCommentId(commentId)
            } else if ((checkResult is Result.Success && !checkResult.value) || (checkResult is Result.Failure && checkResult.error is AppFailure.DatabaseError.NotFound)) {
                call.defaultHandleError(AppFailure.DatabaseError.NotFound)
            } else {
                call.defaultHandleError(checkResult.errorOrNull()!!)
            }
        }
    }
}

/**
 * Check cache first for existence. On cache miss, query the database and populate the cache.
 * Only caches positive (exists=true) results from the DB to avoid caching deletions incorrectly.
 */
private suspend fun <K : Any> cachedEnsureExists(
    cache: Cache<K, Boolean>,
    cacheKey: K,
    sql: SafeSQL,
    vararg ids: Int
): Result<AppFailure.DatabaseError, Boolean> {
    // Cache hit
    cache.getIfPresent(cacheKey)?.let { return Result.success(it) }

    // Cache miss - query DB
    val step = DatabaseSteps.query<List<Int>, Boolean>(
        sql,
        { statement, input -> input.forEachIndexed { index, id -> statement.setInt(index + 1, id) } },
        resultMapper = { rs -> rs.next() && rs.getBoolean(1) }
    )
    val result = step.process(ids.toList())

    // Only cache true results (entity exists). False results could be due to
    // a race with creation, so we let those re-check on next request.
    if (result is Result.Success && result.value) {
        cache.put(cacheKey, true)
    }

    return result
}
