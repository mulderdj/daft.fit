package fit.daft.sync

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.relay.RelaySocket
import fit.daft.sync.relay.RelaySocketFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** One relay and one file server in memory, for tests with more riders. */
class FakeNetwork {
    val events = CopyOnWriteArrayList<NostrEvent>()
    val blobs = ConcurrentHashMap<String, ByteArray>()
    @Volatile var online = true

    /** File servers that refuse every upload: host to status and reason. */
    val refusing = ConcurrentHashMap<String, Pair<Int, String>>()

    val sockets = RelaySocketFactory { _, _ ->
        check(online) { "offline" }
        object : RelaySocket {
            private val out = Channel<String>(Channel.UNLIMITED)
            override var isClosed = false
                private set

            override suspend fun send(text: String) {
                val msg = Nip01.json.parseToJsonElement(text) as JsonArray
                when ((msg[0] as JsonPrimitive).content) {
                    "EVENT" -> {
                        val ev = Nip01.json.decodeFromJsonElement(NostrEvent.serializer(), msg[1])
                        store(ev)
                        out.send("""["OK","${ev.id}",true,""]""")
                    }
                    "REQ" -> {
                        val id = msg[1]
                        val f = msg[2] as JsonObject
                        val limit = (f["limit"] as? JsonPrimitive)?.longOrNull?.toInt() ?: Int.MAX_VALUE
                        events.filter { matches(it, f) }.sortedByDescending { it.createdAt }.take(limit).forEach {
                            out.send(JsonArray(listOf(JsonPrimitive("EVENT"), id, Nip01.json.encodeToJsonElement(NostrEvent.serializer(), it))).toString())
                        }
                        out.send(JsonArray(listOf(JsonPrimitive("EOSE"), id)).toString())
                    }
                }
            }

            override suspend fun receive(): String? = out.receiveCatching().getOrNull()
            override suspend fun close() {
                isClosed = true
                out.close()
            }
        }
    }

    private fun store(ev: NostrEvent) {
        fun d(e: NostrEvent) = e.tags.firstOrNull { it[0] == "d" }?.getOrNull(1)
        if (events.any { it.id == ev.id }) return
        if (ev.kind in 30000..39999) events.removeIf { it.kind == ev.kind && it.pubkey == ev.pubkey && d(it) == d(ev) && it.createdAt <= ev.createdAt }
        events += ev
    }

    private fun matches(ev: NostrEvent, f: JsonObject): Boolean = f.all { (k, v) ->
        fun strings() = (v as JsonArray).map { (it as JsonPrimitive).contentOrNull }
        when {
            k == "kinds" -> (v as JsonArray).any { (it as JsonPrimitive).longOrNull == ev.kind.toLong() }
            k == "authors" -> ev.pubkey in strings()
            k == "ids" -> ev.id in strings()
            k == "since" -> ev.createdAt >= (v as JsonPrimitive).longOrNull!!
            k == "until" -> ev.createdAt <= (v as JsonPrimitive).longOrNull!!
            k.startsWith("#") -> strings().let { want -> ev.tags.any { it[0] == k.drop(1) && it.getOrNull(1) in want } }
            else -> true
        }
    }

    fun http(): HttpClient = HttpClient(OkHttp) {
        followRedirects = false
        engine {
            addInterceptor { chain ->
                check(online) { "offline" }
                val req = chain.request()
                val hash = req.url.pathSegments.last()
                fun answer(code: Int, body: ByteArray = ByteArray(0)) = Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
                when (req.method) {
                    "PUT" -> refusing[req.url.host]?.let { (code, why) -> answer(code).newBuilder().header("X-Reason", why).build() } ?: run {
                        val bytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
                        blobs[ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))] = bytes
                        answer(200)
                    }
                    "DELETE" -> {
                        blobs.remove(hash)
                        answer(200)
                    }
                    else -> blobs[hash]?.let { answer(200, it) } ?: answer(404)
                }
            }
        }
    }
}
