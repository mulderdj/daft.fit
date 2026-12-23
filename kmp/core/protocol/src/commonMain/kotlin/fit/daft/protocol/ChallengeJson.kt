package fit.daft.protocol

import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Challenge drafts as a computer sends them to the phone to sign: the same fields and names as the
 * web app's `ChallengeRules` and `ChallengeV2Input`. Reading returns null for anything else; the
 * values themselves are checked when the challenge is built.
 */
object ChallengeJson {
    private val RULES_KEYS = setOf(
        "id", "title", "description", "tier", "sport", "minDurationS", "minDistanceM", "minClimbM", "minSessions",
        "windowDays", "minCompliancePct", "maxDriftTenths", "unlocks", "emblem", "steps",
    )
    private val INPUT_KEYS = setOf("id", "title", "description", "sport", "emblem", "spec", "blob")

    private class NotAChallenge : IllegalArgumentException()

    private fun JsonObject.text(k: String): String? = this[k]?.let {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: throw NotAChallenge()
    }
    private fun JsonObject.int(k: String): Int? = this[k]?.let {
        (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull ?: throw NotAChallenge()
    }
    private fun JsonObject.emblem(): ChallengeEmblem? = this["emblem"]?.let { e ->
        val o = e as? JsonObject ?: throw NotAChallenge()
        if (o.keys != setOf("shape", "color")) throw NotAChallenge()
        ChallengeEmblem(o.text("shape")!!, o.text("color")!!)
    }
    private fun emblemJson(e: ChallengeEmblem) = buildJsonObject { put("shape", e.shape); put("color", e.color) }

    fun rulesToJson(r: ChallengeRules): JsonObject = buildJsonObject {
        put("id", r.id)
        put("title", r.title)
        r.description?.let { put("description", it) }
        put("tier", r.tier)
        put("sport", r.sport)
        r.minDurationS?.let { put("minDurationS", it) }
        r.minDistanceM?.let { put("minDistanceM", it) }
        r.minClimbM?.let { put("minClimbM", it) }
        r.minSessions?.let { put("minSessions", it) }
        r.windowDays?.let { put("windowDays", it) }
        r.minCompliancePct?.let { put("minCompliancePct", it) }
        r.maxDriftTenths?.let { put("maxDriftTenths", it) }
        r.unlocks?.let { put("unlocks", it) }
        r.emblem?.let { put("emblem", emblemJson(it)) }
        r.steps?.let { list ->
            put("steps", buildJsonArray { list.forEach { add(buildJsonObject { put("durationS", it.durationS); put("pct", it.pct) }) } })
        }
    }

    /** The rules of a v1 challenge, checked; null when they aren't valid. */
    fun rulesFromJson(raw: JsonElement?): ChallengeRules? = reading {
        val o = raw as? JsonObject ?: return null
        if (o.keys.any { it !in RULES_KEYS }) return null
        Challenges.checkRules(
            ChallengeRules(
                id = o.text("id") ?: return null,
                title = o.text("title") ?: return null,
                description = o.text("description"),
                tier = o.text("tier") ?: return null,
                sport = o.text("sport") ?: return null,
                minDurationS = o.int("minDurationS"),
                minDistanceM = o.int("minDistanceM"),
                minClimbM = o.int("minClimbM"),
                minSessions = o.int("minSessions"),
                windowDays = o.int("windowDays"),
                minCompliancePct = o.int("minCompliancePct"),
                maxDriftTenths = o.int("maxDriftTenths"),
                unlocks = o.text("unlocks"),
                emblem = o.emblem(),
                steps = o["steps"]?.let { s ->
                    (s as? JsonArray ?: return null).map {
                        val st = it as? JsonObject ?: return null
                        StageStep(st.int("durationS") ?: return null, st.int("pct") ?: return null)
                    }
                },
            ),
        )
    }

    fun inputToJson(i: ChallengeV2Input): JsonObject = buildJsonObject {
        put("id", i.id)
        put("title", i.title)
        i.description?.let { put("description", it) }
        put("sport", i.sport)
        i.emblem?.let { put("emblem", emblemJson(it)) }
        put("spec", Nip01.json.parseToJsonElement(Challenges.canonicalSpecV2(i.spec, i.blob)))
        i.blob?.let { put("blob", buildJsonObject { put("sha256", it.sha256); put("kind", it.kind) }) }
    }

    /** A Studio challenge, checked; null when it isn't valid. */
    fun inputFromJson(raw: JsonElement?): ChallengeV2Input? = reading {
        val o = raw as? JsonObject ?: return null
        if (o.keys.any { it !in INPUT_KEYS }) return null
        val input = ChallengeV2Input(
            id = o.text("id") ?: return null,
            title = o.text("title") ?: return null,
            description = o.text("description"),
            sport = o.text("sport") ?: return null,
            emblem = o.emblem(),
            blob = o["blob"]?.let { b ->
                val f = b as? JsonObject ?: return null
                ChallengeBlobRef(f.text("sha256") ?: return null, f.text("kind") ?: return null)
            },
            spec = Challenges.parseSpecV2((o["spec"] as? JsonObject ?: return null).toString()),
        )
        Challenges.buildChallengeV2Template(input, 1L)
        input
    }

    /** Workout steps from the file a challenge points at. */
    fun stepsFromJson(text: String): List<WorkoutStepV2>? = reading {
        (Nip01.json.parseToJsonElement(text) as? JsonArray)?.map { el ->
            val o = el as? JsonObject ?: return null
            WorkoutStepV2(
                d = o.int("d") ?: return null,
                from = (o["from"] as? JsonPrimitive)?.doubleOrNull ?: return null,
                to = (o["to"] as? JsonPrimitive)?.doubleOrNull,
                unit = o.text("unit") ?: "pct",
            )
        }
    }

    private inline fun <T> reading(block: () -> T?): T? = try {
        block()
    } catch (_: IllegalArgumentException) {
        null
    }
}
