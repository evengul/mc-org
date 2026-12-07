package app.mcorg.pipeline.idea.validators

import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.ValidationFailure
import io.ktor.http.*

/**
 * Difficulty is optional, for saving and for sharing alike (MCO-447): blank is no difficulty. Only a
 * value that is not a difficulty is refused.
 */
object ValidateIdeaDifficultyStep : Step<Parameters, ValidationFailure, IdeaDifficulty?> {
    override suspend fun process(input: Parameters): Result<ValidationFailure, IdeaDifficulty?> {
        val difficulty = input["difficulty"]

        if (difficulty.isNullOrBlank()) {
            return Result.Success(null)
        }

        if (!IdeaDifficulty.entries.any { it.name == difficulty }) {
            return Result.Failure(ValidationFailure.InvalidValue("difficulty", IdeaDifficulty.entries.map { it.name }))
        }

        return Result.Success(IdeaDifficulty.valueOf(difficulty))
    }
}
