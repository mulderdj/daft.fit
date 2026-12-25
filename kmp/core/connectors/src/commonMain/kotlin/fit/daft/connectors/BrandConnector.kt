package fit.daft.connectors

import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.training.fit.FileSummary
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import fit.daft.fit.FitCrc
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.ContentType
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The brands with a direct connection; [service] is also the source of what they bring. */
enum class Brand(val service: String, val title: String, val needsClientId: Boolean, val needsSecret: Boolean) {
    COROS("coros", "COROS", needsClientId = false, needsSecret = false),
    POLAR("polar", "Polar", needsClientId = true, needsSecret = true),
    WAHOO("wahoo", "Wahoo", needsClientId = true, needsSecret = false),
    HAMMERHEAD("hammerhead", "Hammerhead", needsClientId = true, needsSecret = true),
    ;

    companion object {
        fun of(service: String): Brand? = entries.firstOrNull { it.service == service }
    }
}

data class BrandSyncResult(
    val activities: Int = 0,
    val healthDays: Int = 0,
    val files: FilesResult = FilesResult(),
    /** What the phone's health store said about weight; null for the brands. */
    val weight: WeightRead? = null,
)

/** The newest weigh-in since [since], in kg; without one, whether reading weight was [allowed] at all. */
data class WeightRead(val kg: Double?, val since: String, val allowed: Boolean)

/** What a sign-in left behind. It is only ever kept sealed, in [ConnectorVault]. */
data class BrandCredentials(
    val clientId: String,
    val clientSecret: String? = null,
    val accessToken: String,
    val refreshToken: String? = null,
    /** 0: the token doesn't end by itself. */
    val expiresAt: Long = 0L,
    /** Wahoo asks for it again with every refresh. */
    val verifier: String? = null,
    /** COROS only: the address of the rider's region, and where it renews tokens. */
    val resource: String? = null,
    val tokenUrl: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("clientId", clientId)
        clientSecret?.let { put("clientSecret", it) }
        put("accessToken", accessToken)
        refreshToken?.let { put("refreshToken", it) }
        put("expiresAt", expiresAt)
        verifier?.let { put("verifier", it) }
        resource?.let { put("resource", it) }
        tokenUrl?.let { put("tokenUrl", it) }
    }

    companion object {
        fun of(o: JsonObject): BrandCredentials? {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            return BrandCredentials(
                clientId = s("clientId") ?: return null,
                clientSecret = s("clientSecret"),
                accessToken = s("accessToken") ?: return null,
                refreshToken = s("refreshToken"),
                expiresAt = s("expiresAt")?.toLongOrNull() ?: 0L,
                verifier = s("verifier"),
                resource = s("resource"),
                tokenUrl = s("tokenUrl"),
            )
        }
    }
}

/**
 * A watch or bike computer brand the rider signs in to with their own account, straight from this
 * device: browser sign-in, activities with their .fit files, and health data where the brand has it.
 */
abstract class BrandConnector(
    val brand: Brand,
    protected val http: HttpClient,
    private val vault: ConnectorVault,
    private val store: DaftStore,
    private val wellness: WellnessStore,
    protected val now: () -> Long,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    protected val json: Json = Json { ignoreUnknownKeys = true }
    private val files = ActivityFiles(store)
    private val service get() = brand.service
    private val tokenLock = Mutex()

    /** The rider's FTP and weight on a day, which files are read with. */
    var profileOn: (String) -> FileSummary.Profile = { FileSummary.Profile() }

    fun status(): IntervalsStatus = IntervalsMappers.computeStatus(vault.getMeta(service), now())

    fun disconnect() = vault.wipeCredentials(service)

    // --- What each brand fills in ---
    protected abstract suspend fun signIn(clientId: String, clientSecret: String, openBrowser: (String) -> Unit): BrandCredentials
    protected abstract suspend fun renew(c: BrandCredentials): BrandCredentials
    protected abstract suspend fun activities(fromDay: String, toDay: String): List<RideSummary>
    protected abstract suspend fun file(row: RideSummary): ActivityFiles.Download
    protected open suspend fun health(fromDay: String, toDay: String): List<WellnessDay> = emptyList()

    // --- Shared ---
    suspend fun connect(clientId: String, clientSecret: String, openBrowser: (String) -> Unit) {
        val got = signIn(clientId.trim(), clientSecret.trim(), openBrowser)
        tokenLock.withLock {
            vault.saveCredentials(
                service, got.toJson(),
                buildJsonObject {
                    put("revoked", false)
                    put("lastError", JsonNull)
                    put("rateLimitedUntil", JsonNull)
                },
            )
        }
    }

    protected suspend fun credentials(): BrandCredentials =
        vault.openCredentials(service)?.let(BrandCredentials::of) ?: throw BrandError("${brand.title} is not connected.")

    /** A token that still works, renewed when it is about to end or when the service refused [refused]. */
    protected suspend fun token(refused: String? = null): String = tokenLock.withLock {
        val c = credentials()
        val ends = c.expiresAt > 0L && c.expiresAt - now() < RENEW_BEFORE_MS
        if (!ends && c.accessToken != refused) return@withLock c.accessToken
        if (c.refreshToken == null) throw signInAgain()
        val next = renew(c)
        // the rider may have disconnected meanwhile
        if (status().state == "disconnected") throw BrandError("${brand.title} is not connected.")
        vault.saveCredentials(service, next.toJson())
        next.accessToken
    }

    protected fun signInAgain(): BrandError =
        BrandError("${brand.title} no longer accepts this sign-in. Connect again.", status = 401, revoked = true)

    suspend fun sync(rider: String, today: String): BrandSyncResult {
        try {
            val backfilled = (vault.getMeta(service)?.get("activitiesBackfilled") as? JsonPrimitive)?.contentOrNull == "true"
            val from = syncFrom(store, service, today, backfilled)
            val ignored = files.ignoredIds()
            var saved = 0
            for (got in activities(from.activities, today)) {
                if (got.id in ignored || got.id.removePrefix("$service-") in ignored) continue
                val here = files.row(got.id)
                files.save(
                    if (here?.hasFit == true) here.copy(name = got.name)
                    else got.copy(notes = here?.notes, workoutId = here?.workoutId, fitStatus = here?.fitStatus, rpe = here?.rpe, rating = here?.rating),
                )
                saved += 1
            }
            val days = wellness.upsertBatch(rider = rider, source = service, days = health(from.health, today), now = now()).size
            vault.updateMeta(
                service,
                buildJsonObject {
                    put("activitiesBackfilled", true)
                    put("lastSyncAt", now())
                    put("lastError", JsonNull)
                    put("rateLimitedUntil", JsonNull)
                    put("revoked", false)
                },
            )
            return BrandSyncResult(activities = saved, healthDays = days)
        } catch (e: BrandError) {
            note(e)
            throw e
        }
    }

    private fun note(e: BrandError) {
        if (status().state == "disconnected") return
        vault.updateMeta(
            service,
            buildJsonObject {
                put("lastError", e.message ?: "Sync failed.")
                if (e.revoked) put("revoked", true)
                if (e.retryAfterMs > 0L) put("rateLimitedUntil", now() + e.retryAfterMs)
            },
        )
    }

    private suspend fun checkedFile(row: RideSummary): ActivityFiles.Download {
        val got = try {
            file(row)
        } catch (e: BrandError) {
            if (e.revoked || e.retryAfterMs > 0L) note(e)
            return ActivityFiles.Download(null, e.message, none = e.status in NO_FILE, stop = e.revoked || e.retryAfterMs > 0L)
        }
        val raw = got.bytes ?: return got
        val fit = runCatching { ZipExtractor.extractFitPayload(ZipExtractor.gunzipIfNeeded(raw)) }.getOrNull()
        if (fit == null || !FitCrc.checkIntegrity(fit)) return ActivityFiles.Download(null, "the file is not a readable .fit", none = true)
        return ActivityFiles.Download(fit)
    }

    suspend fun downloadMissingFiles(max: Int, onBatch: suspend () -> Unit = {}): FilesResult =
        files.downloadMissing(service, max, profileOn, sleep, onBatch) { checkedFile(it) }

    /** The file of one activity the rider opened: whether it is here now, else why not. */
    suspend fun fetchActivityFile(id: String): Pair<Boolean, String?> {
        if (!status().connected) return false to "${brand.title} is not connected"
        val row = files.row(id) ?: return false to null
        val got = checkedFile(row)
        val problem = if (got.bytes == null) got.problem else files.keep(row, got.bytes, profileOn)
        return (got.bytes != null && problem == null) to problem
    }

    // --- HTTP ---
    protected class Reply(val status: Int, val bytes: ByteArray, val response: HttpResponse) {
        val text: String get() = bytes.decodeToString()
    }

    /** One request, as is: no token added, no redirect followed. */
    protected suspend fun send(
        url: String,
        method: HttpMethod = HttpMethod.Get,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        contentType: ContentType = ContentType.Application.Json,
    ): Reply {
        val res = try {
            http.request(url) {
                this.method = method
                headers.forEach { (k, v) -> header(k, v) }
                if (body != null) setBody(TextContent(body, contentType))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BrandError("No connection to ${brand.title}.", cause = e)
        }
        return Reply(res.status.value, res.bodyAsBytes(), res)
    }

    /** What went wrong with an answer that isn't a success; the answer itself is never shown. */
    protected fun failure(r: Reply): BrandError = when (r.status) {
        401 -> signInAgain()
        429, 503 -> BrandError(
            "${brand.title} asks to wait a while.", status = r.status,
            retryAfterMs = RetryAfterBackoff.askedWaitMs(r.response, now()).coerceAtLeast(DEFAULT_WAIT_MS),
        )
        else -> BrandError("${brand.title} answered ${r.status}.", status = r.status)
    }

    /** A request with the rider's token, once more with a new one when it is refused. */
    protected suspend fun authorised(
        url: String,
        method: HttpMethod = HttpMethod.Get,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): Reply {
        val first = token()
        val r = send(url, method, headers + (HttpHeaders.Authorization to "Bearer $first"), body)
        if (r.status != 401) return r
        return send(url, method, headers + (HttpHeaders.Authorization to "Bearer ${token(refused = first)}"), body)
    }

    protected suspend fun getJson(url: String): JsonElement {
        val r = authorised(url, headers = mapOf(HttpHeaders.Accept to "application/json"))
        if (r.status == 204) return JsonNull
        if (r.status !in 200..299) throw failure(r)
        return parse(r.text)
    }

    protected fun parse(text: String): JsonElement =
        runCatching { json.parseToJsonElement(text) }.getOrElse { throw BrandError("${brand.title} sent an answer the app can't read.") }

    /** A file from the brand's file store, whose address already holds the permission: no token goes there. */
    protected suspend fun download(address: String): ByteArray {
        var url = address
        repeat(4) {
            if (!url.startsWith("https://")) throw BrandError("${brand.title} gave an unsafe file address.")
            val r = send(url)
            if (r.status in 200..299) return r.bytes
            if (r.status !in 300..399) throw BrandError("the file could not be downloaded (${r.status})", status = r.status)
            val next = r.response.headers[HttpHeaders.Location] ?: throw BrandError("the file could not be downloaded (${r.status})")
            url = java.net.URI(url).resolve(next).toString()
        }
        throw BrandError("the file could not be downloaded")
    }

    // --- OAuth ---
    /** Opens the brand's sign-in page and waits for the browser to come back with a code. */
    protected suspend fun browserCode(authorizeUrl: String, params: Map<String, String>, openBrowser: (String) -> Unit): String =
        LoopbackSignIn().use { loop ->
            val state = Pkce.random(16)
            openBrowser(authorizeUrl + "?" + formEncode(mapOf("response_type" to "code") + params + ("state" to state)))
            loop.awaitCode(state)
        }

    @OptIn(ExperimentalEncodingApi::class)
    protected fun basic(id: String, secret: String): Map<String, String> =
        mapOf(HttpHeaders.Authorization to "Basic " + Base64.encode("$id:$secret".encodeToByteArray()))

    protected suspend fun postToken(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()): JsonObject {
        val r = send(
            url, HttpMethod.Post, headers + (HttpHeaders.Accept to "application/json"), formEncode(form),
            ContentType.Application.FormUrlEncoded,
        )
        if (r.status !in 200..299) {
            val error = str((runCatching { json.parseToJsonElement(r.text) }.getOrNull() as? JsonObject)?.get("error"))
            if (r.status == 429 || r.status >= 500) throw failure(r)
            if (error == "invalid_client") throw BrandError("${brand.title} does not know this client ID or secret.", status = r.status, revoked = true)
            throw signInAgain()
        }
        return parse(r.text) as? JsonObject ?: throw BrandError("${brand.title} sent an answer the app can't read.")
    }

    /** [base] with the tokens of [answer]; a refresh token that isn't sent again stays the old one. */
    protected fun withTokens(base: BrandCredentials, answer: JsonObject): BrandCredentials = base.copy(
        accessToken = str(answer["access_token"]) ?: throw BrandError("${brand.title} gave no access."),
        refreshToken = str(answer["refresh_token"]) ?: base.refreshToken,
        expiresAt = num(answer["expires_in"])?.let { now() + (it * 1000).toLong() } ?: 0L,
    )

    protected fun num(el: JsonElement?): Double? = IntervalsMappers.num(el)
    protected fun str(el: JsonElement?): String? = (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    protected fun obj(el: JsonElement?): JsonObject? = el as? JsonObject
    protected fun list(el: JsonElement?): List<JsonObject> = (el as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    companion object {
        private const val RENEW_BEFORE_MS = 60_000L
        private const val DEFAULT_WAIT_MS = 5 * 60_000L
        private val NO_FILE = setOf(204, 404, 410, 422)

        /** All of them, sharing one place for what they bring. */
        fun all(http: HttpClient, vault: ConnectorVault, store: DaftStore, wellness: WellnessStore, now: () -> Long): Map<Brand, BrandConnector> =
            listOf(
                CorosConnector(http, vault, store, wellness, now),
                PolarConnector(http, vault, store, wellness, now),
                WahooConnector(http, vault, store, wellness, now),
                HammerheadConnector(http, vault, store, wellness, now),
            ).associateBy { it.brand }
    }
}
