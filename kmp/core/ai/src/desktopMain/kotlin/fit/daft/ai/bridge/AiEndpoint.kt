package fit.daft.ai.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Exact Kotlin port of `electron/ai-endpoint.cjs`: manages `<dataDir>/ai/endpoint.json`
 * (mode `0600`), private directory (`0700`), and Unix domain socket path length limit
 * (`<= 100` UTF-8 bytes, falling back to a short temp dir `daft-ai-*`).
 */
object AiEndpoint {
    const val APP_NAME: String = "DAFT.fit"
    private const val PIPES = "\\\\.\\pipe\\"
    const val MAX_SOCKET_PATH_BYTES: Int = 100

    private val json = Json { ignoreUnknownKeys = true }

    fun endpointFile(dataDir: Path): Path = dataDir.resolve("ai").resolve("endpoint.json")

    fun privateDir(dir: Path): Path {
        Files.createDirectories(dir)
        applyPosixPermissions(dir, "rwx------")
        return dir
    }

    fun newAddress(dataDir: Path): Path {
        val dir = privateDir(endpointFile(dataDir).parent)
        val socket = dir.resolve("bridge.sock").toAbsolutePath().normalize()
        if (socket.toString().encodeToByteArray().size <= MAX_SOCKET_PATH_BYTES) {
            return socket
        }
        val tmpDir = Files.createTempDirectory("daft-ai-")
        applyPosixPermissions(tmpDir, "rwx------")
        return tmpDir.resolve("bridge.sock").toAbsolutePath().normalize()
    }

    fun writeEndpoint(dataDir: Path, address: String) {
        val file = endpointFile(dataDir)
        privateDir(file.parent)
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.deleteIfExists(tmp)
        val payload = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("v", 1)
                put("address", address)
            },
        ) + "\n"
        Files.writeString(tmp, payload)
        applyPosixPermissions(tmp, "rw-------")
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        }
        applyPosixPermissions(file, "rw-------")
    }

    fun readEndpoint(dataDir: Path): String? = runCatching {
        val file = endpointFile(dataDir)
        if (!Files.exists(file)) return null
        val obj = json.parseToJsonElement(Files.readString(file)).jsonObject
        val v = (obj["v"] as? JsonPrimitive)?.intOrNull
        val addr = (obj["address"] as? JsonPrimitive)?.contentOrNull
        if (v == 1 && addr != null && (addr.startsWith(PIPES) || Path.of(addr).isAbsolute)) addr else null
    }.getOrNull()

    /** Puts the MCP server's one file in the data folder, where an AI app starts it with Node. */
    fun installMcp(dataDir: Path, code: ByteArray): Path {
        val to = mcpFile(dataDir)
        if (Files.exists(to) && Files.readAllBytes(to).contentEquals(code)) return to
        privateDir(to.parent)
        val tmp = to.resolveSibling("${to.fileName}.new")
        Files.write(tmp, code)
        applyPosixPermissions(tmp, "rw-------")
        Files.move(tmp, to, StandardCopyOption.REPLACE_EXISTING)
        return to
    }

    fun mcpFile(dataDir: Path): Path = dataDir.resolve("ai").resolve("daft-mcp.mjs")

    fun clearEndpoint(dataDir: Path) {
        runCatching { Files.deleteIfExists(endpointFile(dataDir)) }
    }

    internal fun applyPosixPermissions(path: Path, perms: String) {
        runCatching {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(perms))
        }
    }
}
