package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.RideSummary
import fit.daft.training.model.ThresholdEntry
import fit.daft.training.model.ThresholdValues
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Minimal key-value storage contract implemented by `:core:storage` in Slice 5.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

/**
 * Pure-Kotlin port of `src/training/threshold-history.js`.
 */
class ThresholdHistory(
    private val store: KeyValueStore,
    private val keyPrefix: String = "training:thresholdHistory",
    private val todayProvider: () -> String,
    private val onChange: (String) -> Unit = {},
) {
    @Serializable
    private data class Stored(
        val seeded: Boolean = false,
        val entries: List<ThresholdEntry> = emptyList(),
    )

    companion object {
        const val FIRST_DAY: String = "1970-01-01"
        private val DAY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val json = Json { ignoreUnknownKeys = true }

        private val RANGES: Map<String, Pair<Double, Double>> = mapOf(
            "ftp" to (30.0 to 1000.0),
            "cycling" to (80.0 to 230.0),
            "running" to (80.0 to 230.0),
            "runningPace" to (150.0 to 900.0),
        )

        private fun clean(field: String, raw: Double?): Int? {
            if (raw == null || !raw.isFinite()) return null
            val (minV, maxV) = RANGES[field] ?: return null
            return if (raw in minV..maxV) jsRoundInt(raw) else null
        }

        private fun fieldOfLthr(s: RideSummary): String {
            val sp = s.sport.lowercase()
            return if (sp.contains("run") || sp.contains("walk") || sp.contains("hik")) "running" else "cycling"
        }

        fun valuesOn(entries: List<ThresholdEntry>, day: String): ThresholdValues {
            fun resolve(getter: (ThresholdEntry) -> Int?): Double? {
                var v: Int? = null
                var first: Int? = null
                for (e in entries) {
                    val cur = getter(e) ?: continue
                    if (first == null) first = cur
                    if (e.day <= day) v = cur else break
                }
                return (v ?: first)?.toDouble()
            }
            return ThresholdValues(
                ftp = resolve { it.ftp },
                cycling = resolve { it.cycling },
                running = resolve { it.running },
                runningPace = resolve { it.runningPace },
            )
        }
    }

    private fun normalize(raw: Stored): Stored {
        val entries = raw.entries.mapNotNull { e ->
            if (!DAY_REGEX.matches(e.day)) return@mapNotNull null
            val norm = ThresholdEntry(
                day = e.day,
                ftp = clean("ftp", e.ftp?.toDouble()),
                cycling = clean("cycling", e.cycling?.toDouble()),
                running = clean("running", e.running?.toDouble()),
                runningPace = clean("runningPace", e.runningPace?.toDouble()),
            )
            if (norm.ftp == null && norm.cycling == null && norm.running == null && norm.runningPace == null) null else norm
        }.sortedBy { it.day }
        return Stored(raw.seeded, entries)
    }

    private fun read(): Stored = try {
        store.getString(keyPrefix)?.let { normalize(json.decodeFromString<Stored>(it)) } ?: Stored()
    } catch (_: Exception) {
        Stored()
    }

    private fun write(value: Stored) {
        val norm = normalize(value)
        store.putString(keyPrefix, json.encodeToString(norm))
    }

    fun list(): List<ThresholdEntry> = read().entries

    fun seeded(): Boolean = read().seeded

    fun on(day: String? = null): ThresholdValues {
        val d = if (day != null && DAY_REGEX.matches(day)) day else todayProvider()
        return valuesOn(read().entries, d)
    }

    fun record(values: ThresholdValues, day: String = todayProvider()): Boolean {
        val cur = read()
        if (!cur.seeded || !DAY_REGEX.matches(day)) return false
        val was = valuesOn(cur.entries, day)
        val newFtp = clean("ftp", values.ftp)?.takeIf { it.toDouble() != was.ftp }
        val newCyc = clean("cycling", values.cycling)?.takeIf { it.toDouble() != was.cycling }
        val newRun = clean("running", values.running)?.takeIf { it.toDouble() != was.running }
        val newPace = clean("runningPace", values.runningPace)?.takeIf { it.toDouble() != was.runningPace }
        if (newFtp == null && newCyc == null && newRun == null && newPace == null) return false

        val existing = cur.entries.firstOrNull { it.day == day }
        val merged = ThresholdEntry(
            day = day,
            ftp = newFtp ?: existing?.ftp,
            cycling = newCyc ?: existing?.cycling,
            running = newRun ?: existing?.running,
            runningPace = newPace ?: existing?.runningPace,
        )
        val entries = cur.entries.filter { it.day != day } + merged
        write(Stored(seeded = true, entries = entries))
        onChange(day)
        return true
    }

    fun seed(rides: List<RideSummary>, current: ThresholdValues): Boolean {
        val cur = read()
        if (cur.seeded) return false

        val byDay = LinkedHashMap<String, ThresholdEntry>()
        fun put(day: String, field: String, v: Int) {
            val e = byDay[day] ?: ThresholdEntry(day = day)
            byDay[day] = when (field) {
                "ftp" -> e.copy(ftp = v)
                "cycling" -> e.copy(cycling = v)
                "running" -> e.copy(running = v)
                "runningPace" -> e.copy(runningPace = v)
                else -> e
            }
        }

        val lastVal = HashMap<String, Pair<Int, String>>()
        val sorted = rides.filter { DAY_REGEX.matches(it.day) }.sortedBy { it.start }
        for (s in sorted) {
            val ftp = clean("ftp", s.ftp)
            if (ftp != null) {
                if (lastVal["ftp"]?.first != ftp) put(s.day, "ftp", ftp)
                lastVal["ftp"] = ftp to s.day
            }
            val lf = fieldOfLthr(s)
            val lthr = clean(lf, s.lthr?.toDouble())
            if (lthr != null) {
                if (lastVal[lf]?.first != lthr) put(s.day, lf, lthr)
                lastVal[lf] = lthr to s.day
            }
            val pace = clean("runningPace", s.runningPace?.toDouble())
            if (pace != null) {
                if (lastVal["runningPace"]?.first != pace) put(s.day, "runningPace", pace)
                lastVal["runningPace"] = pace to s.day
            }
        }

        val today = todayProvider()
        val curFields = listOf(
            "ftp" to current.ftp,
            "cycling" to current.cycling,
            "running" to current.running,
            "runningPace" to current.runningPace,
        )
        for ((field, raw) in curFields) {
            val v = clean(field, raw) ?: continue
            val prev = lastVal[field]
            if (prev?.first == v) continue
            val after = if (prev != null) LocalDates.addDays(prev.second, 1) else FIRST_DAY
            put(minOf(after, today), field, v)
        }

        for (e in cur.entries) {
            val ex = byDay[e.day]
            byDay[e.day] = ThresholdEntry(
                day = e.day,
                ftp = e.ftp ?: ex?.ftp,
                cycling = e.cycling ?: ex?.cycling,
                running = e.running ?: ex?.running,
                runningPace = e.runningPace ?: ex?.runningPace,
            )
        }

        val nextEntries = byDay.values.toList()
        write(Stored(seeded = true, entries = nextEntries))
        val firstDay = nextEntries.minByOrNull { it.day }?.day
        if (firstDay != null) onChange(firstDay)
        return true
    }
}
