package fit.daft.sync

import fit.daft.protocol.CertificatePin
import fit.daft.protocol.CollectedPhoneData
import fit.daft.protocol.CollectionBatch
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.PhoneDataSource
import fit.daft.protocol.SyncRecord
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.phonelink.DeviceKeyStore
import fit.daft.sync.phonelink.NativePhoneLink
import fit.daft.sync.phonelink.PairedPhoneStore
import fit.daft.sync.phonelink.PhoneGrantStore
import fit.daft.sync.phonelink.PhoneHost
import fit.daft.sync.phonelink.PhoneLinkServer
import fit.daft.sync.phonelink.PhoneReplicaStore
import fit.daft.sync.phonelink.PinnedWssClient
import fit.daft.sync.phonelink.StartedPhoneLink
import fit.daft.sync.phonelink.pairWithPhone
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.junit.Test
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Real loopback TLS-pinning integration test pairing [PhoneLinkServer] (Java-WebSocket TLS)
 * with [PinnedWssClient] (Ktor OkHttp with custom X509TrustManager + HostnameVerifier).
 *
 * Uses JDK EC P-256 + `SHA256withECDSA` + lightweight BC ASN.1 [V3TBSCertificateGenerator]
 * (zero `BouncyCastleProvider`, zero `Security.addProvider`).
 */
class PhoneLinkLoopbackTlsTest {

    private data class SelfSignedTls(
        val sslContext: SSLContext,
        val cert: X509Certificate,
        val fingerprint: ByteArray,
    )

    private fun generateSelfSignedEcTls(): SelfSignedTls {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()

        val sigAlgId = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256, DERNull.INSTANCE)
        val name = X500Name("CN=daftfit-phone")
        val now = System.currentTimeMillis()
        val tbsGen = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(BigInteger.valueOf(now)))
            setSignature(sigAlgId)
            setIssuer(name)
            setStartDate(Time(Date(now - 86_400_000L)))
            setEndDate(Time(Date(now + 365L * 86_400_000L)))
            setSubject(name)
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(kp.public.encoded))
        }
        val tbs = tbsGen.generateTBSCertificate()
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(tbs.encoded)
        }.sign()

        val certAsn1 = Certificate.getInstance(
            DERSequence(ASN1EncodableVector().apply {
                add(tbs)
                add(sigAlgId)
                add(DERBitString(sig))
            }),
        )
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certAsn1.encoded)) as X509Certificate

        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("phone", kp.private, charArrayOf(), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, charArrayOf())
        }
        val ssl = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
        val fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return SelfSignedTls(ssl, cert, fp)
    }

    private class LoopbackNativeLink(
        private val tls: SelfSignedTls,
        val onOpenCount: AtomicInteger = AtomicInteger(0),
        val onMessageCount: AtomicInteger = AtomicInteger(0),
    ) : NativePhoneLink {
        private val openListeners = CopyOnWriteArrayList<(String, String) -> Unit>()
        private val messageListeners = CopyOnWriteArrayList<(String, String) -> Unit>()
        private val closeListeners = CopyOnWriteArrayList<(String, Int, String) -> Unit>()
        private var server: PhoneLinkServer? = null

        override suspend fun start(port: Int, awake: Boolean, ask: Boolean): StartedPhoneLink {
            val srv = PhoneLinkServer(
                tls = tls.sslContext,
                requestedPort = port,
                maxFrameBytes = PairingV2.PAIRING_V2_MAX_FRAME_BYTES + 256,
                policy = PhoneLinkServer.Policy { local, remote ->
                    local.address.isLoopbackAddress && remote.address.isLoopbackAddress
                },
                listener = object : PhoneLinkServer.Listener {
                    override fun onOpen(id: String, remote: String) {
                        onOpenCount.incrementAndGet()
                        openListeners.forEach { it(id, remote) }
                    }

                    override fun onMessage(id: String, text: String) {
                        onMessageCount.incrementAndGet()
                        messageListeners.forEach { it(id, text) }
                    }

                    override fun onClose(id: String, code: Int, reason: String) {
                        closeListeners.forEach { it(id, code, reason) }
                    }
                },
                bindHost = "127.0.0.1",
            )
            val boundPort = srv.start()
            server = srv
            return StartedPhoneLink(
                hosts = listOf("192.168.1.42"), // valid private IPv4 for pairing-v2 URI
                port = boundPort,
                fingerprintBase64Url = ByteEncoding.toBase64Url(tls.fingerprint),
            )
        }

        override suspend fun send(connectionId: String, data: String): Boolean =
            server?.send(connectionId, data) == true

        override suspend fun disconnect(connectionId: String) {
            server?.disconnect(connectionId)
        }

        override suspend fun stop() {
            server?.stop()
            server = null
        }

        override fun onOpen(listener: (String, String) -> Unit): () -> Unit {
            openListeners.add(listener)
            return { openListeners.remove(listener) }
        }

        override fun onMessage(listener: (String, String) -> Unit): () -> Unit {
            messageListeners.add(listener)
            return { messageListeners.remove(listener) }
        }

        override fun onClose(listener: (String, Int, String) -> Unit): () -> Unit {
            closeListeners.add(listener)
            return { closeListeners.remove(listener) }
        }
    }

    @Test
    fun validFingerprintCompletesPairingEncryptedSyncAndChunkedBlobTransfer() = runBlocking {
        val env = createTempSyncEnv("loopback-ok")
        val tls = generateSelfSignedEcTls()
        val nativeLink = LoopbackNativeLink(tls)
        val riderId = Nip01.generateIdentity()

        // Multi-chunk FIT payload (> 600 KiB to span multiple 512 KiB chunks).
        val fitPayload = ByteArray(620 * 1024) { i -> (i * 31 + 7).toByte() }
        val fitSha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(fitPayload))

        val source = object : PhoneDataSource {
            override suspend fun collect(collections: List<String>): CollectedPhoneData {
                val data = LinkedHashMap<String, CollectionBatch>()
                if ("rides" in collections) {
                    data["rides"] = CollectionBatch(
                        records = listOf(
                            SyncRecord(
                                id = "ride-loop-1",
                                updatedAt = 1_700_000_010L,
                                data = buildJsonObject {
                                    put("name", "Loopback Century")
                                    put("sha256", fitSha)
                                    put("size", fitPayload.size)
                                },
                            ),
                        ),
                    )
                }
                return CollectedPhoneData(data = data, cursor = 10L, epoch = "0123456789abcdef0123456789abcdef")
            }

            override suspend fun rideFile(ride: String): ByteArray? =
                if (ride == "ride-loop-1") fitPayload else null
        }

        val phoneKv = InMemoryVaultKeyValue()
        val grantStore = PhoneGrantStore(phoneKv)
        val host = PhoneHost(
            link = nativeLink,
            riderPubkey = { riderId.pubkey },
            source = source,
            grants = grantStore,
        )

        val uri = host.start(port = 0)!!
        val parsed = PairingV2.parsePairingLinkV2(uri)

        val desktopKv = InMemoryVaultKeyValue()
        val desktopVault = KeyVault(
            base = desktopKv,
            isSecret = { it == DeviceKeyStore.DEVICE_KEY },
            initialSealers = listOf(FakeTestSealer()),
        )
        val deviceKeys = DeviceKeyStore(desktopVault)
        val phones = PairedPhoneStore(desktopKv)
        val replicaMgr = ReplicaDatabaseManager(env.context, env.driver)
        val replica = PhoneReplicaStore(replicaMgr)

        val wss = PinnedWssClient(dialHostMapper = { "127.0.0.1" })
        val transport = wss.connect(CertificatePin(parsed.hosts, parsed.port, parsed.fingerprint))

        var computerCode = ""
        val pairJob = async {
            pairWithPhone(
                uri = uri,
                deviceKeys = deviceKeys,
                deviceName = "Linux Test Box",
                transport = transport,
                phones = phones,
                replica = replica,
                onCode = { computerCode = it },
            )
        }

        // Wait for phone host to receive HELLO and emit matching verification code.
        repeat(100) {
            if (host.currentCode != null) return@repeat
            delay(25L)
        }
        assertEquals(computerCode, host.currentCode, "Pairing verification codes must match")
        assertTrue(host.allow())

        val paired = pairJob.await()
        try {
            // Encrypted collection sync populates replica_<rider>.db.
            paired.sync.pull()
            val rides = replica.list(riderId.pubkey, "rides")
            assertEquals(1, rides.size)
            assertEquals("ride-loop-1", rides.first().id)

            // Chunked multi-frame FIT blob transfer verifies exact SHA-256 and bytes.
            val fetched = paired.sync.fetchFile("ride-loop-1", sha256 = fitSha)
            assertEquals(fitSha, fetched.sha256)
            assertContentEquals(fitPayload, fetched.bytes)
        } finally {
            paired.sync.stop()
            host.stop()
            replicaMgr.closeAll()
            env.cleanup()
        }
    }

    @Test
    fun tamperedFingerprintIsHardRejectedBeforeAnyAppFrame() = runBlocking {
        val tls = generateSelfSignedEcTls()
        val nativeLink = LoopbackNativeLink(tls)
        val riderId = Nip01.generateIdentity()
        val host = PhoneHost(
            link = nativeLink,
            riderPubkey = { riderId.pubkey },
            source = object : PhoneDataSource {
                override suspend fun collect(collections: List<String>) =
                    CollectedPhoneData(emptyMap(), 0L)
            },
        )
        val uri = host.start(port = 0)!!
        val parsed = PairingV2.parsePairingLinkV2(uri)
        val tamperedFp = parsed.fingerprint.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }

        val wss = PinnedWssClient(dialHostMapper = { "127.0.0.1" })
        val err = assertFailsWith<PairingException> {
            wss.connect(CertificatePin(parsed.hosts, parsed.port, tamperedFp))
        }
        assertEquals(PairingErrorCode.PIN_MISMATCH, err.code)
        assertEquals(0, nativeLink.onOpenCount.get(), "Server onOpen must NEVER fire on TLS pin mismatch")
        assertEquals(0, nativeLink.onMessageCount.get(), "Server onMessage must NEVER fire on TLS pin mismatch")
        host.stop()
    }

    @Test
    fun defaultPinnedWssClientRejectsLoopbackHostInProductionMode() = runBlocking {
        val tls = generateSelfSignedEcTls()
        val wss = PinnedWssClient()
        val err = assertFailsWith<PairingException> {
            wss.connect(CertificatePin(listOf("127.0.0.1"), 8443, tls.fingerprint))
        }
        assertEquals(PairingErrorCode.BAD_LINK, err.code)
    }
}
