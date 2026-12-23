package fit.daft.app.shared

import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.ChallengeRules
import fit.daft.feature.social.Made
import kotlin.test.assertFalse
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.feature.settings.ConnectScreen
import fit.daft.feature.settings.HostScreen
import fit.daft.feature.settings.SettingsController
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.storage.db.DaftStore
import fit.daft.sync.phonelink.NativePhoneLink
import fit.daft.sync.phonelink.PhoneTransport
import fit.daft.sync.phonelink.StartedPhoneLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A phone's server and the computers that reach it, in one process. */
private class FakeWire : NativePhoneLink {
    private var open: ((String, String) -> Unit)? = null
    private var message: ((String, String) -> Unit)? = null
    private var close: ((String, Int, String) -> Unit)? = null
    private val computers = ConcurrentHashMap<String, Computer>()
    private var ids = 0
    @Volatile var up = false
    @Volatile var reachable = true

    private inner class Computer(val id: String) : PhoneTransport {
        private val waiting = ArrayList<JsonElement>()
        private var onMessage: ((JsonElement) -> Unit)? = null
        private var onClose: ((Throwable?) -> Unit)? = null

        fun hear(text: String) {
            val m = Json.parseToJsonElement(text)
            val l = synchronized(waiting) { onMessage ?: run { waiting += m; null } }
            l?.invoke(m)
        }

        fun ended() {
            if (computers.remove(id) != null) onClose?.invoke(null)
        }

        override fun send(message: JsonElement) {
            if (computers.containsKey(id)) this@FakeWire.message?.invoke(id, message.toString())
        }

        override fun close() {
            if (computers.remove(id) != null) this@FakeWire.close?.invoke(id, 1000, "")
        }

        override fun onMessage(listener: (JsonElement) -> Unit) {
            val old = synchronized(waiting) { onMessage = listener; waiting.toList().also { waiting.clear() } }
            old.forEach(listener)
        }

        override fun onClose(listener: (Throwable?) -> Unit) { onClose = listener }
    }

    fun connect(): PhoneTransport {
        if (!up || !reachable) throw PairingException(PairingErrorCode.UNREACHABLE, "no answer")
        val c = Computer("c${ids++}")
        computers[c.id] = c
        open?.invoke(c.id, "192.168.1.9")
        return c
    }

    override suspend fun start(port: Int, awake: Boolean, ask: Boolean): StartedPhoneLink {
        up = true
        return StartedPhoneLink(listOf("192.168.1.5"), if (port > 0) port else 41234, ByteEncoding.toBase64Url(ByteArray(32) { 7 }))
    }

    override suspend fun send(connectionId: String, data: String): Boolean {
        computers[connectionId]?.hear(data) ?: return false
        return true
    }

    override suspend fun disconnect(connectionId: String) { computers[connectionId]?.ended() }
    override suspend fun stop() {
        up = false
        computers.values.toList().forEach { it.ended() }
    }

    override fun onOpen(listener: (String, String) -> Unit): () -> Unit { open = listener; return { open = null } }
    override fun onMessage(listener: (String, String) -> Unit): () -> Unit { message = listener; return { message = null } }
    override fun onClose(listener: (String, Int, String) -> Unit): () -> Unit { close = listener; return { close = null } }
}

/** Two real app containers: what the rider sees when a computer is connected to the phone, both ways. */
class PhoneAndComputerTest {
    private companion object {
        /** A day after the ride in fit-roundtrip.fit. */
        const val NOW = 1_780_400_000_000L
    }

    private lateinit var dir: File
    private val wire = FakeWire()
    private lateinit var phoneApp: AppContainer
    private lateinit var computerApp: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-phone-link-").toFile()
        phoneApp = AppContainer(TestPlatformServices(File(dir, "phone"), clock = NOW, phoneLinkServerFactory = { wire }))
        computerApp = AppContainer(TestPlatformServices(File(dir, "computer"), clock = NOW, phoneLinkClient = { _: CertificatePin -> wire.connect() }))
    }

    @After
    fun tearDown() {
        computerApp.close()
        phoneApp.close()
        dir.deleteRecursively()
    }

    private suspend fun until(what: String, test: suspend () -> Boolean) {
        runCatching { withTimeout(8_000) { while (!test()) delay(20) } }.onFailure { error("waited for: $what") }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun ride(id: String, start: Long, name: String) =
        json("""{"id":"$id","start":$start,"day":"2025-12-20","end":${start + 3_600_000},"name":"$name","sport":"cycling","duration":3600,"distance":30000,"avgPower":180}""")

    private suspend fun RiderScope.saveRide(row: JsonObject, file: ByteArray) =
        store.saveCompletedActivityAtomically(json("""{"id":${row["id"]}}"""), file, row)

    private fun fixture(name: String): ByteArray =
        generateSequence(File(".").absoluteFile) { it.parentFile }.map { File(it, "test-fixtures/$name") }.first { it.exists() }.readBytes()

    private fun JsonObject?.text(key: String): String? = this?.get(key)?.jsonPrimitive?.contentOrNull

    private suspend fun connect(phone: RiderScope, computer: RiderScope) {
        phone.phoneLink.showCode()
        until("the code") { phone.phoneLink.state.value.host is HostScreen.Showing }
        val uri = (phone.phoneLink.state.value.host as HostScreen.Showing).uri

        computerApp.handleDeepLink(uri)
        assertIs<ConnectScreen.Preview>(computer.phoneLink.state.value.connect, "a link only shows what it is")
        assertEquals("settings/devices", computerApp.openRequest.value)
        computer.phoneLink.connect()
        until("the numbers") { phone.phoneLink.state.value.host is HostScreen.Confirm && computer.phoneLink.state.value.connect is ConnectScreen.Code }
        assertEquals((phone.phoneLink.state.value.host as HostScreen.Confirm).code, (computer.phoneLink.state.value.connect as ConnectScreen.Code).code)
        assertTrue(computer.store.getAll(DaftStore.STORE_RIDE_SUMMARIES).none { it.text("id") == "ride-1" }, "nothing before Allow")
        phone.phoneLink.answer(true)
        until("the copy, now ${computer.phoneLink.state.value.connect}") { computer.phoneLink.state.value.connect.let { it is ConnectScreen.Done || it is ConnectScreen.Failed } }
        assertIs<ConnectScreen.Done>(computer.phoneLink.state.value.connect)
    }

    @Test
    fun aComputerCopiesThePhoneAndChangesTravelBothWays() = runBlocking {
        val phone = phoneApp.boot()
        val computer = computerApp.boot()
        val fit = ByteArray(70_000) { (it % 251).toByte() }
        phone.saveRide(ride("ride-1", 1_766_200_000_000, "Hills"), fit)
        phone.store.put(DaftStore.STORE_PLAN, json("""{"id":"p1","day":"2025-12-24","name":"Endurance","kind":"workout","workout":{"meta":{"name":"Endurance"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]}}"""))
        phone.store.put(DaftStore.STORE_BIKES, json("""{"id":"b1","name":"Road","type":"road"}"""))
        phone.store.kvPut(SettingsController.FTP_KV_KEY, "287")

        connect(phone, computer)
        val done = computer.phoneLink.state.value.connect as ConnectScreen.Done
        assertEquals(1, done.copy.rides)
        assertEquals(1, done.copy.plan)
        assertEquals(listOf("ride-1"), done.copy.files?.fetched)
        assertEquals("Hills", computer.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-1").text("name"))
        assertContentEquals(fit, computer.store.getActivityFitBlob("ride-1"))
        assertEquals("Endurance", computer.store.get(DaftStore.STORE_PLAN, "p1").text("name"))
        assertEquals("Road", computer.store.get(DaftStore.STORE_BIKES, "b1").text("name"))
        assertEquals(287.0, computer.ftp)
        until("done on the phone") { phone.phoneLink.state.value.host is HostScreen.Done }
        val grant = phone.phoneLink.state.value.computers.single()
        assertEquals(listOf("read"), grant.scopes)

        // a computer may only look until the phone says otherwise
        computer.store.put(DaftStore.STORE_PLAN, json("""{"id":"p2","day":"2025-12-26","name":"From the computer","kind":"workout","workout":{"meta":{"name":"Endurance"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]}}"""))
        computer.phoneConnection!!.sync()
        assertEquals("synced", computer.phoneConnection!!.status.value.state)
        assertEquals(1, computer.phoneConnection!!.status.value.restricted)
        assertNull(phone.store.get(DaftStore.STORE_PLAN, "p2"))

        phone.phoneLink.setScope(grant.id, "write:plan", true)
        phone.phoneLink.setScope(grant.id, "write:rides", true)
        until("the switches") { phone.phoneLink.state.value.computers.single().scopes.toSet().containsAll(setOf("write:plan", "write:rides")) }
        computer.store.change(DaftStore.STORE_RIDE_RATINGS, "ride-1") { json("""{"id":"ride-1","rpe":7}""") }
        val mine = fixture("fit-roundtrip.fit")
        computer.saveRide(ride("ride-2", 1_780_300_800_000, "On the computer"), mine)
        computer.phoneConnection!!.sync()
        assertEquals(0, computer.phoneConnection!!.status.value.waiting)
        assertEquals(emptyList(), computer.phoneConnection!!.status.value.notices, "log: ${phone.phoneGrants.entries()}")
        assertEquals("From the computer", phone.store.get(DaftStore.STORE_PLAN, "p2").text("name"))
        assertEquals(7, phone.store.get(DaftStore.STORE_RIDE_RATINGS, "ride-1")?.get("rpe")?.jsonPrimitive?.intOrNull)
        assertEquals("On the computer", phone.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-2").text("name"))
        assertContentEquals(mine, phone.store.getActivityFitBlob("ride-2"))
        assertTrue(phone.phoneGrants.entries().any { it.collection == "plan" && it.code == "ok" })

        // changed on both: the phone's version stays, and the computer says so
        phone.store.put(DaftStore.STORE_PLAN, json("""{"id":"p1","day":"2025-12-25","name":"Moved on the phone","kind":"workout","workout":{"meta":{"name":"Endurance"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]}}"""))
        computer.store.put(DaftStore.STORE_PLAN, json("""{"id":"p1","day":"2025-12-24","name":"Renamed on the computer","kind":"workout","workout":{"meta":{"name":"Endurance"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]}}"""))
        // deleted on the phone: gone on the computer
        phone.store.remove(DaftStore.STORE_PLAN, "p2")
        computer.phoneConnection!!.sync()
        assertEquals("Moved on the phone", computer.store.get(DaftStore.STORE_PLAN, "p1").text("name"))
        assertEquals("Moved on the phone", phone.store.get(DaftStore.STORE_PLAN, "p1").text("name"))
        assertNull(computer.store.get(DaftStore.STORE_PLAN, "p2"))
        assertEquals("conflict", computer.phoneConnection!!.status.value.notices.single().reason)

        // sharing a ride of the phone: the computer only asks, the rider answers on the phone
        assertNull(computer.circlesUi.shareDraft("ride-1"), "not allowed yet")
        phone.phoneLink.setScope(grant.id, "share", true)
        until("the share switch") { "share" in phone.phoneLink.state.value.computers.single().scopes }
        computer.phoneConnection!!.sync()
        val draft = assertNotNull(computer.circlesUi.shareDraft("ride-1"))
        assertTrue(draft.onPhone)
        assertFalse(assertNotNull(computer.circlesUi.shareDraft("ride-2")).onPhone, "this computer's own ride")
        computer.circlesUi.share(draft, listOf("public"), emptyMap(), emptyList())
        until("the request") { phone.shareRequests.value.isNotEmpty() }
        assertEquals("ride-1" to "public", phone.shareRequests.value.single().let { it.rideId to it.audience })
        phone.answerShareRequest(phone.shareRequests.value.single(), yes = false)
        until("the answer") { phone.shareRequests.value.isEmpty() }

        // the phone out of reach, then back
        wire.reachable = false
        computer.phoneConnection!!.sync()
        assertEquals("offline", computer.phoneConnection!!.status.value.state)
        wire.reachable = true

        // revoked on the phone: the computer drops the phone's data, not its own ride
        phone.phoneLink.revoke(phone.phoneLink.state.value.computers.single())
        until("the revocation") { phone.phoneLink.state.value.computers.isEmpty() }
        computer.phoneConnection!!.sync()
        assertEquals("revoked", computer.phoneConnection!!.status.value.state)
        assertNull(computer.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-1"))
        assertNotNull(computer.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-2"))
        assertNotNull(phone.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-1"))
        Unit
    }

    @Test
    fun aChallengeMadeOnTheComputerIsSignedOnThePhone() = runBlocking {
        val phone = phoneApp.boot()
        val computer = computerApp.boot()
        phone.sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example")))
        connect(phone, computer)
        val rules = ChallengeRules(id = "0123456789abcdef", title = "One hour", tier = "silver", sport = "cycling", minDurationS = 3600)
        val grant = phone.phoneLink.state.value.computers.single()
        phone.phoneLink.setScope(grant.id, "share", true)
        until("the switch") { "share" in phone.phoneLink.state.value.computers.single().scopes }
        computer.phoneConnection!!.sync()
        assertTrue(computer.challengesUi.phoneSigns())

        // no: nothing is signed
        assertEquals(Made.AskedPhone, computer.challengesUi.create(rules).getOrThrow())
        until("the request") { phone.signRequests.value.isNotEmpty() }
        assertTrue("One hour" in phone.challengesUi.lineOf(phone.signRequests.value.single()))
        phone.answerSignRequest(phone.signRequests.value.single(), yes = false)
        until("the no") { phone.signRequests.value.isEmpty() }
        assertTrue(phone.challenges.definitions().isEmpty())

        // yes: made with the phone's key, and the computer has it after the next sync
        computer.challengesUi.create(rules).getOrThrow()
        until("the request again") { phone.signRequests.value.isNotEmpty() }
        phone.answerSignRequest(phone.signRequests.value.single(), yes = true)
        until("the yes") { phone.signRequests.value.isEmpty() && phone.challenges.definitions().isNotEmpty() }
        computer.phoneConnection!!.sync()
        until("it on the computer") { computer.challengesUi.refreshProgress(); computer.challenges.definitions().isNotEmpty() }
        val c = computer.challenges.definitions().single()
        assertEquals(phone.identity.publicKey(), c.issuer)
        assertTrue(computer.challenges.isJoined(c.coordinate))
        Unit
    }

    @Test
    fun aNoOnThePhoneSharesNothingAndForgettingRemovesOnlyThePhonesData() = runBlocking {
        val phone = phoneApp.boot()
        val computer = computerApp.boot()
        phone.saveRide(ride("ride-1", 1_766_200_000_000, "Hills"), ByteArray(100) { 1 })

        phone.phoneLink.showCode()
        until("the code") { phone.phoneLink.state.value.host is HostScreen.Showing }
        computer.phoneLink.showLink((phone.phoneLink.state.value.host as HostScreen.Showing).uri)
        computer.phoneLink.connect()
        until("the numbers") { phone.phoneLink.state.value.host is HostScreen.Confirm }
        phone.phoneLink.answer(false)
        until("the no") { computer.phoneLink.state.value.connect is ConnectScreen.Failed }
        assertEquals("not-allowed", (computer.phoneLink.state.value.connect as ConnectScreen.Failed).code)
        assertEquals(HostScreen.Start(denied = true), phone.phoneLink.state.value.host)
        assertTrue(computer.store.getAll(DaftStore.STORE_RIDE_SUMMARIES).isEmpty())

        connect(phone, computer)
        computer.store.put(DaftStore.STORE_PLAN, json("""{"id":"mine","day":"2025-12-26","name":"Mine","kind":"workout","workout":{"meta":{"name":"Endurance"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]}}"""))
        computer.phoneLink.forgetPhone()
        until("the forgetting") { computer.phoneLink.state.value.phone.rider == null }
        until("the copy to be gone") { computer.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-1") == null }
        assertNotNull(computer.store.get(DaftStore.STORE_PLAN, "mine"))
        assertNotNull(phone.store.get(DaftStore.STORE_RIDE_SUMMARIES, "ride-1"))
        Unit
    }

    @Test
    fun aLinkThatIsNoPairingLinkIsExplained() = runBlocking {
        val computer = computerApp.boot()
        computer.phoneLink.showLink("https://example.org/")
        assertEquals("not-a-pairing-link", (computer.phoneLink.state.value.connect as ConnectScreen.Failed).code)
    }
}
