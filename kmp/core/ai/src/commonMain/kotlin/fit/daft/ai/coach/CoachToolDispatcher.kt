package fit.daft.ai.coach

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Dispatches all 14 AI/MCP tools to [CoachReadTools], [CoachWriteTools], and [CoachNoteTools].
 * Matches `src/coach/bridge.js`.
 */
class CoachToolDispatcher(
    private val source: CoachSource,
    private val readTools: CoachReadTools = CoachReadTools(source),
    private val writeTools: CoachWriteTools = CoachWriteTools(source, readTools),
    private val noteTools: CoachNoteTools = CoachNoteTools(source),
) {
    suspend fun call(
        tool: String,
        args: JsonObject,
        scopes: Collection<String>,
    ): JsonElement = when (tool) {
        "get_athlete" -> readTools.getAthlete(scopes)
        "list_rides" -> readTools.listRides(args)
        "get_ride_analysis" -> readTools.getRideAnalysis(args)
        "get_form" -> readTools.getForm(args)
        "get_progress" -> readTools.getProgress(args)
        "get_health" -> readTools.getHealth(args)
        "get_plan" -> readTools.getPlan(args)
        "list_workouts" -> readTools.listWorkouts(args)
        "plan_workout" -> writeTools.planWorkout(args)
        "move_planned" -> writeTools.movePlanned(args)
        "remove_planned" -> writeTools.removePlanned(args)
        "propose_plan" -> writeTools.proposePlan(args)
        "apply_plan" -> writeTools.applyPlan(args)
        "add_ride_note" -> noteTools.addRideNote(args)
        else -> throw CoachError(CoachContract.ERRORS.getValue("bad-request"), code = "bad-request")
    }
}
