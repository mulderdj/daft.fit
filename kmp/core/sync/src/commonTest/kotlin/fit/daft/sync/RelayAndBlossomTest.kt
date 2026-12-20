package fit.daft.sync

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.relay.BlossomClient
import fit.daft.sync.relay.BlossomErrorCode
import fit.daft.sync.relay.BlossomException
import fit.daft.sync.relay.RelayClient
import fit.daft.sync.relay.RelaySocket
import fit.daft.sync.relay.RelaySocketFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RelayAndBlossomTest {

    private class ScriptedRelaySocket(
        private val onClientSend: suspend (String, Channel<String>) -> Unit,
    ) : RelaySocket {
        val incoming = Channel<String>(Channel.UNLIMITED)
        override var isClosed: Boolean = false
            private set

        override suspend fun send(text: String) {
            onClientSend(text, incoming)
        }

        override suspend fun receive(): String? {
            if (isClosed) return null
            return incoming.receiveCatching().getOrNull()
        }

        override suspend fun close() {
            isClosed = true
            incoming.close()
        }
    }

    @Test
    fun relayClientHandlesNip42AuthRetryAndBlocksDisallowedUrl() = runTest {
        val id = Nip01.generateIdentity()
        val seenAuthKinds = ArrayList<Int>()
        var eventAttempts = 0
        var socketOpens = 0

        val factory = RelaySocketFactory { _, _ ->
            socketOpens++
            ScriptedRelaySocket { text, incoming ->
                val arr = Nip01.json.parseToJsonElement(text) as JsonArray
                when ((arr[0] as JsonPrimitive).content) {
                    "EVENT" -> {
                        val ev = Nip01.json.decodeFromJsonElement(NostrEvent.serializer(), arr[1])
                        eventAttempts++
                        if (eventAttempts == 1) {
                            incoming.send("""["AUTH","challenge-abc-123"]""")
                            incoming.send("""["OK","${ev.id}",false,"auth-required: sign in"]""")
                        } else {
                            incoming.send("""["OK","${ev.id}",true,""]""")
                        }
                    }

                    "AUTH" -> {
                        val authEv = Nip01.json.decodeFromJsonElement(NostrEvent.serializer(), arr[1])
                        assertTrue(Nip01.verifyEvent(authEv))
                        seenAuthKinds.add(authEv.kind)
                        incoming.send("""["OK","${authEv.id}",true,""]""")
                    }
                }
            }
        }

        val client = RelayClient(
            canContact = { it == "wss://allowed.example" },
            signer = { tmpl -> Nip01.finalizeEvent(tmpl, id.secretKey) },
            socketFactory = factory,
            idleCloseMs = 0L,
            dispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
        )

        val event = Nip01.finalizeEvent(
            NostrEventTemplate(kind = 1301, createdAt = 1_700_000_000L, tags = emptyList(), content = "hi"),
            id.secretKey,
        )

        val blocked = client.publishOne("wss://evil.example", event)
        assertFalse(blocked.ok)
        assertTrue(blocked.reason.startsWith("blocked"))
        assertEquals(0, socketOpens)

        val ok = client.publishOne("wss://allowed.example", event)
        assertTrue(ok.ok, "Expected publish OK, got: ${ok.reason}")
        assertEquals(2, eventAttempts)
        assertEquals(listOf(RelayClient.NIP42_AUTH_KIND), seenAuthKinds)
        client.close()
    }

    @Test
    fun relayClientDropsTamperedEventsOnQuery() = runTest {
        val id = Nip01.generateIdentity()
        val good = Nip01.finalizeEvent(
            NostrEventTemplate(kind = 1301, createdAt = 1_700_000_000L, tags = emptyList(), content = "good"),
            id.secretKey,
        )
        val tampered = good.copy(content = "tampered!")

        val factory = RelaySocketFactory { _, _ ->
            ScriptedRelaySocket { text, incoming ->
                val arr = Nip01.json.parseToJsonElement(text) as JsonArray
                if ((arr[0] as JsonPrimitive).content == "REQ") {
                    val subId = (arr[1] as JsonPrimitive).content
                    incoming.send(
                        Nip01.json.encodeToString(
                            buildJsonArray {
                                add(JsonPrimitive("EVENT"))
                                add(JsonPrimitive(subId))
                                add(Nip01.json.encodeToJsonElement(NostrEvent.serializer(), tampered))
                            },
                        ),
                    )
                    incoming.send(
                        Nip01.json.encodeToString(
                            buildJsonArray {
                                add(JsonPrimitive("EVENT"))
                                add(JsonPrimitive(subId))
                                add(Nip01.json.encodeToJsonElement(NostrEvent.serializer(), good))
                            },
                        ),
                    )
                    incoming.send("""["EOSE","$subId"]""")
                }
            }
        }

        val client = RelayClient(
            canContact = { true },
            signer = { Nip01.finalizeEvent(it, id.secretKey) },
            socketFactory = factory,
            idleCloseMs = 0L,
            dispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
        )
        val got = client.query(listOf("wss://relay.example"), buildJsonObject { put("limit", 10) })
        assertEquals(listOf(good.id), got.map { it.id })
        client.close()
    }

    @Test
    fun blossomClientHandlesAuthMismatchSizeAndRedirects() = runTest {
        val id = Nip01.generateIdentity()
        val payload = "hello blossom".encodeToByteArray()
        val expectedSha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(payload))
        var getCalls = 0
        var mode = "ok"

        @OptIn(InternalAPI::class)
        val engine = object : HttpClientEngineBase("fake-blossom") {
            override val config: HttpClientEngineConfig = HttpClientEngineConfig()
            override val dispatcher = Dispatchers.Unconfined
            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                val auth = data.headers[HttpHeaders.Authorization]
                val status: HttpStatusCode
                val body: ByteArray
                when {
                    mode == "redirect" -> {
                        status = HttpStatusCode.Found
                        body = ByteArray(0)
                    }
                    data.method == HttpMethod.Put && data.url.encodedPath == "/upload" -> {
                        assertTrue(auth != null && auth.startsWith("Nostr "))
                        val decodedAuth = ByteEncoding.base64ToBytes(auth.removePrefix("Nostr ")).decodeToString()
                        val authEv = Nip01.json.decodeFromString(NostrEvent.serializer(), decodedAuth)
                        assertEquals(BlossomClient.BLOSSOM_AUTH_KIND, authEv.kind)
                        assertTrue(Nip01.verifyEvent(authEv))
                        status = HttpStatusCode.OK
                        body = """{"sha256":"$expectedSha","url":"https://blossom.example/$expectedSha"}""".encodeToByteArray()
                    }
                    data.method == HttpMethod.Get -> {
                        getCalls++
                        if (mode == "corrupt") {
                            status = HttpStatusCode.OK
                            body = "corrupted bytes".encodeToByteArray()
                        } else if (getCalls == 1) {
                            status = HttpStatusCode.Unauthorized
                            body = ByteArray(0)
                        } else {
                            assertTrue(auth != null && auth.startsWith("Nostr "))
                            status = HttpStatusCode.OK
                            body = payload
                        }
                    }
                    data.method == HttpMethod.Delete -> {
                        assertTrue(auth != null && auth.startsWith("Nostr "))
                        status = HttpStatusCode.NotFound
                        body = ByteArray(0)
                    }
                    else -> {
                        status = HttpStatusCode.NotFound
                        body = ByteArray(0)
                    }
                }
                return HttpResponseData(
                    statusCode = status,
                    requestTime = GMTDate(),
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    version = HttpProtocolVersion.HTTP_1_1,
                    body = ByteReadChannel(body),
                    callContext = callContext(),
                )
            }
        }

        val client = BlossomClient(
            canContact = { it.startsWith("https://blossom.example") },
            signer = { Nip01.finalizeEvent(it, id.secretKey) },
            httpClient = HttpClient(engine) { followRedirects = false },
        )

        val uploaded = client.upload("https://blossom.example", payload)
        assertEquals(expectedSha, uploaded.sha256)

        val downloaded = client.get("https://blossom.example", expectedSha)
        assertContentEquals(payload, downloaded)
        assertEquals(2, getCalls)

        assertTrue(client.remove("https://blossom.example", expectedSha))

        mode = "corrupt"
        val mismatch = assertFailsWith<BlossomException> { client.get("https://blossom.example", expectedSha) }
        assertEquals(BlossomErrorCode.MISMATCH, mismatch.code)

        mode = "redirect"
        val redirect = assertFailsWith<BlossomException> { client.get("https://blossom.example", expectedSha) }
        assertEquals(BlossomErrorCode.REFUSED, redirect.code)

        mode = "ok"
        val tooBig = ByteArray((BlossomClient.BLOSSOM_MAX_BYTES + 1).toInt())
        val bigErr = assertFailsWith<BlossomException> { client.upload("https://blossom.example", tooBig) }
        assertEquals(BlossomErrorCode.TOO_LARGE, bigErr.code)
    }
}
