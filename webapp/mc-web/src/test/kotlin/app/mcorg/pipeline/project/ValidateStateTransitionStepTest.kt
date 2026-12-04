package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ValidateStateTransitionStepTest {

    @Test
    fun `a refused transition names both states in words, never the enum`() = runBlocking {
        val result = ValidateStateTransitionStep(ProjectState.PENDING).process(ProjectState.DONE)

        val failure = assertIs<Result.Failure<AppFailure.ValidationError>>(result).error
        val message = (failure.errors.single() as ValidationFailure.CustomValidation).message
        assertEquals("A pending project can't be done.", message)
    }

    @Test
    fun `an allowed transition passes the target through`() = runBlocking {
        val result = ValidateStateTransitionStep(ProjectState.ACTIVE).process(ProjectState.DONE)
        assertEquals(ProjectState.DONE, assertIs<Result.Success<ProjectState>>(result).value)
    }
}
