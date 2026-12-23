package fit.daft.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import fit.daft.protocol.grading.QrCode
import fit.daft.sync.phonelink.ConflictNotice
import fit.daft.sync.phonelink.GrantLogEntry
import fit.daft.sync.phonelink.PhoneCopy
import fit.daft.sync.phonelink.PhoneStatus
import fit.daft.sync.phonelink.StoredGrant
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.qrModules
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The switches, in order; `read` is always on. */
private val SCOPES = listOf(
    "read" to "phoneSync.scopeRead",
    "write:rides" to "phoneSync.scopeRides",
    "write:plan" to "phoneSync.scopePlan",
    "write:wellness" to "phoneSync.scopeHealth",
    "share" to "phoneSync.scopeShare",
)
private val KINDS = setOf("rides", "ratings", "plan", "workouts", "wellness")
private val CONNECT_ERRORS = mapOf("revoked" to "connectAgain", "unsupported-version" to "startOver", "bad-link" to "startOver", "not-a-pairing-link" to "startOver", "unavailable" to "back") +
    listOf("expired", "used", "proof-rejected", "tampered", "out-of-order", "not-allowed", "other-rider", "busy", "bad-message", "closed", "unreachable", "pin-mismatch", "unknown").associateWith { "again" }
private val HOST_ERRORS = mapOf("local-network-undeclared" to "back", "unavailable" to "back", "expired" to "newCode", "closed" to "newCode", "proof-rejected" to "newCode") +
    listOf("no-network", "local-network-denied", "bad-message", "unknown").associateWith { "again" }

/** Settings > Devices & sync, below the sensors: a phone lets computers in, a computer connects to a phone. */
@Composable
fun PhoneLinkSection(
    controller: PhoneLinkController,
    nowMs: () -> Long,
    /** Reads a code from a picture; null when this device can't. */
    onOpenPicture: (() -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(controller) {
        controller.reload()
        while (true) {
            now = nowMs()
            delay(15_000) // "works for about 3 minutes" stays true while the screen is open
        }
    }
    if (state.hosts) {
        DisposableEffect(controller) { onDispose { controller.cancelHost() } }
        DaftCard { Lines { ConnectComputer(state.host, now, controller) } }
        DaftCard { Lines { ConnectedComputers(state, now, controller) } }
    }
    if (state.connects) {
        if (state.phone.rider != null) DaftCard { Lines { YourPhone(state.phone, now, controller) } }
        DaftCard { Lines { ConnectPhone(state.connect, now, controller, onOpenPicture) } }
    }
}

@Composable
private fun Lines(content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), content = content)
}

@Composable
private fun Note(text: String, live: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = DaftThemeTokens.colors.muted,
        modifier = if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
    )
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = DaftThemeTokens.colors.ink, modifier = Modifier.semantics { heading() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) { content() }
}

@Composable
private fun Main(label: String, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccentFill),
        modifier = Modifier.heightIn(min = 48.dp).daftFocusRing(),
    ) { Text(label) }
}

@Composable
private fun Other(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        modifier = Modifier.heightIn(min = 48.dp).daftFocusRing(),
    ) { Text(label) }
}

@Composable
private fun Quiet(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).daftFocusRing()) { Text(label) }
}

/** The numbers both screens show, "123 456", read out one by one. */
@Composable
private fun PairingCode(code: String) {
    Text(
        text = spacedCode(code),
        style = DaftNumericStyles.hero(DaftThemeTokens.displayFont),
        color = DaftThemeTokens.colors.ink,
        modifier = Modifier.semantics {
            contentDescription = code.toList().joinToString(" ")
            liveRegion = LiveRegionMode.Polite
        },
    )
}

@Composable
private fun Failure(prefix: String, code: String, retry: String, onClick: () -> Unit) {
    Column(
        Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
    ) {
        Heading(daftString("$prefix.$code.title"))
        Note(daftString("$prefix.$code.detail"))
    }
    Main(daftString("pc.retry.$retry"), onClick)
}

// --- phone ---

@Composable
private fun ColumnScope.ConnectComputer(at: HostScreen, now: Long, controller: PhoneLinkController) {
    DaftSectionHeader(daftString("pch.heading"))
    when (at) {
        is HostScreen.Start -> {
            Note(daftString("pch.intro"))
            if (at.denied) Note(daftString("pch.denied"), live = true)
            Main(daftString("pch.show"), controller::showCode)
        }
        HostScreen.Starting -> Note(daftString("pch.starting"), live = true)
        is HostScreen.Showing -> {
            val clipboard = LocalClipboardManager.current
            var copied by remember(at.uri) { mutableStateOf(false) }
            Note(daftString("pch.scanHelp"))
            DaftQrMatrix(
                matrix = remember(at.uri) { runCatching { qrModules(QrCode.qrMatrix(at.uri)) }.getOrNull() },
                contentDescription = daftString("kmp.settings.pairingQrCode"),
                modifier = Modifier.align(Alignment.CenterHorizontally),
                size = 264.dp,
            )
            Buttons {
                Other(daftString("pch.copyLink")) {
                    clipboard.setText(AnnotatedString(at.uri))
                    copied = true
                }
                Quiet(daftString("pch.cancel"), onClick = controller::cancelHost)
            }
            if (copied) Note(daftString("pch.copied"), live = true)
            Note(codeWorks(at.expiresAt, now))
            Note(daftString("pch.keepOpen"))
        }
        is HostScreen.Confirm -> {
            Heading(daftString("pc.allowQ", mapOf("name" to at.deviceName.ifEmpty { daftString("pc.thisComputer") })))
            PairingCode(at.code)
            Note(daftString("pch.confirmMatch"))
            Buttons {
                Main(daftString("pch.allow")) { controller.answer(true) }
                Other(daftString("pch.dontAllow")) { controller.answer(false) }
            }
        }
        HostScreen.Sending -> Note(daftString("pch.sending"), live = true)
        is HostScreen.Done -> {
            Heading(daftString("pch.doneHeading"))
            val list = listed(at.sent["rides"] ?: 0, at.sent["workouts"] ?: 0, at.sent["plan"] ?: 0)
            Note(
                when {
                    list == null -> daftString("pc.sentNothing")
                    at.deviceName.isEmpty() -> daftString("pc.sent", mapOf("list" to list))
                    else -> daftString("pc.sentTo", mapOf("list" to list, "name" to at.deviceName))
                },
                live = true,
            )
            Main(daftString("pch.close"), controller::cancelHost)
        }
        is HostScreen.Failed -> {
            val code = at.code.takeIf { it in HOST_ERRORS } ?: "unknown"
            val retry = HOST_ERRORS.getValue(code)
            Failure("pch.err", code, retry) { if (retry == "back") controller.cancelHost() else controller.showCode() }
        }
    }
}

@Composable
private fun ConnectedComputers(state: PhoneLinkState, now: Long, controller: PhoneLinkController) {
    var revoking by remember { mutableStateOf<StoredGrant?>(null) }
    var logOpen by remember { mutableStateOf(false) }
    DaftSectionHeader(daftString("computers.title"))
    Note(daftString(if (state.computers.isEmpty()) "computers.none" else "computers.note"))
    if (state.computers.isNotEmpty() && state.offline == "local-network-denied") {
        Note(daftString("computers.blocked"))
        Other(daftString("computers.allowNetwork"), onClick = controller::allowNetwork)
    }
    val say = state.say?.let { (key, name) -> daftString(key, mapOf("name" to name)) }
        ?: state.offline?.takeIf { state.stillBlocked && it in HOST_ERRORS }?.let { daftString("pch.err.$it.detail") }
    if (say != null) Note(say, live = true)
    state.computers.forEach { g ->
        HorizontalDivider(color = DaftThemeTokens.colors.line)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(g.name, style = MaterialTheme.typography.titleSmall, color = DaftThemeTokens.colors.ink)
                val lastSeen = g.lastSeenAt
                val seen = when {
                    state.connectedId == g.id -> daftString("computers.connected")
                    lastSeen != null -> daftString("computers.lastSeen", mapOf("when" to ago(lastSeen, now)))
                    else -> daftString("computers.notSeen")
                }
                Text("$seen · ${synced(g.lastSyncAt, now)}", style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
            }
            val revoke = daftString("computers.revoke")
            Quiet(revoke, Modifier.semantics { contentDescription = "$revoke ${g.name}" }) { revoking = g }
        }
        SCOPES.forEach { (scope, label) ->
            DaftSwitchRow(
                label = daftString(label),
                checked = scope == "read" || scope in g.scopes,
                onCheckedChange = { controller.setScope(g.id, scope, it) },
                enabled = scope != "read",
            )
        }
    }
    if (state.log.isNotEmpty()) {
        Quiet((if (logOpen) "▾ " else "▸ ") + daftString("computers.log")) { logOpen = !logOpen }
        if (logOpen) state.log.forEach { LogLine(it, now) }
    }
    revoking?.let { g ->
        DaftDialog(
            title = daftString("computers.revokeTitle", mapOf("name" to g.name)),
            onDismissRequest = { revoking = null },
            confirmLabel = daftString("computers.revoke"),
            onConfirm = {
                revoking = null
                controller.revoke(g)
            },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) { Note(daftString("computers.revokeMessage")) }
    }
}

@Composable
private fun LogLine(e: GrantLogEntry, now: Long) {
    val ok = e.code == "ok"
    val what = when {
        e.op == "revoke" -> daftString("computers.logRevoked")
        e.action == "access" -> daftString(if (ok) "computers.logSignIn" else "computers.logSignInRefused")
        e.action == "file" -> daftString(if (ok) "computers.logFile" else "computers.logFileRefused")
        else -> daftString(if (ok) "computers.logChange" else "computers.logChangeRefused", mapOf("what" to kind(e.collection)))
    }
    TimedLine("${e.name.ifEmpty { daftString("computers.unknown") }}: $what" + if (e.count > 1) " (${e.count})" else "", ago(e.at, now))
}

@Composable
private fun TimedLine(text: String, time: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.ink, modifier = Modifier.weight(1f))
        Text(time, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
    }
}

// --- computer ---

@Composable
private fun YourPhone(s: PhoneStatus, now: Long, controller: PhoneLinkController) {
    var forgetting by remember { mutableStateOf(false) }
    val mismatch = s.state == "cert-mismatch"
    val usable = s.state != "revoked" && s.state != "pair-again" && !mismatch
    DaftSectionHeader(daftString("yourPhone.title"))
    Column(Modifier.semantics { liveRegion = if (mismatch) LiveRegionMode.Assertive else LiveRegionMode.Polite }) {
        if (s.state != "synced" || s.waiting == 0) {
            Text(
                daftString("yourPhone.state.${s.state}"),
                style = MaterialTheme.typography.bodyMedium,
                color = if (mismatch) DaftThemeTokens.colors.danger else DaftThemeTokens.colors.muted,
            )
        }
        if (s.state != "revoked") {
            val waiting = s.waiting - s.restricted
            if (waiting > 0) Note(count("yourPhone.waiting", waiting))
            if (s.restricted > 0) Note(count("yourPhone.restricted", s.restricted))
        }
    }
    Note(synced(s.lastSyncAt, now))
    if (usable) {
        SCOPES.forEach { (scope, label) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                Text(daftString(label), style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink, modifier = Modifier.weight(1f))
                Text(
                    daftString(if (scope == "read" || scope in s.scopes) "yourPhone.on" else "yourPhone.off"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = DaftThemeTokens.colors.muted,
                )
            }
        }
        Note(daftString("yourPhone.scopesNote"))
    }
    if (s.notices.isNotEmpty()) {
        Heading(daftString("yourPhone.notices"))
        s.notices.asReversed().forEach { TimedLine(noticeText(it), ago(it.at, now)) }
        Quiet(daftString("yourPhone.clear"), onClick = controller::clearNotices)
    }
    Buttons {
        if (usable) Other(daftString("yourPhone.sync"), enabled = s.state != "syncing", onClick = controller::syncNow)
        Quiet(daftString("yourPhone.forget")) { forgetting = true }
    }
    if (forgetting) {
        DaftDialog(
            title = daftString("yourPhone.forgetTitle"),
            onDismissRequest = { forgetting = false },
            confirmLabel = daftString("yourPhone.forget"),
            onConfirm = {
                forgetting = false
                controller.forgetPhone()
            },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) {
            Note(daftString("yourPhone.forgetMessage"))
            if (s.waiting > 0) Note(count("yourPhone.forgetWaiting", s.waiting))
        }
    }
}

@Composable
private fun ConnectPhone(at: ConnectScreen, now: Long, controller: PhoneLinkController, onOpenPicture: (() -> Unit)?) {
    DaftSectionHeader(daftString("pc.heading"))
    when (at) {
        ConnectScreen.Start -> {
            Note(daftString("pc.intro"))
            Buttons {
                Main(daftString("pc.paste")) { controller.go(ConnectScreen.Paste()) }
                if (onOpenPicture != null) Other(daftString("kmp.phone.openPicture"), onClick = onOpenPicture)
            }
        }
        is ConnectScreen.Paste -> {
            var link by remember { mutableStateOf("") }
            if (at.noCode) Note(daftString("kmp.phone.noCode"), live = true)
            OutlinedTextField(
                value = link,
                onValueChange = { link = it },
                label = { Text(daftString("pc.paste")) },
                placeholder = { Text(daftString("pc.pastePlaceholder")) },
                supportingText = { Text(daftString("pc.pasteHelp")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Buttons {
                Main(daftString("pc.pasteContinue")) { if (link.isNotBlank()) controller.showLink(link) }
                Quiet(daftString("pc.cancel"), onClick = controller::cancelConnect)
            }
        }
        is ConnectScreen.Preview -> {
            Heading(daftString("pc.confirmHeading"))
            Fact(daftString("pc.phoneId"), at.phoneId)
            Fact(daftString("pc.address"), at.hosts.joinToString(", "))
            Note(daftString("pc.access"))
            Note(codeWorks(at.expiresAt, now))
            Buttons {
                Main(daftString("pc.connect"), controller::connect)
                Quiet(daftString("pc.cancel"), onClick = controller::cancelConnect)
            }
        }
        ConnectScreen.Connecting -> {
            Note(daftString("pc.connecting"), live = true)
            Quiet(daftString("pc.cancel"), onClick = controller::cancelConnect)
        }
        is ConnectScreen.Code -> {
            Heading(daftString("pc.codeHeading"))
            PairingCode(at.code)
            Note(daftString("pc.codeHelp"))
            Note(daftString("pc.codeMismatch"))
            Quiet(daftString("pc.cancel"), onClick = controller::cancelConnect)
        }
        ConnectScreen.Copying -> Note(daftString("pc.copying"), live = true)
        is ConnectScreen.Files -> {
            Note(
                if (at.total > 0) daftString("pc.files.progress", mapOf("n" to "${minOf(at.done + 1, at.total)}", "total" to "${at.total}")) else daftString("pc.copyingFiles"),
                live = true,
            )
            Quiet(daftString("pc.stopFiles"), onClick = controller::stopFiles)
        }
        is ConnectScreen.Done -> {
            Heading(daftString("pc.doneHeading"))
            Note(listed(at.copy.rides, at.copy.workouts, at.copy.plan)?.let { daftString("pc.copied", mapOf("list" to it)) } ?: daftString("pc.upToDate"), live = true)
            filesSummary(at.copy).takeIf { it.isNotEmpty() }?.let { Note(it) }
            Main(daftString("pc.close"), controller::cancelConnect)
        }
        is ConnectScreen.Failed -> {
            val code = at.code.takeIf { it in CONNECT_ERRORS } ?: "unknown"
            Failure("pc.err", code, CONNECT_ERRORS.getValue(code), controller::cancelConnect)
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
        Text(value, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = DaftThemeTokens.colors.ink)
    }
}

// --- words ---

internal fun spacedCode(code: String): String =
    if (code.length == 6 && code.all { it in '0'..'9' }) "${code.take(3)} ${code.drop(3)}" else code

/** One or more. */
@Composable
private fun count(key: String, n: Int): String = daftString(if (n == 1) "${key}One" else key, mapOf("n" to "$n"))

@Composable
private fun kind(collection: String): String = daftString("phoneSync.kind.${if (collection in KINDS) collection else "other"}")

@Composable
private fun noticeText(n: ConflictNotice): String =
    daftString("phoneSync.notice.${n.reason}", mapOf("what" to listOfNotNull(n.name ?: kind(n.collection), n.day).joinToString(", ")))

@Composable
private fun synced(at: Long?, now: Long): String =
    if (at == null) daftString("phoneSync.notSynced") else daftString("phoneSync.lastSync", mapOf("when" to ago(at, now)))

/** "1 ride, 2 workouts and 1 planned session"; null when there is nothing. */
@Composable
private fun listed(rides: Int, workouts: Int, plan: Int): String? {
    val parts = listOf("ride" to rides, "workout" to workouts, "plan" to plan).filter { it.second > 0 }
        .map { (what, n) -> daftString("pc.n.$what.${if (n == 1) "one" else "many"}", mapOf("n" to "$n")) }
    return if (parts.size > 1) daftString("pc.and", mapOf("list" to parts.dropLast(1).joinToString(", "), "last" to parts.last())) else parts.firstOrNull()
}

/** What happened to the rides' files: too large, not on the phone, or not this time. */
@Composable
private fun filesSummary(copy: PhoneCopy): String {
    val files = copy.files ?: return ""
    val codes = files.failed.map { it.second.wire }
    val tooLarge = codes.count { it == "too-large" }
    val notOnPhone = codes.count { it == "not-found" }
    return listOf("fetched" to files.fetched.size, "notOnPhone" to notOnPhone, "tooLarge" to tooLarge, "other" to codes.size - tooLarge - notOnPhone)
        .filter { it.second > 0 }
        .map { (what, n) -> daftString("pc.files.$what.${if (n == 1) "one" else "many"}", mapOf("n" to "$n")) }
        .joinToString(" ")
}

@Composable
private fun codeWorks(expiresAt: Long, now: Long): String {
    val seconds = expiresAt - now / 1000.0
    val m = (seconds / 60).roundToInt()
    val time = when {
        seconds < 60 -> daftString("pc.time.lessMinute")
        m == 1 -> daftString("pc.time.aboutMinute")
        else -> daftString("pc.time.aboutMinutes", mapOf("n" to "$m"))
    }
    return daftString("pc.codeWorks", mapOf("time" to time))
}

/** "5 minutes ago", "just now". */
@Composable
internal fun ago(ms: Long, now: Long): String {
    val s = maxOf(0L, ((now - ms) / 1000.0).roundToLong())
    val m = (s / 60.0).roundToInt()
    val h = (m / 60.0).roundToInt()
    val d = (h / 24.0).roundToInt()
    return when {
        s < 60 -> daftString("pc.ago.justNow")
        m < 60 -> if (m == 1) daftString("pc.ago.minute") else daftString("pc.ago.minutes", mapOf("n" to "$m"))
        h < 24 -> if (h == 1) daftString("pc.ago.hour") else daftString("pc.ago.hours", mapOf("n" to "$h"))
        else -> if (d == 1) daftString("pc.ago.yesterday") else daftString("pc.ago.days", mapOf("n" to "$d"))
    }
}
