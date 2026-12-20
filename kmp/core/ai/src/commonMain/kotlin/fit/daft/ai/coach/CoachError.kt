package fit.daft.ai.coach

/**
 * Error with an AI/MCP wire [code] (e.g. `bad-request`, `bad-key`, `no-health`, `refused`, `failed`).
 * Port of `src/coach/error.js`.
 */
class CoachError(
    message: String,
    val code: String = "failed",
    cause: Throwable? = null,
) : RuntimeException(message, cause)
