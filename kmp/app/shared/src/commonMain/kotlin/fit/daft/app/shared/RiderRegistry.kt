package fit.daft.app.shared

import fit.daft.storage.vault.VaultKeyValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@Serializable
data class RiderEntry(
    val id: String,
    val name: String,
    /** The photo as a small `data:image/...` URL (see [RiderPhoto]), or null for the initial. */
    val avatar: String? = null,
)

@Serializable
data class RiderRegistryDoc(
    val current: String = RiderScopedVaultKeyValue.DEFAULT_RIDER,
    val riders: List<RiderEntry> = listOf(RiderEntry(RiderScopedVaultKeyValue.DEFAULT_RIDER, "Athlete 1")),
) {
    fun find(id: String): RiderEntry? = riders.firstOrNull { it.id == id }
}

/** Riders on this device, stored under the web app's `auuki:riders` key (same JSON shape). */
@OptIn(ExperimentalSerializationApi::class, ExperimentalUuidApi::class)
class RiderRegistry(
    private val storage: VaultKeyValue,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false },
) {
    private val _doc = MutableStateFlow(read())

    /** The athletes as the UI shows them; follows every change made here. */
    val doc: StateFlow<RiderRegistryDoc> = _doc.asStateFlow()

    fun read(): RiderRegistryDoc {
        val doc = storage.getItem(REGISTRY_KEY)
            ?.let { runCatching { json.decodeFromString(RiderRegistryDoc.serializer(), it) }.getOrNull() }
            ?.takeIf { it.riders.isNotEmpty() }
            ?: RiderRegistryDoc()
        return if (doc.riders.any { it.id == doc.current }) doc else doc.copy(current = doc.riders.first().id)
    }

    private fun write(doc: RiderRegistryDoc) {
        storage.setItem(REGISTRY_KEY, json.encodeToString(RiderRegistryDoc.serializer(), doc))
        _doc.value = doc
    }

    private fun update(id: String, change: (RiderEntry) -> RiderEntry) {
        val doc = read()
        if (doc.find(id) != null) write(doc.copy(riders = doc.riders.map { if (it.id == id) change(it) else it }))
    }

    fun current(): String = read().current

    fun currentEntry(): RiderEntry = read().let { d -> d.find(d.current) ?: d.riders.first() }

    fun ids(): List<String> = read().riders.map { it.id }

    fun setCurrent(id: String) {
        val doc = read()
        val riders = if (doc.find(id) != null) doc.riders else doc.riders + RiderEntry(id, "Athlete ${doc.riders.size + 1}")
        write(RiderRegistryDoc(id, riders))
    }

    /** Adds an athlete without switching to them. */
    fun add(name: String): RiderEntry {
        val doc = read()
        val entry = RiderEntry(Uuid.random().toString(), cleanName(name) ?: "Athlete ${doc.riders.size + 1}")
        write(doc.copy(riders = doc.riders + entry))
        return entry
    }

    /** A blank [name] keeps the current one. */
    fun rename(id: String, name: String) = update(id) { it.copy(name = cleanName(name) ?: it.name) }

    fun setAvatar(id: String, avatar: String?) {
        require(avatar == null || RiderPhoto.isValid(avatar)) { "Invalid photo" }
        update(id) { it.copy(avatar = avatar) }
    }

    /** Takes the athlete off the list; [AppContainer.removeRider] deletes their data too. */
    internal fun remove(id: String) {
        val doc = read()
        require(id != doc.current && id != RiderScopedVaultKeyValue.DEFAULT_RIDER) { "Switch to another athlete before removing this one." }
        write(doc.copy(riders = doc.riders.filterNot { it.id == id }))
    }

    companion object {
        const val REGISTRY_KEY: String = "auuki:riders"
        const val NAME_MAX: Int = 40

        private fun cleanName(name: String): String? = name.trim().take(NAME_MAX).trim().takeIf { it.isNotEmpty() }
    }
}
