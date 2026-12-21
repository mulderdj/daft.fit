package fit.daft.sync.background

import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Notifications for background work, ported from `src/notify/{index,settings}.js`.
 *
 * Jobs build [Notice]s with text keys; [Notifier] checks the rider's switches and the seen ledger
 * (the same event never notifies twice), renders the text in the rider's language and hands it to
 * the platform's [NotificationSink]. A tap only ever opens an in-app page ([Notifier.sanitizeOpen]):
 * nothing is joined, paired or followed from a notification.
 */
enum class NotifyKind(val id: String) {
    CIRCLE("circle"),
    WORKOUT("workout"),
    CHALLENGE("challenge"),
    SYNC("sync"),
    ;

    companion object {
        fun of(id: String?): NotifyKind? = entries.firstOrNull { it.id == id }
    }
}

/** A text key with its values (a value may itself be a [NoticeText]), or a [literal] text. */
data class NoticeText(
    val key: String = "",
    val params: Map<String, Any> = emptyMap(),
    val literal: String? = null,
) {
    companion object {
        fun text(value: String): NoticeText = NoticeText(literal = value)
    }
}

data class Notice(
    val kind: NotifyKind,
    val title: NoticeText,
    val body: NoticeText? = null,
    /** In-app target: `circles`, `feed`, `challenges`, `plan`, `settings/<section>`. */
    val open: String? = null,
    /** The same kind and tag replace the notification shown before. */
    val tag: String? = null,
    /** The event: told once, ever (the seen ledger). */
    val id: String? = null,
)

/** What a platform shows: plain, already-translated text. */
data class SystemNotification(
    val kind: NotifyKind,
    val title: String,
    val body: String,
    val open: String?,
    val tag: String,
)

enum class NotifyPermission { GRANTED, DENIED, DEFAULT, UNSUPPORTED }

/** The platform's way to show a notification (Android NotificationManager, desktop tray/queue). */
interface NotificationSink {
    fun permission(): NotifyPermission

    /** True when it was shown; false when the platform can't or the rider blocked it. Never throws. */
    suspend fun show(notification: SystemNotification): Boolean
}

object NoNotificationSink : NotificationSink {
    override fun permission(): NotifyPermission = NotifyPermission.UNSUPPORTED
    override suspend fun show(notification: SystemNotification): Boolean = false
}

data class NotifySettings(
    val on: Boolean = true,
    val kinds: Map<NotifyKind, Boolean> = NotifyKind.entries.associateWith { true },
    val reminderAt: String = DEFAULT_REMINDER,
) {
    fun enabled(kind: NotifyKind): Boolean = on && kinds[kind] == true

    companion object {
        const val DEFAULT_REMINDER: String = "07:30"
    }
}

/**
 * Per-rider notification switches, seen ledger and source state, under the web app's keys
 * (`notify:settings`, `notify:seen`, `notify:state`) so a rider's choices carry over.
 */
class NotifyStore(private val kv: VaultKeyValue) {
    private val json = Json { ignoreUnknownKeys = true }

    fun settings(): NotifySettings {
        val raw = readObject(SETTINGS_KEY)
        val d = NotifySettings()
        val kinds = (raw["kinds"] as? JsonObject).orEmpty()
        return NotifySettings(
            on = (raw["on"] as? JsonPrimitive)?.booleanOrNull ?: d.on,
            kinds = NotifyKind.entries.associateWith { k -> (kinds[k.id] as? JsonPrimitive)?.booleanOrNull ?: true },
            reminderAt = validTime((raw["reminderAt"] as? JsonPrimitive)?.contentOrNull) ?: d.reminderAt,
        )
    }

    fun setSettings(next: NotifySettings) {
        val obj = JsonObject(
            mapOf(
                "on" to JsonPrimitive(next.on),
                "kinds" to JsonObject(NotifyKind.entries.associate { it.id to JsonPrimitive(next.kinds[it] ?: true) }),
                "reminderAt" to JsonPrimitive(validTime(next.reminderAt) ?: NotifySettings.DEFAULT_REMINDER),
            ),
        )
        kv.setItem(SETTINGS_KEY, obj.toString())
    }

    fun seen(id: String): Boolean = readSeen().contains(id)

    /** Remembers an event; false when it was told before. */
    fun addSeen(id: String): Boolean {
        val all = readSeen()
        if (all.contains(id)) return false
        val next = (all + id).takeLast(SEEN_MAX)
        kv.setItem(SEEN_KEY, JsonArray(next.map { JsonPrimitive(it) }).toString())
        return true
    }

    fun state(): JsonObject = readObject(STATE_KEY)

    fun setState(change: Map<String, JsonElement>) = mergeInto(STATE_KEY, change)

    /** The background jobs' own state (`bg:state`: rides looked at, grading mark). */
    fun bgState(): JsonObject = readObject(BG_STATE_KEY)

    fun setBgState(change: Map<String, JsonElement>) = mergeInto(BG_STATE_KEY, change)

    private fun readSeen(): List<String> =
        runCatching { json.parseToJsonElement(kv.getItem(SEEN_KEY) ?: "[]") as? JsonArray }.getOrNull()
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()

    private fun readObject(key: String): JsonObject =
        runCatching { json.parseToJsonElement(kv.getItem(key) ?: "{}") as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    private fun mergeInto(key: String, change: Map<String, JsonElement>) {
        kv.setItem(key, JsonObject(readObject(key) + change).toString())
    }

    companion object {
        const val SETTINGS_KEY: String = "notify:settings"
        const val SEEN_KEY: String = "notify:seen"
        const val STATE_KEY: String = "notify:state"
        const val BG_STATE_KEY: String = "bg:state"
        const val SEEN_MAX: Int = 500

        /** `HH:MM` (24 h) or null. */
        fun validTime(v: String?): String? {
            val m = Regex("""^(\d{1,2}):(\d{2})$""").find(v?.trim().orEmpty()) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h > 23 || min > 59) return null
            return "${m.groupValues[1].padStart(2, '0')}:${m.groupValues[2]}"
        }
    }
}

/** Tells the rider, or not. Results mirror `notify()` in `src/notify/index.js`. */
class Notifier(
    private val store: NotifyStore,
    private val sink: NotificationSink,
    private val localize: (key: String, params: Map<String, String>) -> String,
) {
    enum class Outcome { OFF, SEEN, SYSTEM, NONE }

    suspend fun notify(n: Notice): Outcome {
        if (!store.settings().enabled(n.kind)) return Outcome.OFF
        val title = render(n.title)
        if (title.isBlank()) return Outcome.OFF
        if (n.id != null && !store.addSeen("${n.kind.id}:${n.id}")) return Outcome.SEEN
        val shown = runCatching {
            sink.show(
                SystemNotification(
                    kind = n.kind,
                    title = clip(title, MAX_TITLE),
                    body = clip(n.body?.let(::render).orEmpty(), MAX_BODY),
                    open = sanitizeOpen(n.open),
                    tag = (n.tag ?: n.id ?: n.kind.id).take(MAX_TAG),
                ),
            )
        }.getOrDefault(false)
        return if (shown) Outcome.SYSTEM else Outcome.NONE
    }

    fun render(t: NoticeText): String {
        t.literal?.let { return it }
        val values = t.params.mapValues { (_, v) -> if (v is NoticeText) render(v) else v.toString() }
        if (t.key == NotifyingJobs.JOIN_KEY) return values.values.filter(String::isNotBlank).joinToString(" · ")
        return localize(t.key, values)
    }

    companion object {
        const val MAX_TITLE: Int = 120
        const val MAX_BODY: Int = 600
        const val MAX_TAG: Int = 200
        private val OPEN_RE = Regex("^[a-z]+(/[a-z]+)?$")

        /** An in-app page only (`circles`, `settings/notifications`); links and anything else are dropped. */
        fun sanitizeOpen(raw: String?): String? {
            val s = raw?.trim().orEmpty()
            return if (s.isNotEmpty() && s.length <= 64 && OPEN_RE.matches(s)) s else null
        }

        fun clip(s: String, max: Int): String {
            val c = s.replace(Regex("\\p{Cntrl}"), " ").trim()
            return if (c.length > max) c.take(max - 1) + "…" else c
        }
    }
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

internal fun JsonObject.numbers(key: String): Map<String, Double> =
    (this[key] as? JsonObject)?.mapNotNull { (k, v) -> runCatching { v.jsonPrimitive.contentOrNull?.toDouble() }.getOrNull()?.let { k to it } }
        ?.toMap()
        .orEmpty()
