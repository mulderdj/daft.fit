package fit.daft.sync

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.relay.RelayClient
import fit.daft.sync.relay.RelaySocket
import fit.daft.sync.relay.RelaySocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlin.test.Test
import kotlin.test.assertEquals

class RelayClientRaceTest {
    /** A relay that accepts everything, answering on whichever thread sent. */
    private class OkSocket : RelaySocket {
        private val inbox = Channel<String>(Channel.UNLIMITED)
        override val isClosed: Boolean = false
        override suspend fun send(text: String) {
            val ev = Nip01.json.decodeFromJsonElement(NostrEvent.serializer(), (Nip01.json.parseToJsonElement(text) as JsonArray)[1])
            inbox.send("""["OK","${ev.id}",true,""]""")
        }
        override suspend fun receive(): String? = inbox.receiveCatching().getOrNull()
        override suspend fun close() {
            inbox.close()
        }
    }

    @Test
    fun publishesAtTheSameTimeOnOneRelayAllGetTheirAnswer() = runTest {
        val id = Nip01.generateIdentity()
        val signed = Nip01.finalizeEvent(NostrEventTemplate(kind = 1301, createdAt = 1_700_000_000L, tags = emptyList(), content = "ride"), id.secretKey)
        withContext(Dispatchers.Default) {
            val client = RelayClient(
                canContact = { true },
                signer = { error("no auth here") },
                socketFactory = RelaySocketFactory { _, _ -> OkSocket() },
                queryTimeoutMs = 3_000L,
            )
            // Connect first, so every publish shares one connection.
            client.publishOne("wss://relay.example", signed)
            val results = (0 until 2_000).map { i ->
                async { client.publishOne("wss://relay.example", signed.copy(id = "e$i")) }
            }.awaitAll()
            assertEquals(emptyList(), results.filterNot { it.ok }.map { it.reason }.distinct())
            client.close()
        }
    }
}
