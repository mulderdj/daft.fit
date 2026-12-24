package fit.daft.desktop

import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * App-level vault storage on Desktop: one JSON file, written atomically (temp file + move) and
 * readable by the owner only. Secrets reach it already sealed by Secret Service / DPAPI.
 */
class FileVaultKeyValue(private val file: File) : VaultKeyValue {
    private val json = Json { prettyPrint = false }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val lock = Any()
    private val map: LinkedHashMap<String, String> = LinkedHashMap(load())

    private fun load(): Map<String, String> =
        runCatching { if (file.isFile) json.decodeFromString(serializer, file.readText()) else emptyMap() }
            .getOrDefault(emptyMap())

    private fun persist() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(json.encodeToString(serializer, map))
        ownerOnly(tmp)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun ownerOnly(f: File) {
        runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) }
            .onFailure {
                f.setReadable(false, false); f.setReadable(true, true)
                f.setWritable(false, false); f.setWritable(true, true)
            }
    }

    override fun getItem(key: String): String? = synchronized(lock) { map[key] }

    override fun setItem(key: String, value: String) = synchronized(lock) {
        map[key] = value
        persist()
    }

    override fun removeItem(key: String) = synchronized(lock) {
        if (map.remove(key) != null) persist()
    }

    override fun keys(): List<String> = synchronized(lock) { map.keys.toList() }
}
