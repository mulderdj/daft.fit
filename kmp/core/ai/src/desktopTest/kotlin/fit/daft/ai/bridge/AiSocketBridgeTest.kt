package fit.daft.ai.bridge

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.ai.coach.CoachProfile
import fit.daft.ai.coach.CoachToolDispatcher
import fit.daft.ai.coach.RoomCoachSource
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.DaftStore
import fit.daft.training.model.RideSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiSocketBridgeTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val windows = System.getProperty("os.name").startsWith("Windows")

    private fun sendRaw(address: String, payload: String): JsonObject {
        if (windows) {
            RandomAccessFile(address, "rw").use { pipe ->
                pipe.write(payload.encodeToByteArray())
                val all = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    // Windows reports the end of a pipe as an error
                    val n = try { pipe.read(buf) } catch (_: IOException) { -1 }
                    if (n < 0) break
                    all.write(buf, 0, n)
                }
                return json.parseToJsonElement(all.toByteArray().decodeToString().trim()).jsonObject
            }
        }
        SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(address))
            val bb = ByteBuffer.wrap(payload.encodeToByteArray())
            while (bb.hasRemaining()) ch.write(bb)
            val buf = ByteBuffer.allocate(8192)
            val all = StringBuilder()
            while (true) {
                buf.clear()
                val n = ch.read(buf)
                if (n <= 0) break
                buf.flip()
                val bytes = ByteArray(n)
                buf.get(bytes)
                all.append(bytes.decodeToString())
            }
            return json.parseToJsonElement(all.toString().trim()).jsonObject
        }
    }

    @Test
    fun unixSocketLifecyclePermissionsScopesRevokeAndNodeMcpClientCrossCheck() {
        val dataDir = Files.createTempDirectory("daft-ai-sock-")
        val db = Room.databaseBuilder<DaftDatabase>(name = dataDir.resolve("store.db").toString())
            .setDriver(BundledSQLiteDriver())
            .build()
        val store = DaftStore(db)
        kotlinx.coroutines.runBlocking {
            store.put(
                DaftStore.STORE_RIDE_SUMMARIES,
                json.encodeToJsonElement(
                    RideSummary.serializer(),
                    RideSummary(id = "r1", day = "2026-06-14", name = "MCP Ride", duration = 3600.0, tss = 55.0),
                ).jsonObject,
            )
        }
        val source = RoomCoachSource(
            store = store,
            todayProvider = { "2026-06-15" },
            profileProvider = { CoachProfile(ftp = 275.0, weight = 70.0) },
        )
        val dispatcher = CoachToolDispatcher(source)
        val grantsFile = dataDir.resolve("ai").resolve("ai-access.json")
        val grants = AiGrants(grantsFile)
        val created = grants.create(name = "Claude Desktop", scopes = listOf("read"), rider = "default")
        assertTrue(AiGrants.TOKEN_RE.matches(created.token))

        val gate = AiGate(
            grants = grants,
            ask = { tool, args, scopes, _ ->
                val out = dispatcher.call(tool, args, scopes)
                // Inject an unlisted field on get_athlete to verify AiGate allowlist strips it
                if (tool == "get_athlete" && out is JsonObject) {
                    buildJsonObject {
                        for ((k, v) in out) put(k, v)
                        put("unexpected_internal_field", "must-never-leave")
                    }
                } else {
                    out
                }
            },
        )

        val bridge = AiSocketBridge(dataDir = dataDir, gate = gate, maxRequestBytes = 4096)
        bridge.start()
        val address = assertNotNull(bridge.address)
        try {
            assertTrue(bridge.isListening())
            assertTrue(Files.exists(AiEndpoint.endpointFile(dataDir)))
            assertEquals(bridge.address, AiEndpoint.readEndpoint(dataDir))

            // Verify POSIX 0600 permissions on endpoint.json, ai-access.json, and bridge.sock
            if (!windows) {
                val epPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(AiEndpoint.endpointFile(dataDir)))
                val grPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(grantsFile))
                val sockPerms = PosixFilePermissions.toString(Files.getPosixFilePermissions(Path.of(address)))
                assertEquals("rw-------", epPerms)
                assertEquals("rw-------", grPerms)
                assertEquals("rw-------", sockPerms)
            }

            // 1. Valid read request succeeds and strips unlisted field
            val okResp = sendRaw(
                address,
                """{"v":1,"token":"${created.token}","tool":"get_athlete","args":{}}""" + "\n",
            )
            assertTrue(okResp["ok"]!!.jsonPrimitive.boolean)
            val result = okResp["result"]!!.jsonObject
            assertEquals(275, result["ftp_w"]!!.jsonPrimitive.int)
            assertNull(result["unexpected_internal_field"])

            // 2. Out-of-scope method -> no-health
            val noHealth = sendRaw(
                address,
                """{"v":1,"token":"${created.token}","tool":"get_health","args":{}}""" + "\n",
            )
            assertFalse(noHealth["ok"]!!.jsonPrimitive.boolean)
            assertEquals("no-health", noHealth["code"]!!.jsonPrimitive.content)

            // 3. Wrong token -> bad-key
            val badKey = sendRaw(
                address,
                """{"v":1,"token":"dft_${"X".repeat(43)}","tool":"get_athlete","args":{}}""" + "\n",
            )
            assertFalse(badKey["ok"]!!.jsonPrimitive.boolean)
            assertEquals("bad-key", badKey["code"]!!.jsonPrimitive.content)

            // 4. Oversize request -> bad-request
            val oversize = sendRaw(address, "{" + "a".repeat(5000) + "}\n")
            assertFalse(oversize["ok"]!!.jsonPrimitive.boolean)
            assertEquals("bad-request", oversize["code"]!!.jsonPrimitive.content)

            // 5. LIVE Node cross-check importing server/mcp/client.mjs!
            val repoRoot = generateSequence(Path.of(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
                .firstOrNull { Files.exists(it.resolve("server/mcp/client.mjs")) }
                ?: error("Could not locate repo root containing server/mcp/client.mjs from ${System.getProperty("user.dir")}")
            val mcpClientPath = repoRoot.resolve("server/mcp/client.mjs").toUri().toString()
            val script = """
                import { createClient } from '$mcpClientPath';
                const good = createClient({ token: '${created.token}', dataDir: ${JsonPrimitive(dataDir.toAbsolutePath().toString())} });
                const athlete = await good('get_athlete', {});
                if (athlete.ftp_w !== 275) throw new Error('bad ftp: ' + JSON.stringify(athlete));
                let noHealthCode = null;
                try { await good('get_health', {}); } catch (e) { noHealthCode = e.code; }
                if (noHealthCode !== 'no-health') throw new Error('expected no-health, got ' + noHealthCode);
                const bad = createClient({ token: 'dft_${"Y".repeat(43)}', dataDir: ${JsonPrimitive(dataDir.toAbsolutePath().toString())} });
                let badKeyCode = null;
                try { await bad('get_athlete', {}); } catch (e) { badKeyCode = e.code; }
                if (badKeyCode !== 'bad-key') throw new Error('expected bad-key, got ' + badKeyCode);
                console.log(JSON.stringify({ ok: true, ftp_w: athlete.ftp_w, noHealthCode, badKeyCode }));
            """.trimIndent()
            val proc = ProcessBuilder("node", "--input-type=module", "-")
                .redirectErrorStream(true)
                .start()
            // Not as an argument: Windows drops the quotes inside it
            proc.outputStream.bufferedWriter().use { it.write(script) }
            val finished = proc.waitFor(15, TimeUnit.SECONDS)
            val output = proc.inputStream.bufferedReader().readText()
            assertTrue(finished, "Node MCP cross-check timed out: $output")
            assertEquals(0, proc.exitValue(), "Node MCP cross-check failed: $output")
            assertTrue(output.contains(""""ok":true"""), "Unexpected Node MCP output: $output")

            // 6. Revoke invalidates key immediately
            assertTrue(grants.revoke(created.grant.id, "default"))
            val revokedResp = sendRaw(
                address,
                """{"v":1,"token":"${created.token}","tool":"get_athlete","args":{}}""" + "\n",
            )
            assertFalse(revokedResp["ok"]!!.jsonPrimitive.boolean)
            assertEquals("bad-key", revokedResp["code"]!!.jsonPrimitive.content)
        } finally {
            bridge.stop()
            store.close()
        }

        // 7. Clean shutdown removes both endpoint.json and bridge.sock
        assertFalse(bridge.isListening())
        assertFalse(Files.exists(AiEndpoint.endpointFile(dataDir)), "endpoint.json should be removed on stop()")
        if (!windows) assertFalse(Files.exists(Path.of(address)), "bridge.sock should be removed on stop()")
    }

    @Test
    fun aSilentAiAppIsHungUpOnAndTheMcpServerIsPutInTheDataFolder() {
        val dataDir = Files.createTempDirectory("daft-ai-quiet-")
        val gate = AiGate(grants = AiGrants(dataDir.resolve("ai").resolve("ai-access.json")), ask = { _, _, _, _ -> buildJsonObject {} })
        val bridge = AiSocketBridge(dataDir = dataDir, gate = gate, askTimeoutMs = 200)
        bridge.start()
        try {
            val address = assertNotNull(bridge.address)
            if (windows) {
                RandomAccessFile(address, "rw").use { pipe ->
                    val read = try { pipe.read() } catch (_: IOException) { -1 }
                    assertEquals(-1, read, "closed without an answer")
                }
            } else SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
                ch.connect(UnixDomainSocketAddress.of(address))
                assertEquals(-1, ch.read(ByteBuffer.allocate(16)), "closed without an answer")
            }
        } finally {
            bridge.stop()
        }

        val file = AiEndpoint.installMcp(dataDir, "one".encodeToByteArray())
        AiEndpoint.installMcp(dataDir, "two".encodeToByteArray())
        assertEquals("two", Files.readString(file))
        assertEquals(dataDir.resolve("ai/daft-mcp.mjs"), file)
    }
}
