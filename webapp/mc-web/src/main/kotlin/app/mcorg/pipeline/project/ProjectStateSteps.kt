package app.mcorg.pipeline.project

import app.mcorg.presentation.templated.dsl.label
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import io.ktor.http.Parameters
import java.sql.Types

object ValidateProjectStateInputStep : Step<Parameters, AppFailure.ValidationError, ProjectState> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, ProjectState> {
        val state = ValidationSteps.validateCustom<AppFailure.ValidationError, String?>(
            "state", "Invalid project state",
            errorMapper = { AppFailure.ValidationError(listOf(it)) },
            predicate = { !it.isNullOrBlank() && runCatching { ProjectState.valueOf(it.uppercase()) }.isSuccess }
        ).process(input["state"])

        return state.map { ProjectState.valueOf(it!!.uppercase()) }
    }
}

/**
 * Why a project was decommissioned (MCO-541). "Moved base 2026-09" and "broken since 1.21.4" are
 * different facts, and six months on nothing else records which.
 *
 * Optional, and blank means no reason. Read on every state change because the state form carries it whatever the target,
 * but [UpdateProjectStateStep] only stores it when the target is DECOMMISSIONED.
 */
object ValidateStateReasonInputStep : Step<Parameters, AppFailure.ValidationError, String?> {
    const val MAX_LENGTH = 200

    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, String?> {
        val reason = input["reason"]?.trim()?.takeIf { it.isNotEmpty() } ?: return Result.success(null)
        return if (reason.length <= MAX_LENGTH) {
            Result.success(reason)
        } else {
            Result.failure(
                AppFailure.ValidationError(
                    listOf(ValidationFailure.CustomValidation("reason", "Keep the reason to $MAX_LENGTH characters"))
                )
            )
        }
    }
}

object GetProjectStateStep : Step<Int, AppFailure, ProjectState> {
    override suspend fun process(input: Int): Result<AppFailure, ProjectState> {
        return DatabaseSteps.query<Int, ProjectState?>(
            sql = SafeSQL.select("SELECT state FROM projects WHERE id = ?"),
            parameterSetter = { statement, projectId -> statement.setInt(1, projectId) },
            resultMapper = { resultSet ->
                if (resultSet.next()) ProjectState.valueOf(resultSet.getString("state")) else null
            }
        ).process(input).flatMap {
            if (it == null) Result.failure(AppFailure.DatabaseError.NotFound)
            else Result.success(it)
        }
    }
}

data class ValidateStateTransitionStep(val current: ProjectState) : Step<ProjectState, AppFailure.ValidationError, ProjectState> {
    override suspend fun process(input: ProjectState): Result<AppFailure.ValidationError, ProjectState> {
        return if (current.canTransitionTo(input)) {
            Result.success(input)
        } else {
            Result.failure(
                AppFailure.ValidationError(
                    listOf(ValidationFailure.CustomValidation("state", "A ${current.label.lowercase()} project can't be ${input.label.lowercase()}."))
                )
            )
        }
    }
}

/**
 * Writes the new state, plus what a state carries with it.
 *
 * * `completed_at` is stamped on reaching DONE — **except from DECOMMISSIONED** (MCO-541). A farm
 *   coming back online is the same farm, not a second completion, so the date it was first
 *   finished stays. The CASE reads `state` as the row's value *before* this update.
 * * `decommissioned_at` and [reason] are written on entering DECOMMISSIONED, and left alone on
 *   every other transition: that a project once stopped, and why, is history rather than state.
 */
data class UpdateProjectStateStep(
    val projectId: Int,
    val reason: String? = null,
) : Step<ProjectState, AppFailure.DatabaseError, ProjectState> {
    override suspend fun process(input: ProjectState): Result<AppFailure.DatabaseError, ProjectState> {
        return DatabaseSteps.update<ProjectState>(
            sql = SafeSQL.update("""
                UPDATE projects
                SET state = ?,
                    completed_at = CASE WHEN ? = 'DONE' AND state <> 'DECOMMISSIONED' THEN NOW() ELSE completed_at END,
                    decommissioned_at = CASE WHEN ? = 'DECOMMISSIONED' THEN NOW() ELSE decommissioned_at END,
                    decommission_reason = CASE WHEN ? = 'DECOMMISSIONED' THEN ? ELSE decommission_reason END,
                    updated_at = NOW()
                WHERE id = ?
            """),
            parameterSetter = { statement, state ->
                statement.setString(1, state.name)
                statement.setString(2, state.name)
                statement.setString(3, state.name)
                statement.setString(4, state.name)
                if (reason != null) statement.setString(5, reason) else statement.setNull(5, Types.VARCHAR)
                statement.setInt(6, projectId)
            }
        ).process(input).map { input }
    }
}
