package fit.daft.protocol

import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Read-only device sync, secret scanning (`assertNoSecrets`), replica merge,
 * and `WriteGate` responder over a pairing v2 [SecureChannel].
 * Ported from `src/daft-protocol/device-sync.ts`.
 */
data class CollectionRule(
    val deletable: Boolean,
    val singleton: Boolean,
)

@Serializable
data class SyncRecord(
    val id: String,
    val updatedAt: Long,
    val data: JsonObject,
)

@Serializable
data class SyncTombstone(
    val id: String,
    val deletedAt: Long,
)

@Serializable
data class CollectionBatch(
    val records: List<SyncRecord> = emptyList(),
    val tombstones: List<SyncTombstone> = emptyList(),
)

@Serializable
data class PhoneDataMessage(
    val type: String, // "snapshot" | "changes"
    val rider: String,
    val cursor: Long,
    val collections: Map<String, CollectionBatch>,
    val more: Boolean? = null,
    val epoch: String? = null,
)

@Serializable
data class PhoneErrorMessage(
    val type: String = "error",
    val code: String,
)

sealed interface PhoneMessage {
    data class Data(val message: PhoneDataMessage) : PhoneMessage
    data class Error(val code: PairingErrorCode) : PhoneMessage
}

sealed interface ComputerMessage {
    data class Req(val since: Long, val collections: List<String>, val epoch: String? = null) : ComputerMessage
    data object Close : ComputerMessage
}

class CollectionState(
    val records: MutableMap<String, SyncRecord> = LinkedHashMap(),
    val tombstones: MutableMap<String, Long> = LinkedHashMap(),
)

data class MergeResult(
    val upserted: List<String>,
    val deleted: List<String>,
)

data class BuiltPhoneMessages(
    val messages: List<PhoneDataMessage>,
    val skipped: Int,
)

data class CollectedPhoneData(
    val data: Map<String, CollectionBatch>,
    val cursor: Long,
    val epoch: String? = null,
)

interface PhoneDataSource {
    suspend fun collect(collections: List<String>): CollectedPhoneData
    suspend fun rideFile(ride: String): ByteArray? = null
}

data class GateDecision(
    val action: String, // "change" | "file" | "access"
    val collection: String,
    val op: String,
    val code: String,
)

sealed interface GateApplyResult {
    data object Ok : GateApplyResult
    data class Rejected(val code: WriteCode, val reason: String = "") : GateApplyResult
}

sealed interface WantsFileResult {
    data object Send : WantsFileResult
    data object Have : WantsFileResult
    data class Refuse(val code: BlobErrorCode) : WantsFileResult
}

interface WriteGate {
    fun grant(): DeviceGrant?
    suspend fun apply(write: DeviceWrite, allowed: () -> Boolean): GateApplyResult =
        GateApplyResult.Rejected(WriteCode.ERROR, "this phone can't store changes yet")
    suspend fun wantsFile(ride: String, sha256: String, size: Long): WantsFileResult = WantsFileResult.Send
    suspend fun storeFile(ride: String, sha256: String, bytes: ByteArray, allowed: () -> Boolean) {}
    fun log(decision: GateDecision) {}
}

data class SyncHandleResult(
    val frames: List<SealedFrame>,
    val close: Boolean,
    val summary: Map<String, Int>? = null,
    val skipped: Int? = null,
    val fileRide: String? = null,
    val fileBytes: Int? = null,
    val fileCode: BlobErrorCode? = null,
)

object DeviceSync {
    const val SYNC_PROTOCOL = 1
    const val SYNC_MAX_RECORDS_PER_MESSAGE = 5000
    const val SYNC_MAX_ID_LENGTH = 128
    const val SYNC_MAX_DEPTH = 12
    val SYNC_MAX_MESSAGE_BYTES: Int = ((PairingV2.PAIRING_V2_MAX_FRAME_BYTES - 256) * 3 / 4) - 16

    val SYNC_COLLECTIONS: Map<String, CollectionRule> = linkedMapOf(
        "rides" to CollectionRule(deletable = true, singleton = false),
        "workouts" to CollectionRule(deletable = true, singleton = false),
        "plan" to CollectionRule(deletable = true, singleton = false),
        "ratings" to CollectionRule(deletable = true, singleton = false),
        "profile" to CollectionRule(deletable = false, singleton = true),
        "wellness" to CollectionRule(deletable = false, singleton = false),
        "shoes" to CollectionRule(deletable = true, singleton = false),
        "bikes" to CollectionRule(deletable = true, singleton = false),
        "challenges" to CollectionRule(deletable = true, singleton = false),
        "clubs" to CollectionRule(deletable = true, singleton = false),
        "circle-directory" to CollectionRule(deletable = true, singleton = false),
    )

    private val SECRET_KEY_NAME = Regex(
        """secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential""",
        RegexOption.IGNORE_CASE,
    )
    private val SECRET_VALUE = Regex(
        """(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})""",
        RegexOption.IGNORE_CASE,
    )
    private val PHONE_ERROR_CODES: Set<PairingErrorCode> = setOf(
        PairingErrorCode.NOT_A_PAIRING_LINK,
        PairingErrorCode.UNSUPPORTED_VERSION,
        PairingErrorCode.BAD_LINK,
        PairingErrorCode.EXPIRED,
        PairingErrorCode.USED,
        PairingErrorCode.PROOF_REJECTED,
        PairingErrorCode.BAD_MESSAGE,
        PairingErrorCode.OUT_OF_ORDER,
        PairingErrorCode.TAMPERED,
        PairingErrorCode.CLOSED,
        PairingErrorCode.NOT_ALLOWED,
        PairingErrorCode.REVOKED,
    )

    private fun bad(msg: String): Nothing = throw PairingException(PairingErrorCode.BAD_MESSAGE, msg)
    private fun validId(id: String): Boolean = id.isNotEmpty() && id.length <= SYNC_MAX_ID_LENGTH && id.none { it.code < 0x20 }
    fun validEpoch(e: String?): Boolean = ProtocolValidation.isHex32(e)
    private fun utf8Length(s: String): Int = s.encodeToByteArray().size

    fun assertNoSecrets(value: String, depth: Int = 0) {
        if (depth > SYNC_MAX_DEPTH) bad("Data nested too deeply")
        if (SECRET_VALUE.containsMatchIn(value)) {
            throw PairingException(PairingErrorCode.NOT_ALLOWED, "Refused data that contains a private key")
        }
    }

    fun assertNoSecrets(value: Any?, depth: Int = 0) {
        if (depth > SYNC_MAX_DEPTH) bad("Data nested too deeply")
        when (value) {
            null -> return
            is String -> assertNoSecrets(value, depth)
            is JsonPrimitive -> if (value.isString) assertNoSecrets(value.content, depth)
            is JsonArray -> for (el in value) assertNoSecrets(el, depth + 1)
            is JsonObject -> for ((k, v) in value) {
                if (SECRET_KEY_NAME.containsMatchIn(k) || SECRET_VALUE.containsMatchIn(k)) {
                    throw PairingException(PairingErrorCode.NOT_ALLOWED, "Refused data that contains a private key")
                }
                assertNoSecrets(v, depth + 1)
            }
            is List<*> -> for (el in value) assertNoSecrets(el, depth + 1)
            is Map<*, *> -> for ((k, v) in value) {
                val ks = k?.toString() ?: ""
                if (SECRET_KEY_NAME.containsMatchIn(ks) || SECRET_VALUE.containsMatchIn(ks)) {
                    throw PairingException(PairingErrorCode.NOT_ALLOWED, "Refused data that contains a private key")
                }
                assertNoSecrets(v, depth + 1)
            }
            else -> return
        }
    }

    fun isSecretFree(value: Any?): Boolean = try {
        assertNoSecrets(value)
        true
    } catch (_: Throwable) {
        false
    }

    fun validatePhoneMessage(msg: JsonElement, rider: String): PhoneMessage {
        val obj = msg as? JsonObject ?: bad("Not a message")
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: bad("Unknown message type")
        if (type == "error") {
            val codeWire = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: bad("Unknown error code")
            val code = PairingErrorCode.fromWire(codeWire)?.takeIf { it in PHONE_ERROR_CODES } ?: bad("Unknown error code")
            return PhoneMessage.Error(code)
        }
        if (type != "snapshot" && type != "changes") bad("Unknown message type")
        val msgRider = (obj["rider"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (msgRider != rider) bad("Data for a different rider")
        val cursor = (obj["cursor"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: bad("Bad cursor")
        val moreEl = obj["more"]
        val more = if (moreEl != null && moreEl !is kotlinx.serialization.json.JsonNull) {
            val b = (moreEl as? JsonPrimitive)?.booleanOrNull
            if (b != true) bad("Bad more flag")
            true
        } else {
            null
        }
        val epochEl = obj["epoch"]
        val epoch = if (epochEl != null && epochEl !is kotlinx.serialization.json.JsonNull) {
            val e = (epochEl as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (!validEpoch(e)) bad("Bad epoch")
            e
        } else {
            null
        }
        val colsObj = obj["collections"] as? JsonObject ?: bad("Bad collections")
        assertNoSecrets(colsObj)

        var count = 0
        val outCols = LinkedHashMap<String, CollectionBatch>()
        for ((name, rawBatch) in colsObj) {
            val rule = SYNC_COLLECTIONS[name] ?: bad("Unknown collection: $name")
            val batchObj = rawBatch as? JsonObject ?: bad("Bad collection batch")
            val recsArr = when (val el = batchObj["records"]) {
                null -> JsonArray(emptyList())
                is JsonArray -> el
                else -> bad("Bad collection batch")
            }
            val tombsArr = when (val el = batchObj["tombstones"]) {
                null -> JsonArray(emptyList())
                is JsonArray -> el
                else -> bad("Bad collection batch")
            }
            count += recsArr.size + tombsArr.size
            if (count > SYNC_MAX_RECORDS_PER_MESSAGE) bad("Too many records in one message")
            if (tombsArr.isNotEmpty() && !rule.deletable) bad("$name can't be deleted")
            val seenIds = HashSet<String>()
            val recs = recsArr.map { rEl ->
                val r = rEl as? JsonObject ?: bad("Bad record")
                val id = (r["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::validId) ?: bad("Bad record")
                val updatedAt = (r["updatedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: bad("Bad record")
                val data = r["data"] as? JsonObject ?: bad("Bad record")
                if (rule.singleton && id != "self") bad("$name has one record, \"self\"")
                if (!seenIds.add(id)) bad("Duplicate record in one message")
                SyncRecord(id, updatedAt, data)
            }
            val tombs = tombsArr.map { tEl ->
                val t = tEl as? JsonObject ?: bad("Bad tombstone")
                val id = (t["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::validId) ?: bad("Bad tombstone")
                val deletedAt = (t["deletedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: bad("Bad tombstone")
                SyncTombstone(id, deletedAt)
            }
            outCols[name] = CollectionBatch(recs, tombs)
        }
        return PhoneMessage.Data(
            PhoneDataMessage(type = type, rider = rider, cursor = cursor, collections = outCols, more = more, epoch = epoch),
        )
    }

    fun computerRequest(msg: JsonElement): ComputerMessage {
        val obj = msg as? JsonObject ?: throw PairingException(PairingErrorCode.NOT_ALLOWED, "Not a request")
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (type == "close") return ComputerMessage.Close
        if (type != "req") {
            throw PairingException(PairingErrorCode.NOT_ALLOWED, "This computer can only read the rider's data")
        }
        val since = (obj["since"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: bad("Bad cursor")
        val epochEl = obj["epoch"]
        val epoch = if (epochEl != null && epochEl !is kotlinx.serialization.json.JsonNull) {
            val e = (epochEl as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (!validEpoch(e)) bad("Bad epoch")
            e
        } else {
            null
        }
        val cols = when (val cEl = obj["collections"]) {
            null -> SYNC_COLLECTIONS.keys.toList()
            is JsonArray -> cEl.map { item ->
                val s = (item as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: bad("Unknown collection")
                if (s !in SYNC_COLLECTIONS) bad("Unknown collection")
                s
            }.distinct()
            else -> bad("Unknown collection")
        }
        return ComputerMessage.Req(since = since, collections = cols, epoch = epoch)
    }

    fun mergeCollection(state: CollectionState, batch: CollectionBatch, rule: CollectionRule): MergeResult {
        val upserted = ArrayList<String>()
        val deleted = ArrayList<String>()
        if (batch.tombstones.isNotEmpty() && !rule.deletable) bad("This collection can't be deleted")
        for (t in batch.tombstones) {
            val before = state.tombstones[t.id]
            state.tombstones[t.id] = maxOf(before ?: 0L, t.deletedAt)
            if (state.records.remove(t.id) != null || before == null) deleted.add(t.id)
        }
        for (r in batch.records) {
            if (r.id in state.tombstones) continue
            val cur = state.records[r.id]
            if (cur != null && (cur.updatedAt > r.updatedAt || (cur.updatedAt == r.updatedAt && cur.data.toString() >= r.data.toString()))) {
                continue
            }
            state.records[r.id] = r
            upserted.add(r.id)
        }
        return MergeResult(upserted, deleted)
    }

    fun buildPhoneMessages(
        rider: String,
        since: Long,
        collections: List<String>,
        data: Map<String, CollectionBatch>,
        cursor: Long,
        epoch: String? = null,
        maxRecords: Int = SYNC_MAX_RECORDS_PER_MESSAGE,
        maxBytes: Int = SYNC_MAX_MESSAGE_BYTES,
    ): BuiltPhoneMessages {
        val type = if (since == 0L) "snapshot" else "changes"
        data class Item(val col: String, val isRecord: Boolean, val record: SyncRecord?, val tomb: SyncTombstone?, val size: Int)
        val items = ArrayList<Item>()
        var skipped = 0
        for (name in collections) {
            val rule = SYNC_COLLECTIONS[name] ?: continue
            val batch = data[name] ?: continue
            for (r in batch.records) {
                if (r.updatedAt <= since) continue
                if (!validId(r.id) || r.updatedAt < 0 || !isSecretFree(r.data)) {
                    skipped++; continue
                }
                if (rule.singleton && r.id != "self") {
                    skipped++; continue
                }
                items.add(Item(name, true, r, null, utf8Length(Nip01.json.encodeToString(r)) + 1))
            }
            if (!rule.deletable) continue
            for (t in batch.tombstones) {
                if (t.deletedAt <= since || !validId(t.id) || t.deletedAt < 0) continue
                items.add(Item(name, false, null, t, utf8Length(Nip01.json.encodeToString(t)) + 1))
            }
        }
        val overheadMsg = PhoneDataMessage(type = type, rider = rider, cursor = 9007199254740991L, collections = emptyMap(), more = true, epoch = epoch)
        val overhead = utf8Length(Nip01.json.encodeToString(overheadMsg)) +
            SYNC_COLLECTIONS.keys.sumOf { it.length + 40 }

        val messages = ArrayList<PhoneDataMessage>()
        var curMap = LinkedHashMap<String, Pair<MutableList<SyncRecord>, MutableList<SyncTombstone>>>()
        var count = 0
        var bytes = overhead
        fun flush(hasMore: Boolean, msgCursor: Long) {
            val cols = curMap.mapValues { (_, pair) -> CollectionBatch(pair.first.toList(), pair.second.toList()) }
            messages.add(PhoneDataMessage(type = type, rider = rider, cursor = msgCursor, collections = cols, more = if (hasMore) true else null, epoch = epoch))
            curMap = LinkedHashMap()
            count = 0
            bytes = overhead
        }

        for (item in items) {
            if (overhead + item.size > maxBytes) {
                skipped++; continue
            }
            if (count > 0 && (count + 1 > maxRecords || bytes + item.size > maxBytes)) {
                flush(hasMore = true, msgCursor = since)
            }
            val bucket = curMap.getOrPut(item.col) { ArrayList<SyncRecord>() to ArrayList() }
            if (item.isRecord) bucket.first.add(item.record!!) else bucket.second.add(item.tomb!!)
            count++
            bytes += item.size
        }
        flush(hasMore = false, msgCursor = maxOf(since, cursor))
        for (m in messages) {
            assertNoSecrets(m.collections)
        }
        return BuiltPhoneMessages(messages, skipped)
    }

    fun createPhoneSyncResponder(
        channel: SecureChannel,
        rider: String,
        source: PhoneDataSource,
        maxRecords: Int = SYNC_MAX_RECORDS_PER_MESSAGE,
        maxBytes: Int = SYNC_MAX_MESSAGE_BYTES,
        fileChunkBytes: Int = BlobSync.BLOB_CHUNK_BYTES,
        fileMaxBytes: Long = BlobSync.BLOB_MAX_BYTES,
        gate: WriteGate? = null,
    ): PhoneSyncResponder = PhoneSyncResponder(channel, rider, source, maxRecords, maxBytes, fileChunkBytes, fileMaxBytes, gate)
}

class PhoneSyncResponder internal constructor(
    private val channel: SecureChannel,
    private val rider: String,
    private val source: PhoneDataSource,
    private val maxRecords: Int,
    private val maxBytes: Int,
    private val fileChunkBytes: Int,
    private val fileMaxBytes: Long,
    private val gate: WriteGate?,
) {
    var done: Boolean = false
        private set
    var recordsSent: Int = 0
        private set
    var filesSent: Int = 0
        private set

    private var uploadRide: String? = null
    private var uploadSha: String? = null
    private var uploadAsm: BlobAssembler? = null
    private var draining: String? = null

    private fun note(action: String, collection: String, op: String, code: String) {
        try {
            gate?.log(GateDecision(action, collection, op, code))
        } catch (_: Throwable) {
        }
    }

    private fun may(g: DeviceGrant?, verb: String, collection: String? = null, op: String = "put"): Boolean {
        val map = if (g != null) mapOf(g.device to g) else emptyMap()
        return PairingV2.authorizeDevice(map, g?.device ?: "", verb, collection, op) is AuthResult.Ok
    }

    private fun refusal(code: PairingErrorCode): List<SealedFrame> {
        if (channel.closed) return emptyList()
        return try {
            listOf(channel.seal(PhoneErrorMessage(code = code.wire)))
        } finally {
            channel.close()
        }
    }

    private fun end(code: PairingErrorCode): SyncHandleResult {
        done = true
        return SyncHandleResult(frames = refusal(code), close = true)
    }

    private fun answerJson(jsonText: String): SyncHandleResult =
        SyncHandleResult(
            frames = if (channel.closed) emptyList() else listOf(channel.sealJson(jsonText)),
            close = channel.closed,
        )

    private suspend fun handleChange(value: JsonElement, g: DeviceGrant): SyncHandleResult {
        val obj = value as? JsonObject ?: return end(PairingErrorCode.BAD_MESSAGE)
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.takeIf { ProtocolValidation.isSha256Hex(it) } ?: return end(PairingErrorCode.BAD_MESSAGE)
        val write = DeviceRelay.readWriteEvent(value)
        fun refuse(code: WriteCode, reason: String): SyncHandleResult {
            note("change", write?.collection ?: "?", write?.op ?: "?", code.wire)
            return answerJson(DeviceRelay.okMessageJson(id, code, reason))
        }
        if (write == null || write.device != g.device) return refuse(WriteCode.INVALID, "not a change by this computer")
        if (write.grant != g.id) return refuse(WriteCode.REVOKED, "from an earlier pairing")
        if (!may(g, "EVENT", write.collection, write.op)) return refuse(WriteCode.RESTRICTED, "not allowed on the phone")
        if (!DeviceSync.isSecretFree(write.data) || !DeviceSync.isSecretFree(write.id)) {
            return refuse(WriteCode.INVALID, "looks like it carries a key")
        }
        if (gate == null) return refuse(WriteCode.ERROR, "this phone can't store changes yet")
        val allowed: () -> Boolean = { !channel.closed && may(gate.grant(), "EVENT", write.collection, write.op) }
        val r = try {
            gate.apply(write, allowed)
        } catch (_: Throwable) {
            GateApplyResult.Rejected(WriteCode.ERROR, "couldn't be stored")
        }
        return when (r) {
            is GateApplyResult.Rejected -> refuse(r.code, r.reason)
            GateApplyResult.Ok -> {
                note("change", write.collection, write.op, "ok")
                answerJson(DeviceRelay.okMessageJson(id))
            }
        }
    }

    private suspend fun handleFileIn(msg: JsonObject, g: DeviceGrant): SyncHandleResult {
        val ride = (msg["ride"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: "?"
        val type = (msg["type"] as? JsonPrimitive)?.contentOrNull ?: ""
        fun refuse(code: BlobErrorCode): SyncHandleResult {
            uploadRide = null; uploadSha = null; uploadAsm = null
            draining = ride
            note("file", "rides", "put", code.wire)
            return answerJson(Nip01.json.encodeToString(BlobSync.blobErrorMessage(ride, code)))
        }
        val allowed: () -> Boolean = { !channel.closed && may(gate?.grant(), "BLOB_PUT") }
        if (type == "blob-put") {
            if (uploadAsm != null) return refuse(BlobErrorCode.BAD_MESSAGE)
            val put = DeviceRelay.readBlobPut(msg)
            if (put == null || put.device != g.device || put.grant != g.id) return refuse(BlobErrorCode.NOT_ALLOWED)
            if (!may(g, "BLOB_PUT")) return refuse(BlobErrorCode.RESTRICTED)
            if (!DeviceSync.isSecretFree(put.ride)) return refuse(BlobErrorCode.NOT_ALLOWED)
            if (put.size > fileMaxBytes) return refuse(BlobErrorCode.TOO_LARGE)
            if (gate == null) return refuse(BlobErrorCode.ERROR)
            val wanted = try {
                gate.wantsFile(put.ride, put.sha256, put.size)
            } catch (_: Throwable) {
                WantsFileResult.Refuse(BlobErrorCode.ERROR)
            }
            return when (wanted) {
                WantsFileResult.Have -> answerJson("""{"type":"blob-stored","ride":${Nip01.escapeJsonString(put.ride)},"sha256":${Nip01.escapeJsonString(put.sha256)}}""")
                is WantsFileResult.Refuse -> refuse(wanted.code)
                WantsFileResult.Send -> {
                    draining = null
                    uploadRide = put.ride
                    uploadSha = put.sha256
                    uploadAsm = BlobAssembler(put.ride, put.sha256, minOf(put.size, fileMaxBytes))
                    answerJson("""{"type":"blob-ready","ride":${Nip01.escapeJsonString(put.ride)},"sha256":${Nip01.escapeJsonString(put.sha256)}}""")
                }
            }
        }
        val asm = uploadAsm
        if (asm == null) {
            if (draining == null || draining != ride) return end(PairingErrorCode.BAD_MESSAGE)
            if (type == "blob-end") draining = null
            return SyncHandleResult(frames = emptyList(), close = false)
        }
        if (!allowed()) return refuse(BlobErrorCode.RESTRICTED)
        return try {
            when (val step = asm.accept(msg)) {
                AssemblerStep.Pending -> SyncHandleResult(frames = emptyList(), close = false)
                is AssemblerStep.Complete -> {
                    uploadRide = null; uploadSha = null; uploadAsm = null
                    gate!!.storeFile(step.ride, step.sha256, step.bytes, allowed)
                    note("file", "rides", "put", "ok")
                    answerJson("""{"type":"blob-stored","ride":${Nip01.escapeJsonString(step.ride)},"sha256":${Nip01.escapeJsonString(step.sha256)}}""")
                }
            }
        } catch (e: Throwable) {
            val ended = type == "blob-end"
            val res = refuse((e as? BlobException)?.code ?: BlobErrorCode.ERROR)
            if (ended) draining = null
            res
        }
    }

    suspend fun handle(frame: SealedFrame): SyncHandleResult {
        if (done) return SyncHandleResult(emptyList(), true)
        val msg: JsonElement
        var granted: DeviceGrant? = null
        val req: Any = try {
            msg = channel.openElement(frame)
            if (gate != null) {
                granted = gate.grant()
                if (granted == null) {
                    note("access", "", "", "revoked")
                    return end(PairingErrorCode.REVOKED)
                }
                if (msg is JsonArray && msg.size == 2 && (msg[0] as? JsonPrimitive)?.contentOrNull == "EVENT") {
                    return handleChange(msg[1], granted)
                }
                val t = (msg as? JsonObject)?.get("type") as? JsonPrimitive
                if (t != null && t.contentOrNull in setOf("blob-put", "blob-chunk", "blob-end")) {
                    return handleFileIn(msg, granted)
                }
            }
            val t = (msg as? JsonObject)?.get("type") as? JsonPrimitive
            if (t?.contentOrNull == "blob-req") BlobSync.blobRequest(msg) else DeviceSync.computerRequest(msg)
        } catch (err: Throwable) {
            done = true
            val code = when {
                err is PairingException -> err.code
                err is BlobException && err.code == BlobErrorCode.NOT_ALLOWED -> PairingErrorCode.NOT_ALLOWED
                else -> PairingErrorCode.BAD_MESSAGE
            }
            return SyncHandleResult(if (channel.closed) emptyList() else refusal(code), true)
        }

        if (req is ComputerMessage.Close) {
            done = true
            channel.close()
            return SyncHandleResult(emptyList(), true)
        }
        if (req is BlobRequest) {
            val bytes = try {
                source.rideFile(req.ride)
            } catch (_: Throwable) {
                null
            }
            if (channel.closed) return SyncHandleResult(emptyList(), true, fileRide = req.ride, fileBytes = 0, fileCode = BlobErrorCode.NOT_ALLOWED)
            if (bytes == null) {
                return SyncHandleResult(listOf(channel.seal(BlobSync.blobErrorMessage(req.ride, BlobErrorCode.NOT_FOUND))), false, fileRide = req.ride, fileBytes = 0, fileCode = BlobErrorCode.NOT_FOUND)
            }
            if (bytes.size.toLong() > fileMaxBytes) {
                return SyncHandleResult(listOf(channel.seal(BlobSync.blobErrorMessage(req.ride, BlobErrorCode.TOO_LARGE))), false, fileRide = req.ride, fileBytes = 0, fileCode = BlobErrorCode.TOO_LARGE)
            }
            if (req.sha256 != null && BlobSync.sha256Hex(bytes) != req.sha256) {
                return SyncHandleResult(listOf(channel.seal(BlobSync.blobErrorMessage(req.ride, BlobErrorCode.NOT_FOUND))), false, fileRide = req.ride, fileBytes = 0, fileCode = BlobErrorCode.NOT_FOUND)
            }
            filesSent++
            val frames = ArrayList<SealedFrame>()
            try {
                for (m in BlobSync.blobMessages(req.ride, bytes, fileChunkBytes, fileMaxBytes)) {
                    if (channel.closed) break
                    val f = when (m) {
                        is BlobChunk -> channel.seal(m)
                        is BlobEnd -> channel.seal(m)
                        else -> continue
                    }
                    frames.add(f)
                }
            } catch (e: Throwable) {
                if (!channel.closed) {
                    val code = (e as? BlobException)?.code ?: BlobErrorCode.BAD_MESSAGE
                    frames.add(channel.seal(BlobSync.blobErrorMessage(req.ride, code)))
                }
            }
            return SyncHandleResult(frames, channel.closed, fileRide = req.ride, fileBytes = bytes.size)
        }

        val r = req as ComputerMessage.Req
        val cols = r.collections.filter { col ->
            if (gate != null) may(granted, "REQ", col) else col != "wellness"
        }
        val collected = source.collect(cols)
        if (channel.closed) {
            done = true
            return SyncHandleResult(emptyList(), true)
        }
        if (gate != null && gate.grant() == null) return end(PairingErrorCode.REVOKED)
        val since = if (r.epoch != null && r.epoch != collected.epoch) 0L else r.since
        val built = DeviceSync.buildPhoneMessages(
            rider = rider,
            since = since,
            collections = cols,
            data = collected.data,
            cursor = collected.cursor,
            epoch = collected.epoch?.takeIf { DeviceSync.validEpoch(it) },
            maxRecords = maxRecords,
            maxBytes = maxBytes,
        )
        val summary = LinkedHashMap<String, Int>()
        for (m in built.messages) {
            for ((name, b) in m.collections) {
                summary[name] = (summary[name] ?: 0) + b.records.size
                recordsSent += b.records.size
            }
        }
        return SyncHandleResult(
            frames = built.messages.map { m ->
                val raw = Nip01.json.encodeToJsonElement(PhoneDataMessage.serializer(), m) as JsonObject
                val cleaned = JsonObject(raw.filterValues { it !is kotlinx.serialization.json.JsonNull })
                channel.sealJson(cleaned.toString())
            },
            close = false,
            summary = summary,
            skipped = built.skipped,
        )
    }
}
