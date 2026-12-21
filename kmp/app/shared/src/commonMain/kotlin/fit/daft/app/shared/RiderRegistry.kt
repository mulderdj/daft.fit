package fit.daft.app.shared

import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RiderEntry(
    val id: String,
    val name: String,
)

@Serializable
data class RiderRegistryDoc(
    val current: String = RiderScopedVaultKeyValue.DEFAULT_RIDER,
    val riders: List<RiderEntry> = listOf(RiderEntry(RiderScopedVaultKeyValue.DEFAULT_RIDER, "Athlete 1")),
)

/** Riders on this device, stored under the web app's `auuki:riders` key (same JSON shape). */
class RiderRegistry(
    private val storage: VaultKeyValue,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    fun read(): RiderRegistryDoc {
        val doc = storage.getItem(REGISTRY_KEY)
            ?.let { runCatching { json.decodeFromString(RiderRegistryDoc.serializer(), it) }.getOrNull() }
            ?.takeIf { it.riders.isNotEmpty() }
            ?: RiderRegistryDoc()
        return if (doc.riders.any { it.id == doc.current }) doc else doc.copy(current = doc.riders.first().id)
    }

    fun current(): String = read().current

    fun ids(): List<String> = read().riders.map { it.id }

    fun setCurrent(id: String) {
        val doc = read()
        val riders = if (doc.riders.any { it.id == id }) doc.riders else doc.riders + RiderEntry(id, "Athlete ${doc.riders.size + 1}")
        storage.setItem(REGISTRY_KEY, json.encodeToString(RiderRegistryDoc.serializer(), RiderRegistryDoc(id, riders)))
    }

    companion object {
        const val REGISTRY_KEY: String = "auuki:riders"
    }
}
