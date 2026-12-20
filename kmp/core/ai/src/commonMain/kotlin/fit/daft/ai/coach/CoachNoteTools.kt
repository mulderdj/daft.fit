package fit.daft.ai.coach

import fit.daft.training.model.AiNote
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Pure-Kotlin port of `src/coach/notes.js`.
 * Appends AI ride notes strictly through [CoachContract.assertNoSecrets] without
 * touching the rider's own `notes` field.
 */
class CoachNoteTools(private val source: CoachSource) {
    private val mutex = Mutex()

    suspend fun addRideNote(args: JsonObject): JsonObject = mutex.withLock {
        val rideId = (args["ride_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }
            ?: throw CoachError("Give a ride_id from list_rides.")
        val rawText = (args["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: throw CoachError("Write the note as text.")
        val text = rawText.replace(CONTROL_CHARS, "").trim()
        if (text.isEmpty()) throw CoachError("The note is empty.")
        if (text.length > AI_NOTE_LENGTH) {
            throw CoachError("A note can be at most $AI_NOTE_LENGTH characters.")
        }
        // Reject private keys, bearer tokens, nsec/ncryptsec, or dft_ keys
        CoachContract.assertNoSecrets(text)

        val now = source.nowMs()
        val id = "ai-note-${aiSha256Hex("$rideId:$now:$text".encodeToByteArray()).take(16)}"
        val saved = source.addNote(rideId, AiNote(id = id, at = now, text = text))

        buildJsonObject {
            put("added", true)
            put("ride_id", saved.id)
            put("day", saved.day)
            put("name", saved.name ?: "")
            put("note", text)
        }
    }

    companion object {
        private val CONTROL_CHARS = Regex("""[\u0000-\u0008\u000b\u000c\u000e-\u001f]""")
    }
}
