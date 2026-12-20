package fit.daft.sync.phonelink

import fit.daft.protocol.BlobErrorCode
import fit.daft.protocol.BlobException
import fit.daft.protocol.BlobSync
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.ComputerPairing
import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceRelay
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.PhoneMessage
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.SealedFrame
import fit.daft.protocol.SecureChannel
import fit.daft.protocol.WriteCode
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
data class PairedPhonePin(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String, // base64url 32 bytes
) {
    fun toCertificatePin(): CertificatePin = CertificatePin(
        hosts = hosts,
        port = port,
        fingerprint = ByteEncoding.fromBase64Url(fingerprint, 32),
    )
}

@Serializable
data class PairedPhoneRecord(
    val rider: String,
    val device: String,
    val name: String,
    val scope: String = "read",
    val scopes: List<String> = listOf("read"),
    val grantId: String? = null,
    val pin: PairedPhonePin,
    val pairedAt: Long,
    val cursor: Long = 0L,
    val epoch: String? = null,
    val features: List<String> = emptyList(),
    val profile: String? = null,
    val lastSyncAt: Long? = null,
    val revokedAt: Long? = null,
)

@Serializable
private data class StoredDeviceKey(
    val pubkey: String,
    val secretKeyHex: String,
    val createdAt: Long,
    val kind: String = "device",
)

data class DeviceKeyPair(
    val pubkey: String,
    val secretKey: ByteArray,
) {
    fun wipe() = secretKey.fill(0)
}

/**
 * Computer's own device key (distinct from rider identity key), sealed via [KeyVault].
 */
class DeviceKeyStore(
    private val vault: KeyVault,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private fun read(): StoredDeviceKey? {
        val raw = vault.getItem(DEVICE_KEY) ?: return null
        return runCatching {
            val rec = json.decodeFromString(StoredDeviceKey.serializer(), raw)
            if (!ProtocolValidation.isSha256Hex(rec.secretKeyHex)) return null
            val sk = ByteEncoding.hexToBytes(rec.secretKeyHex)
            val pk = Nip01.derivePublicKey(sk)
            sk.fill(0)
            if (pk != rec.pubkey) null else rec
        }.getOrNull()
    }

    suspend fun ensureAsync(): DeviceKeyPair {
        read()?.let {
            return DeviceKeyPair(it.pubkey, ByteEncoding.hexToBytes(it.secretKeyHex))
        }
        val gen = Nip01.generateIdentity()
        val rec = StoredDeviceKey(
            pubkey = gen.pubkey,
            secretKeyHex = ByteEncoding.bytesToHex(gen.secretKey),
            createdAt = CryptoPrimitives.currentEpochSeconds(),
        )
        vault.setSecret(DEVICE_KEY, json.encodeToString(StoredDeviceKey.serializer(), rec), writePlaintextFirst = true)
        return DeviceKeyPair(gen.pubkey, gen.secretKey)
    }

    fun pubkey(): String? = read()?.pubkey

    companion object {
        const val DEVICE_KEY: String = "daftfit:device:identity.v1"
    }
}

/** Stores paired phone metadata (no secrets; guarded by `DeviceSync.assertNoSecrets`). */
class PairedPhoneStore(
    private val storage: VaultKeyValue,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private fun loadAll(): LinkedHashMap<String, PairedPhoneRecord> {
        val raw = storage.getItem(PHONES_KEY) ?: return LinkedHashMap()
        return runCatching {
            val map = json.decodeFromString<Map<String, PairedPhoneRecord>>(raw)
            LinkedHashMap(map)
        }.getOrDefault(LinkedHashMap())
    }

    private fun writeAll(map: Map<String, PairedPhoneRecord>) {
        val encoded = json.encodeToString(map)
        DeviceSync.assertNoSecrets(encoded)
        storage.setItem(PHONES_KEY, encoded)
    }

    fun list(): List<PairedPhoneRecord> = loadAll().values.toList()

    fun get(rider: String): PairedPhoneRecord? = loadAll()[rider]

    fun save(record: PairedPhoneRecord): PairedPhoneRecord {
        if (!ProtocolValidation.isPubkeyHex(record.rider) || !ProtocolValidation.isPubkeyHex(record.device)) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Bad phone record")
        }
        if (record.scope != "read") {
            throw PairingException(PairingErrorCode.NOT_ALLOWED, "Only read-only access is supported")
        }
        val normalized = record.copy(scopes = PairingV2.normalizeScopes(record.scopes))
        val map = loadAll()
        map[normalized.rider] = normalized
        writeAll(map)
        return normalized
    }

    fun update(rider: String, transform: (PairedPhoneRecord) -> PairedPhoneRecord): PairedPhoneRecord? {
        val map = loadAll()
        val cur = map[rider] ?: return null
        val updated = transform(cur).copy(rider = cur.rider, device = cur.device, scope = cur.scope)
        return save(updated)
    }

    fun forget(rider: String) {
        val map = loadAll()
        map.remove(rider)
        writeAll(map)
    }

    companion object {
        const val PHONES_KEY: String = "daftfit:paired-phones.v1"
    }
}

data class SyncFilesResult(
    val fetched: List<String>,
    val failed: List<Pair<String, BlobErrorCode>>,
)

data class PairWithPhoneResult(
    val grant: DeviceGrant,
    val code: String,
    val sync: DeviceSyncSession,
)

/**
 * Active encrypted computer <-> phone sync session over a [SecureChannel].
 * Ported from `src/daft-backend/device-sync.js:createDeviceSync`.
 */
class DeviceSyncSession(
    private val channel: SecureChannel,
    private val transport: PhoneTransport,
    private val rider: String,
    private val phones: PairedPhoneStore,
    private val replica: PhoneReplicaStore,
    private val onStatus: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stopped = false
    private val pulls = ArrayDeque<CompletableDeferred<Unit>>()
    private val changes = LinkedHashMap<String, CompletableDeferred<Pair<Boolean, WriteCode?>>>()
    private var activeFetch: FetchJob? = null
    private var activeUpload: UploadJob? = null
    private val incomingFrames = kotlinx.coroutines.channels.Channel<JsonElement>(kotlinx.coroutines.channels.Channel.UNLIMITED)

    private class FetchJob(
        val ride: String,
        val expectedSha: String?,
        val assembler: fit.daft.protocol.BlobAssembler,
        val deferred: CompletableDeferred<StoredRideFile>,
    )

    private class UploadJob(
        val ride: String,
        val sha256: String,
        val bytes: ByteArray,
        var sending: Boolean,
        val deferred: CompletableDeferred<Unit>,
    )

    init {
        scope.launch {
            for (frame in incomingFrames) {
                if (stopped) break
                try {
                    handleFrame(frame)
                } catch (t: Throwable) {
                    fail(t)
                    break
                }
            }
        }
        transport.onMessage { frame ->
            if (!stopped) incomingFrames.trySend(frame)
        }
        transport.onClose { reason ->
            fail(reason ?: PairingException(PairingErrorCode.CLOSED, "The phone disconnected"))
        }
    }

    private fun sealAndSend(element: JsonElement) {
        if (stopped) throw PairingException(PairingErrorCode.CLOSED, "The connection was closed")
        val frame = channel.sealJson(Nip01.json.encodeToString(element))
        transport.send(Nip01.json.encodeToJsonElement(SealedFrame.serializer(), frame))
    }

    private fun fail(err: Throwable) {
        if (stopped) return
        stopped = true
        incomingFrames.close()
        channel.close()
        runCatching { transport.close() }
        while (pulls.isNotEmpty()) pulls.removeFirst().completeExceptionally(err)
        changes.values.forEach { it.completeExceptionally(err) }
        changes.clear()
        activeFetch?.deferred?.completeExceptionally(err)
        activeFetch = null
        activeUpload?.deferred?.completeExceptionally(err)
        activeUpload = null
        onStatus("failed")
    }

    private suspend fun handleFrame(rawFrame: JsonElement) {
        val frame = Nip01.json.decodeFromJsonElement(SealedFrame.serializer(), rawFrame)
        val opened = channel.openElement(frame)
        val obj = opened as? JsonObject
        val type = (obj?.get("type") as? JsonPrimitive)?.contentOrNull

        if (obj != null && type != null && type.startsWith("blob-")) {
            handleBlob(obj, type)
            return
        }

        val ok = DeviceRelay.readOk(opened)
        if (ok != null) {
            val waiter = changes.remove(ok.eventId)
                ?: throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected OK for unknown event")
            waiter.complete(ok.ok to ok.code)
            return
        }

        if (obj != null && type == "welcome") {
            val welcome = Nip01.json.decodeFromJsonElement(fit.daft.protocol.Welcome.serializer(), obj)
            val scopes = PairingV2.normalizeScopes(welcome.grant.scopes)
            phones.update(rider) { it.copy(scopes = scopes, features = welcome.features) }
            onStatus("access")
            return
        }

        val msg = DeviceSync.validatePhoneMessage(opened, rider)
        if (msg is PhoneMessage.Error) {
            throw PairingException(msg.code, "The phone stopped the sync")
        }
        val dataMsg = (msg as PhoneMessage.Data).message
        replica.apply(rider, rider, opened)
        phones.update(rider) {
            it.copy(
                cursor = dataMsg.cursor,
                epoch = dataMsg.epoch,
                lastSyncAt = CryptoPrimitives.currentEpochSeconds() * 1000L,
            )
        }
        onStatus("synced")
        if (dataMsg.more != true && pulls.isNotEmpty()) {
            pulls.removeFirst().complete(Unit)
        }
    }

    private suspend fun handleBlob(obj: JsonObject, type: String) {
        val ride = (obj["ride"] as? JsonPrimitive)?.contentOrNull
        val up = activeUpload
        if (up != null && ride == up.ride && type in setOf("blob-ready", "blob-stored", "blob-error")) {
            when (type) {
                "blob-error" -> {
                    activeUpload = null
                    val codeWire = (obj["code"] as? JsonPrimitive)?.contentOrNull ?: "error"
                    val code = BlobErrorCode.fromWire(codeWire) ?: BlobErrorCode.ERROR
                    up.deferred.completeExceptionally(BlobException(code, "Phone refused ride file"))
                }
                "blob-stored" -> {
                    activeUpload = null
                    up.deferred.complete(Unit)
                }
                "blob-ready" -> if (!up.sending) {
                    up.sending = true
                    for (part in BlobSync.blobMessages(up.ride, up.bytes)) {
                        if (stopped) return
                        val el = when (part) {
                            is fit.daft.protocol.BlobChunk -> Nip01.json.encodeToJsonElement(fit.daft.protocol.BlobChunk.serializer(), part)
                            is fit.daft.protocol.BlobEnd -> Nip01.json.encodeToJsonElement(fit.daft.protocol.BlobEnd.serializer(), part)
                            else -> continue
                        }
                        sealAndSend(el)
                    }
                }
            }
            return
        }

        val job = activeFetch ?: throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected blob frame")
        val step = try {
            job.assembler.accept(obj)
        } catch (t: Throwable) {
            activeFetch = null
            job.deferred.completeExceptionally(t)
            return
        }
        if (step is fit.daft.protocol.AssemblerStep.Complete) {
            activeFetch = null
            try {
                val saved = replica.putRideFile(rider, step.ride, step.sha256, step.bytes)
                job.deferred.complete(saved)
            } catch (t: Throwable) {
                job.deferred.completeExceptionally(t)
            }
        }
    }

    fun request(collections: List<String>? = null) {
        val rec = phones.get(rider)
        val scopes = rec?.scopes ?: listOf("read")
        val features = rec?.features.orEmpty()
        val cols = collections ?: DeviceSync.SYNC_COLLECTIONS.keys.filter { c ->
            (c != "wellness" || "write:wellness" in scopes) &&
                (c !in setOf("shoes", "bikes") || c in features) &&
                (c !in CHALLENGE_COLLECTIONS || "challenges" in features)
        }
        val since = rec?.cursor ?: 0L
        val epoch = rec?.epoch
        val req = buildJsonObject {
            put("type", "req")
            put("since", since)
            put("collections", buildJsonArray { cols.forEach { add(JsonPrimitive(it)) } })
            if (since > 0L && epoch != null) put("epoch", epoch)
        }
        sealAndSend(req)
        onStatus("syncing")
    }

    suspend fun pull(timeoutMs: Long = 15_000L) {
        val deferred = CompletableDeferred<Unit>()
        pulls.addLast(deferred)
        request()
        withTimeout(timeoutMs) { deferred.await() }
    }

    suspend fun sendChange(event: NostrEvent, timeoutMs: Long = 15_000L): Pair<Boolean, WriteCode?> {
        val evJson = Nip01.json.encodeToJsonElement(NostrEvent.serializer(), event)
        DeviceSync.assertNoSecrets(evJson)
        val waiter = CompletableDeferred<Pair<Boolean, WriteCode?>>()
        changes[event.id] = waiter
        sealAndSend(buildJsonArray {
            add(JsonPrimitive("EVENT"))
            add(evJson)
        })
        return withTimeout(timeoutMs) { waiter.await() }
    }

    suspend fun fetchFile(rideId: String, sha256: String? = null, timeoutMs: Long = 30_000L): StoredRideFile {
        check(!stopped) { "Session is closed" }
        val deferred = CompletableDeferred<StoredRideFile>()
        val asm = fit.daft.protocol.BlobAssembler(ride = rideId, wantedSha256 = sha256)
        activeFetch = FetchJob(rideId, sha256, asm, deferred)
        sealAndSend(buildJsonObject {
            put("type", "blob-req")
            put("ride", rideId)
            if (sha256 != null) put("sha256", sha256)
        })
        return withTimeout(timeoutMs) { deferred.await() }
    }

    suspend fun fetchMissingFiles(limit: Int = 50): SyncFilesResult {
        val missing = replica.list(rider, "rides")
            .filter { replica.rideFileStatus(rider, it.id) == "missing" }
            .take(limit)
            .map { it.id }
        val fetched = ArrayList<String>()
        val failed = ArrayList<Pair<String, BlobErrorCode>>()
        for (rideId in missing) {
            try {
                fetchFile(rideId)
                fetched.add(rideId)
            } catch (e: BlobException) {
                failed.add(rideId to e.code)
            } catch (_: Throwable) {
                failed.add(rideId to BlobErrorCode.ERROR)
                if (stopped) break
            }
        }
        return SyncFilesResult(fetched, failed)
    }

    fun stop() {
        if (stopped) return
        runCatching { sealAndSend(buildJsonObject { put("type", "close") }) }
        stopped = true
        incomingFrames.close()
        channel.close()
        runCatching { transport.close() }
        val err = PairingException(PairingErrorCode.CLOSED, "Closed")
        while (pulls.isNotEmpty()) pulls.removeFirst().completeExceptionally(err)
        changes.values.forEach { it.completeExceptionally(err) }
        changes.clear()
        activeFetch?.deferred?.completeExceptionally(err)
        activeFetch = null
        activeUpload?.deferred?.completeExceptionally(err)
        activeUpload = null
        onStatus("stopped")
    }

    companion object {
        val CHALLENGE_COLLECTIONS: Set<String> = setOf("challenges", "clubs", "circle-directory")
    }
}

/**
 * Performs the full `pairing-v2` handshake over an open [PhoneTransport].
 */
suspend fun pairWithPhone(
    uri: String,
    deviceKeys: DeviceKeyStore,
    deviceName: String,
    transport: PhoneTransport,
    phones: PairedPhoneStore,
    replica: PhoneReplicaStore,
    profile: String? = null,
    onCode: (String) -> Unit = {},
    onStatus: (String) -> Unit = {},
    nowS: Long = CryptoPrimitives.currentEpochSeconds(),
    approvalTimeoutMs: Long = 180_000L,
): PairWithPhoneResult {
    val keys = deviceKeys.ensureAsync()
    val pairing: ComputerPairing = try {
        PairingV2.createComputerPairing(uri, keys.secretKey, deviceName, now = nowS)
    } finally {
        keys.wipe()
    }
    onCode(pairing.code)

    val approvalDeferred = CompletableDeferred<JsonElement>()
    var forwardMsg: ((JsonElement) -> Unit)? = null
    var forwardClose: ((Throwable?) -> Unit)? = null

    transport.onMessage { msg ->
        val f = forwardMsg
        if (f != null) f(msg) else if (!approvalDeferred.isCompleted) approvalDeferred.complete(msg)
    }
    transport.onClose { err ->
        val fc = forwardClose
        val reason = err ?: PairingException(PairingErrorCode.CLOSED, "The phone disconnected")
        if (fc != null) fc(reason) else if (!approvalDeferred.isCompleted) approvalDeferred.completeExceptionally(reason)
    }

    transport.send(Nip01.json.encodeToJsonElement(fit.daft.protocol.PairingHello.serializer(), pairing.hello))

    val approvalRaw = try {
        withTimeout(approvalTimeoutMs) { approvalDeferred.await() }
    } catch (t: Throwable) {
        pairing.cancel()
        runCatching { transport.close() }
        throw t
    }

    val obj = approvalRaw as? JsonObject
    if (obj != null && (obj["type"] as? JsonPrimitive)?.contentOrNull == "error") {
        val codeWire = (obj["code"] as? JsonPrimitive)?.contentOrNull ?: "bad-message"
        val code = PairingErrorCode.fromWire(codeWire) ?: PairingErrorCode.BAD_MESSAGE
        pairing.cancel()
        runCatching { transport.close() }
        throw PairingException(code, "The phone refused this computer")
    }

    val frame = Nip01.json.decodeFromJsonElement(SealedFrame.serializer(), approvalRaw)
    val accepted = pairing.acceptApproval(frame)
    val grant = accepted.grant

    val fpB64 = ByteEncoding.toBase64Url(pairing.pin.fingerprint)
    phones.save(
        PairedPhoneRecord(
            rider = grant.rider,
            device = grant.device,
            name = grant.name,
            scope = grant.scope,
            scopes = grant.scopes,
            grantId = grant.id,
            pin = PairedPhonePin(pairing.pin.hosts, pairing.pin.port, fpB64),
            pairedAt = grant.issuedAt,
            cursor = 0L,
            features = accepted.features,
            profile = profile,
        ),
    )

    val relay = object : PhoneTransport {
        override fun send(message: JsonElement) = transport.send(message)
        override fun close() = transport.close()
        override fun onMessage(listener: (JsonElement) -> Unit) {
            forwardMsg = listener
        }
        override fun onClose(listener: (Throwable?) -> Unit) {
            forwardClose = listener
        }
    }
    val session = DeviceSyncSession(
        channel = accepted.channel,
        transport = relay,
        rider = grant.rider,
        phones = phones,
        replica = replica,
        onStatus = onStatus,
    )
    onStatus("paired")
    return PairWithPhoneResult(grant = grant, code = pairing.code, sync = session)
}
