package fit.daft.training.history

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * How W′bal uses the rider model (port of `rider-model-settings.js`, same key and shape): `mode` asks or
 * takes the fitted CP and W′ by itself, `use` is what the rider accepted, `table` the power profile's.
 * The FTP and the W′ the rider typed are never changed by it.
 */
class RiderModelStore(private val kv: KeyValueStore) {
    fun get(): RiderModel.ModelSettings {
        val saved = read(KEY) ?: return legacy()
        return RiderModel.ModelSettings(
            mode = if (saved.text("mode") == "auto") "auto" else "ask",
            use = params(saved["use"] as? JsonObject),
            table = if (saved.text("table") == "women") "women" else "men",
        )
    }

    fun set(settings: RiderModel.ModelSettings) = kv.putString(
        KEY,
        buildJsonObject {
            put("mode", settings.mode)
            settings.use?.let { put("use", json(it)) }
            put("table", settings.table)
        }.toString(),
    )

    /** The model fitted to the rides just now, kept for a ride that starts before Progress was opened. */
    fun keepFit(fit: RiderModel.CpFitResult) {
        val p = if (fit.ok && fit.cp != null && fit.wprime != null) RiderModel.CpParams(fit.cp.toDouble(), fit.wprime.toDouble()) else null
        val next = p?.let { json(it).toString() }.orEmpty()
        if (kv.getString(FIT_KEY).orEmpty() != next) kv.putString(FIT_KEY, next)
    }

    /** CP and W′ for W′bal when the model gives them; null: the FTP and the typed W′. */
    fun inUse(): RiderModel.CpParams? {
        val s = get()
        return (if (s.mode == "auto") params(read(FIT_KEY)) else null) ?: s.use
    }

    /** What the rider accepted before these settings existed. */
    private fun legacy(): RiderModel.ModelSettings {
        val cp = kv.getString(OLD_CP_KEY)?.toDoubleOrNull()?.takeIf { it > 0 }
        val wprime = kv.getString(OLD_WPRIME_KEY)?.toDoubleOrNull()?.takeIf { it > 0 } ?: 20_000.0
        return RiderModel.ModelSettings(use = cp?.let { RiderModel.CpParams(it, wprime) })
    }

    private fun read(key: String): JsonObject? =
        kv.getString(key)?.takeIf { it.isNotEmpty() }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun json(p: RiderModel.CpParams) = buildJsonObject {
        put("cp", p.cp)
        put("wprime", p.wprime)
    }

    private fun params(o: JsonObject?): RiderModel.CpParams? {
        val cp = (o?.get("cp") as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 } ?: return null
        val wprime = (o["wprime"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 } ?: return null
        return RiderModel.CpParams(cp, wprime)
    }

    companion object {
        const val KEY = "riderModel"
        const val FIT_KEY = "riderModel:fit"
        const val OLD_CP_KEY = "daft.rider.wbalCp"
        private const val OLD_WPRIME_KEY = "daft.rider.wprime"
    }
}
