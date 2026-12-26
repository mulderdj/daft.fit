package fit.daft.storage.backup

import fit.daft.domain.history.ServiceIds
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.ExperimentalEncodingApi

data class ApplyRiderResult(
    val keysRestored: Int,
    val recordsRestored: Int,
    val connectorsRestored: List<String>,
    val connectorsFailed: List<String>,
)

/**
 * Pure-Kotlin port of `src/backup/rider-data.js` (`.daftbackup` payload collect/apply).
 * Preserves `DEVICE_ONLY` exclusions, per-rider key prefixing, atomic multi-store
 * replacement with local KV rollback, and non-fatal connector credential restore.
 */
object RiderBackupData {
    const val PAYLOAD_VERSION: Int = 1
    val CONNECTORS: List<String> = listOf("garmin", "intervals", "coros", "polar", "wahoo", "hammerhead")

    private val DEVICE_ONLY: List<Regex> = listOf(
        Regex("^auuki:riders$"),
        Regex("^daftfit:nostr:identity\\.v1(\\..*)?$"),
        Regex("\\.(unopened|replaced)\\.\\d+$"),
        Regex("^daftfit:connector:"),
        Regex("^daftfit:backup:"),
        Regex("^daftfit:device:"),
        Regex("^daftfit:paired-phones"),
        Regex("^daftfit:phone-"),
        Regex("^daft:native-ble-devices$"),
    )

    fun isDeviceOnly(name: String): Boolean = DEVICE_ONLY.any { it.containsMatchIn(name) }

    /** Room settings that belong to this device: the backup schedule and folder, and the paired sensors. */
    private val DEVICE_ONLY_KV: List<String> = listOf("daft.backup.", "daft.devices.")

    fun isDeviceOnlyKv(key: String): Boolean = DEVICE_ONLY_KV.any { key.startsWith(it) }

    /** The web app's own keys for settings that live in Room here, for a backup made by that app. */
    private val WEB_KV: Map<String, String> = mapOf(
        "ftp" to "daft.rider.ftp",
        "weight" to "daft.rider.weight",
        "measurement" to "daft.ui.units",
    )

    /** Files of these activities come from the connected service again, so a backup leaves them out. */
    private fun isDownloaded(id: String): Boolean = ServiceIds.isDownloaded(id)

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun activityRows(store: DaftStore): List<JsonObject> =
        store.getAll(DaftStore.STORE_ACTIVITY).mapNotNull { row ->
            val id = row["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (isDownloaded(id)) return@mapNotNull null
            if ("file" in row || "data" in row) return@mapNotNull row
            val file = store.getActivityFitBlob(id) ?: return@mapNotNull row
            JsonObject(row + ("blob" to BackupTaggedJson.encodeTag(TaggedValue.BlobValue("application/octet-stream", file))))
        }

    /** An activity whose file isn't in the backup is asked for again by the next sync. */
    private fun withoutMissingFiles(rows: List<JsonObject>, activityIds: Set<String>): List<JsonObject> = rows.map { row ->
        val id = row["id"]?.jsonPrimitive?.contentOrNull
        if (id != null && isDownloaded(id) && id !in activityIds && "hasFit" in row) JsonObject(row - "hasFit") else row
    }

    fun riderKeys(local: VaultKeyValue, riderId: String): Map<String, String> {
        val prefix = if (riderId == "default") null else "rider:$riderId:"
        val out = LinkedHashMap<String, String>()
        for (k in local.keys()) {
            val name = if (prefix != null) {
                if (k.startsWith(prefix)) k.removePrefix(prefix) else null
            } else {
                if (k.startsWith("rider:")) null else k
            }
            if (name != null && !isDeviceOnly(name)) {
                out[name] = k
            }
        }
        return out
    }

    suspend fun collectRider(
        local: VaultKeyValue,
        store: DaftStore,
        connectorVault: ConnectorVault? = null,
        riderId: String = "default",
        stores: List<String> = DaftStore.DEFAULT_STORES,
        riderName: String? = null,
        riderAvatar: String? = null,
    ): JsonObject {
        val localOut = buildJsonObject {
            for ((name, fullKey) in riderKeys(local, riderId)) {
                val v = local.getItem(fullKey)
                if (v != null) put(name, v)
            }
        }
        val idbOut = buildJsonObject {
            for (storeName in stores) {
                val rows = if (storeName == DaftStore.STORE_ACTIVITY) activityRows(store) else store.getAll(storeName)
                put(storeName, buildJsonArray { rows.forEach { add(it) } })
            }
        }
        val connectorsOut = buildJsonObject {
            if (connectorVault != null) {
                for (service in CONNECTORS) {
                    val info = connectorVault.getMeta(service) ?: continue
                    val hasSecret = info["hasSecret"]?.jsonPrimitive?.contentOrNull == "true"
                    if (!hasSecret) continue
                    val secrets = connectorVault.openCredentials(service)
                        ?: throw BackupError("connector-locked", "The $service sign-in can't be read yet.")
                    val cleanMeta = buildJsonObject {
                        for ((k, v) in info) {
                            if (k != "hasSecret" && k != "sealerKind") put(k, v)
                        }
                    }
                    put(
                        service,
                        buildJsonObject {
                            put("meta", cleanMeta)
                            put("secrets", secrets)
                        },
                    )
                }
            }
        }
        return buildJsonObject {
            put("v", PAYLOAD_VERSION)
            put("local", localOut)
            put("idb", idbOut)
            put("connectors", connectorsOut)
            // FTP, weight, theme and the other settings this app keeps in Room; the web app skips the field.
            put("kv", buildJsonObject { store.kvAll().forEach { (k, v) -> if (!isDeviceOnlyKv(k)) put(k, v) } })
            if (riderName != null) {
                put(
                    "rider",
                    buildJsonObject {
                        put("name", riderName)
                        if (riderAvatar != null) put("avatar", riderAvatar) else put("avatar", JsonNull)
                    },
                )
            }
        }
    }

    suspend fun riderHasData(
        local: VaultKeyValue,
        store: DaftStore,
        riderId: String = "default",
        stores: List<String> = DaftStore.DEFAULT_STORES,
    ): Boolean {
        for (storeName in stores) {
            if (store.getAll(storeName).isNotEmpty()) return true
        }
        return riderKeys(local, riderId).isNotEmpty()
    }

    suspend fun applyRider(
        payload: JsonObject,
        local: VaultKeyValue,
        store: DaftStore,
        connectorVault: ConnectorVault? = null,
        riderId: String = "default",
        stores: List<String> = DaftStore.DEFAULT_STORES,
        onBeforeCommit: (suspend () -> Unit)? = null,
    ): ApplyRiderResult {
        val version = payload["v"]?.jsonPrimitive?.intOrNull
        if (version != PAYLOAD_VERSION) {
            throw BackupError("bad-value", "This backup holds data in a form this app can't read.")
        }
        val localEl: JsonElement? = payload["local"]
        val idbEl: JsonElement? = payload["idb"]
        if (localEl != null && localEl !is JsonObject) {
            throw BackupError("bad-value", "Invalid local payload in backup.")
        }
        if (idbEl != null && idbEl !is JsonObject) {
            throw BackupError("bad-value", "Invalid idb payload in backup.")
        }
        val idbObj = idbEl
        val dataByStore = LinkedHashMap<String, List<JsonObject>>()
        for (storeName in stores) {
            val rawStore = idbObj?.get(storeName)
            if (rawStore != null && rawStore !is JsonArray) {
                throw BackupError("bad-value", "Invalid store \"$storeName\" in backup.")
            }
            val list = rawStore?.map { el ->
                el as? JsonObject ?: throw BackupError("bad-value", "Invalid record in store \"$storeName\".")
            }.orEmpty()
            dataByStore[storeName] = list
        }
        val activityIds = dataByStore[DaftStore.STORE_ACTIVITY].orEmpty()
            .mapNotNullTo(HashSet()) { it["id"]?.jsonPrimitive?.contentOrNull }
        dataByStore[DaftStore.STORE_EXTERNAL_RIDES]?.let {
            dataByStore[DaftStore.STORE_EXTERNAL_RIDES] = withoutMissingFiles(it, activityIds)
        }
        val kvEl = payload["kv"]
        if (kvEl != null && kvEl !is JsonObject) {
            throw BackupError("bad-value", "Invalid settings in backup.")
        }
        val kvEntries = LinkedHashMap<String, String>()
        if (kvEl != null) {
            for ((k, v) in kvEl) {
                val str = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: continue
                if (!isDeviceOnlyKv(k)) kvEntries[k] = str
            }
        } else {
            for ((web, own) in WEB_KV) {
                (localEl?.get(web) as? JsonPrimitive)?.contentOrNull?.trim('"')?.takeIf { it.isNotBlank() }?.let { kvEntries[own] = it }
            }
        }

        val prefix = if (riderId == "default") "" else "rider:$riderId:"
        val localEntries = ArrayList<Pair<String, String>>()
        localEl?.forEach { (name, v) ->
            val str = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return@forEach
            if (isDeviceOnly(name) || name.startsWith("rider:")) return@forEach
            localEntries.add((prefix + name) to str)
        }

        // The settings are written inside the database transaction: if one can't be written, the records
        // (and the .fit files with them) stay as they were, and the settings are put back.
        val prevLocal = riderKeys(local, riderId).values.mapNotNull { k ->
            local.getItem(k)?.let { k to it }
        }
        val writtenKeys = ArrayList<String>()
        val records = try {
            store.replaceStoresAtomically(stores, dataByStore) {
                onBeforeCommit?.invoke()
                if (kvEl != null) {
                    for (k in store.kvAll().keys) if (!isDeviceOnlyKv(k)) store.kvDelete(k)
                }
                for ((k, v) in kvEntries) store.kvPut(k, v)
                for ((k, _) in prevLocal) local.removeItem(k)
                for ((k, v) in localEntries) {
                    local.setItem(k, v)
                    writtenKeys.add(k)
                }
            }
        } catch (err: Throwable) {
            for (k in writtenKeys) runCatching { local.removeItem(k) }
            for ((k, v) in prevLocal) runCatching { local.setItem(k, v) }
            throw err
        }
        val keys = writtenKeys.size

        val restored = ArrayList<String>()
        val failed = ArrayList<String>()
        val connectorsObj = payload["connectors"] as? JsonObject
        if (connectorVault != null) {
            for (service in CONNECTORS) {
                val c = connectorsObj?.get(service) as? JsonObject
                val secrets = c?.get("secrets") as? JsonObject
                if (secrets == null) {
                    connectorVault.wipeCredentials(service)
                    continue
                }
                val meta = (c["meta"] as? JsonObject) ?: buildJsonObject {}
                try {
                    connectorVault.saveCredentials(service, secrets, meta)
                    restored.add(service)
                } catch (_: Throwable) {
                    failed.add(service)
                }
            }
        }

        return ApplyRiderResult(
            keysRestored = keys,
            recordsRestored = records,
            connectorsRestored = restored,
            connectorsFailed = failed,
        )
    }
}
