package fit.daft.connectors

import fit.daft.domain.date.LocalDates
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add

/**
 * COROS through its own MCP server (https://github.com/coroslab/COROS-MCP), the access COROS gives any
 * app without an application: the app registers itself and the rider signs in, no secret involved.
 * The answers are reports in plain text; [CorosReports] reads them. COROS gives 50 files a day.
 */
class CorosConnector(
    http: HttpClient,
    vault: ConnectorVault,
    store: DaftStore,
    wellness: WellnessStore,
    now: () -> Long,
    private val pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) : BrandConnector(Brand.COROS, http, vault, store, wellness, now, pause) {
    private var session: String? = null
    private var ready = false
    private var calls = 0

    override suspend fun signIn(clientId: String, clientSecret: String, openBrowser: (String) -> Unit): BrandCredentials {
        ready = false
        // COROS sends each rider to the server of their region.
        val about = discover("$START/.well-known/oauth-protected-resource/mcp")
        val resource = corosUrl(str(about["resource"]))
        val issuer = corosUrl(str((about["authorization_servers"] as? JsonArray)?.firstOrNull()))
        val server = discover("${issuer.trimEnd('/')}/.well-known/oauth-authorization-server")
        val redirect = "http://127.0.0.1:${LoopbackSignIn.PORT}${LoopbackSignIn.PATH}"
        val registered = send(
            corosUrl(str(server["registration_endpoint"])), HttpMethod.Post,
            body = buildJsonObject {
                put("client_name", "DAFT.fit")
                putJsonArray("redirect_uris") { add(redirect) }
                putJsonArray("grant_types") { add("authorization_code"); add("refresh_token") }
                putJsonArray("response_types") { add("code") }
                put("token_endpoint_auth_method", "none")
                put("scope", SCOPE)
            }.toString(),
        )
        if (registered.status !in 200..299) throw failure(registered)
        val id = str(obj(parse(registered.text))?.get("client_id")) ?: throw BrandError("COROS gave no access.")
        val verifier = Pkce.random()
        val code = browserCode(
            corosUrl(str(server["authorization_endpoint"])),
            mapOf(
                "client_id" to id, "redirect_uri" to redirect, "scope" to SCOPE, "resource" to resource,
                "code_challenge" to Pkce.challenge(verifier), "code_challenge_method" to "S256",
            ),
            openBrowser,
        )
        val tokenUrl = corosUrl(str(server["token_endpoint"]))
        val answer = postToken(
            tokenUrl,
            mapOf(
                "grant_type" to "authorization_code", "client_id" to id, "code" to code, "redirect_uri" to redirect,
                "code_verifier" to verifier, "resource" to resource,
            ),
        )
        return withTokens(BrandCredentials(id, accessToken = "", resource = resource, tokenUrl = tokenUrl), answer)
    }

    override suspend fun renew(c: BrandCredentials): BrandCredentials = withTokens(
        c,
        postToken(
            corosUrl(c.tokenUrl),
            mapOf(
                "grant_type" to "refresh_token", "client_id" to c.clientId,
                "refresh_token" to c.refreshToken.orEmpty(), "resource" to c.resource.orEmpty(),
            ),
        ),
    )

    private suspend fun discover(url: String): JsonObject {
        val r = send(url, headers = mapOf(HttpHeaders.Accept to "application/json"))
        if (r.status !in 200..299) throw failure(r)
        return obj(parse(r.text)) ?: throw BrandError("COROS sent an answer the app can't read.")
    }

    /** Only COROS's own servers ever get the sign-in or the token. */
    private fun corosUrl(url: String?): String {
        val u = url?.let { runCatching { java.net.URI(it) }.getOrNull() }
        if (u?.scheme != "https" || u.host?.endsWith(".coros.com") != true) throw BrandError("COROS gave an address the app doesn't trust.")
        return url
    }

    // --- MCP ---
    private suspend fun post(message: JsonObject): Reply {
        val headers = buildMap {
            put(HttpHeaders.Accept, "application/json, text/event-stream")
            put("MCP-Protocol-Version", PROTOCOL)
            session?.let { put("Mcp-Session-Id", it) }
        }
        return authorised(corosUrl(credentials().resource), HttpMethod.Post, headers, message.toString())
    }

    private suspend fun start() {
        session = null
        val r = post(
            request("initialize") {
                put("protocolVersion", PROTOCOL)
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", "DAFT.fit"); put("version", "1") }
            },
        )
        if (r.status !in 200..299) throw failure(r)
        session = r.response.headers["Mcp-Session-Id"]
        post(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") })
        ready = true
    }

    private fun request(method: String, params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", ++calls)
        put("method", method)
        putJsonObject("params", params)
    }

    /** One tool's report. COROS now and then forgets a session (404): then a new one is started. */
    private suspend fun report(tool: String, arguments: JsonObject): String {
        for (attempt in 0..2) {
            if (attempt > 0) pause(1_000L * attempt)
            if (!ready) start()
            val r = post(request("tools/call") { put("name", tool); put("arguments", arguments) })
            if (r.status == 404 || r.status == 400) {
                ready = false
                continue
            }
            if (r.status !in 200..299) throw failure(r)
            val answer = CorosReports.message(r.text) ?: throw BrandError("COROS sent an answer the app can't read.")
            if (answer["error"].let { it != null && it != JsonNull }) throw BrandError("COROS could not answer ($tool).")
            val result = obj(answer["result"])
            val text = list(result?.get("content")).mapNotNull { str(it["text"]) }.joinToString("\n")
            if ((result?.get("isError") as? JsonPrimitive)?.content == "true" || CorosReports.isLimit(text)) {
                if (CorosReports.isLimit(text)) throw BrandError("COROS gives 50 files a day; the rest comes later.", status = 429, retryAfterMs = LIMIT_WAIT_MS)
                throw BrandError("COROS could not answer ($tool).")
            }
            return text
        }
        throw BrandError("COROS does not answer now. Try again later.")
    }

    private fun compact(day: String) = day.replace("-", "")

    /** [from]..[to] in pieces of [days], oldest first. */
    private fun windows(from: String, to: String, days: Int): List<Pair<String, String>> =
        generateSequence(from) { LocalDates.addDays(it, days) }.takeWhile { it <= to }
            .map { it to minOf(LocalDates.addDays(it, days - 1), to) }.toList()

    override suspend fun activities(fromDay: String, toDay: String): List<RideSummary> =
        windows(fromDay, toDay, LIST_DAYS).flatMap { (a, b) -> records(a, b) }.distinctBy { it.id }

    private suspend fun records(from: String, to: String): List<RideSummary> {
        val text = report(
            "querySportRecords",
            buildJsonObject {
                put("startDate", compact(from))
                put("endDate", compact(to))
                putJsonArray("sportTypeCodes") { add(ALL_SPORTS) }
                put("minDistanceKm", 0)
                put("maxDistanceKm", 0)
                put("minDurationMinutes", 0)
                put("maxDurationMinutes", 0)
                put("maxAveragePace", "")
                put("locationKeyword", "")
                put("limit", LIST_MAX)
            },
        )
        val rows = CorosReports.activities(text) ?: throw BrandError("COROS changed how it lists activities; the app needs an update.")
        if (rows.size < LIST_MAX || from == to) return rows
        // a full list may have left some out: ask for each half
        val middle = LocalDates.addDays(from, windows(from, to, 1).size / 2 - 1)
        return records(from, middle) + records(LocalDates.addDays(middle, 1), to)
    }

    override suspend fun file(row: RideSummary): ActivityFiles.Download {
        val (label, sport) = CorosReports.ids(row.id) ?: return ActivityFiles.Download(null, "unknown COROS activity", none = true)
        val text = report("queryActivityFitFileDownloadUrls", buildJsonObject { put("labelId", label); put("sportType", sport) })
        val url = CorosReports.fileUrl(text) ?: return ActivityFiles.Download(null, "COROS has no file for this activity", none = true)
        return ActivityFiles.Download(download(url))
    }

    override suspend fun health(fromDay: String, toDay: String): List<WellnessDay> {
        val days = LinkedHashMap<String, WellnessDay>()
        for ((a, b) in windows(fromDay, toDay, HEALTH_DAYS)) {
            val range = buildJsonObject { put("startDate", compact(a)); put("endDate", compact(b)) }
            optional("queryDailyHealthData", range)?.let { CorosReports.daily(it) }?.forEach { days[it.day] = it }
            optional("querySleepHrv", range)?.let { CorosReports.hrv(it) }?.forEach { (day, h) ->
                val d = days[day] ?: WellnessDay(id = "", rider = "", day = day, source = "coros", updatedAt = 0L)
                days[day] = d.copy(hrv = h.average, hrvBaselineLow = h.low, hrvBaselineHigh = h.high)
            }
        }
        return days.values.filter { it.day in fromDay..toDay }
    }

    /** A health report COROS can't make doesn't stop the activities; a sign-in or a limit does. */
    private suspend fun optional(tool: String, arguments: JsonObject): String? = try {
        report(tool, arguments)
    } catch (e: BrandError) {
        if (e.revoked || e.retryAfterMs > 0L) throw e
        null
    }

    private companion object {
        const val START = "https://mcp.coros.com"
        const val SCOPE = "openid mcp.tools offline_access"
        const val PROTOCOL = "2025-06-18"
        const val ALL_SPORTS = 65535
        const val LIST_DAYS = 90
        const val LIST_MAX = 200
        const val HEALTH_DAYS = 28
        const val LIMIT_WAIT_MS = 6 * 3_600_000L
    }
}
