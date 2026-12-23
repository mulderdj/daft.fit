package fit.daft.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.labelKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.feature.settings.SettingsIntent
import fit.daft.feature.settings.ThresholdInput
import fit.daft.storage.backup.BackupError
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.maps.MapTone
import kotlinx.coroutines.launch

/** A first-start page: a centred, scrolling column with its actions pinned under it. */
@Composable
private fun FirstStartPage(actions: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val spacing = DaftThemeTokens.spacing
    Box(Modifier.fillMaxSize().background(DaftThemeTokens.colors.bg), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = spacing.s4)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = spacing.s4),
                verticalArrangement = Arrangement.spacedBy(spacing.s3),
                content = content,
            )
            Column(Modifier.fillMaxWidth().padding(vertical = spacing.s2), content = actions)
        }
    }
}

@Composable
private fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
    ) { Text(label) }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)

@Composable
private fun Title(text: String) = Text(
    text,
    Modifier.semantics { heading() },
    style = MaterialTheme.typography.titleLarge,
    color = DaftThemeTokens.colors.ink,
)

/** The first screen on a device (web: welcome.js): Start, or bring an account or a whole backup back. */
@Composable
internal fun WelcomeScreen(container: AppContainer, rider: RiderScope) {
    val colors = DaftThemeTokens.colors
    val ui = rememberCoroutineScope()
    var recovering by rememberSaveable { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var keyPass by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<PickedFile?>(null) }
    var filePass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var messageKey by remember { mutableStateOf<String?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }

    fun recover() {
        busy = true
        messageKey = "backup.restoring"
        ui.launch {
            val result = runCatching { rider.identity.importBackup(key.trim(), keyPass).wipe() }
            busy = false
            messageKey = null
            result.onSuccess {
                rider.settings.load()
                container.leaveWelcome()
            }.onFailure { messageKey = if (it is fit.daft.storage.vault.KeyVaultError) "rider.vaultUnavailable" else "welcome.mismatch" }
        }
    }

    fun restore(picked: PickedFile) {
        busy = true
        messageKey = "backup.restoring"
        ui.launch {
            // On success the rider reopens on the restored data and this screen is gone.
            container.importBackup(picked.bytes, filePass).onFailure {
                messageKey = when ((it as? BackupError)?.code) {
                    "wrong-passphrase" -> "backup.wrongPassphrase"
                    "not-a-backup" -> "backup.notABackup"
                    "unsupported" -> "backup.unsupported"
                    null -> "rider.vaultUnavailable"
                    else -> "backup.damaged"
                }
            }
            busy = false
        }
    }

    if (confirmReplace) {
        DaftDialog(
            title = daftString("backup.restoreTitle"),
            onDismissRequest = { confirmReplace = false },
            confirmLabel = daftString("backup.restoreOverwriteBtn"),
            onConfirm = { confirmReplace = false; file?.let(::restore) },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) { Text(daftString("backup.restoreConfirmNoBackup", mapOf("name" to (file?.name ?: "?"))), color = colors.ink) }
    }

    FirstStartPage(
        actions = { PrimaryButton(daftString("rider.start"), Modifier.fillMaxWidth(), enabled = !busy) { container.leaveWelcome() } },
    ) {
        Text("DAFT.fit", style = MaterialTheme.typography.titleLarge, fontSize = 36.sp, fontWeight = FontWeight.Bold, color = colors.accent)
        Title(daftString("rider.welcomeTitle"))
        Text(daftString("rider.welcomeLead"), style = MaterialTheme.typography.bodyLarge, color = colors.ink)
        messageKey?.let {
            Text(daftString(it), Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = if (busy) colors.ink else colors.danger)
        }
        if (!recovering) {
            Note(daftString("rider.recoverPrompt"))
            OutlinedButton(onClick = { recovering = true }, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(DaftThemeTokens.radii.medium)) {
                Text(daftString("rider.recoverAccount"), color = colors.ink)
            }
            return@FirstStartPage
        }
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(daftString("rider.yourBackup")) }, placeholder = { Text("ncryptsec1…") })
        PassphraseField(keyPass) { keyPass = it }
        PrimaryButton(daftString("rider.recoverAccount"), enabled = !busy && key.isNotBlank() && keyPass.isNotEmpty()) { recover() }
        Spacer(Modifier.height(DaftThemeTokens.spacing.s2))
        Text(daftString("backup.welcomeFile"), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        OutlinedButton(
            onClick = { ui.launch { container.services.importBackupFile()?.let { file = it } } },
            enabled = !busy,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        ) { Text(file?.name ?: daftString("backup.file"), color = colors.ink) }
        PassphraseField(filePass) { filePass = it }
        PrimaryButton(daftString("backup.restoreBtn"), enabled = !busy && file != null && filePass.isNotEmpty()) {
            ui.launch { if (container.riderHasRecords()) confirmReplace = true else file?.let(::restore) }
        }
    }
}

@Composable
private fun PassphraseField(value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value,
    onChange,
    Modifier.fillMaxWidth(),
    singleLine = true,
    label = { Text(daftString("rider.passphrase")) },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)

internal enum class SetupStep(val id: String) { YOU("you"), SPORT("sport"), NUMBERS("numbers"), PRIVACY("privacy"), LOOK("look") }

/**
 * The setup for a new athlete (web: rider-setup.js): five short steps, "Later" on each. A step is
 * saved as it is left, into the settings the app already has, so all of it can be changed there.
 */
@Composable
internal fun SetupScreen(container: AppContainer, rider: RiderScope) {
    val ui = rememberCoroutineScope()
    val setup = remember(rider) { RiderSetup(rider) }
    val settings by rider.settings.state.collectAsState()
    val registry by container.riders.doc.collectAsState()
    val entry = registry.find(rider.riderId) ?: RiderEntry(rider.riderId, "")
    val imperial = settings.rideBehaviour.units == "imperial"
    val share = remember(rider) { rider.sharePosts.getSettings() }

    var stepIndex by rememberSaveable { mutableStateOf(0) }
    val step = SetupStep.entries[stepIndex]
    OnBack(stepIndex > 0) { stepIndex-- }
    var name by remember(rider) { mutableStateOf(entry.name) }
    var photoNote by remember { mutableStateOf<String?>(null) }
    var sports by remember(rider) { mutableStateOf(rider.sports.value) }
    var stored by remember { mutableStateOf<SetupNumbers?>(null) }
    var numbers by remember { mutableStateOf(SetupNumbers()) }
    var audience by remember(rider) { mutableStateOf(share.defaultAudience) }
    var trimM by remember(rider) { mutableStateOf(share.trimM) }
    var suggested by remember(rider) { mutableStateOf(setup.hasSuggestedServers()) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(step, imperial) {
        if (step == SetupStep.NUMBERS) numbers = setup.numbers(imperial).also { stored = it } else stored = null
    }

    suspend fun save() {
        when (step) {
            SetupStep.YOU -> container.riders.rename(rider.riderId, name)
            SetupStep.SPORT -> rider.saveSports(sports)
            SetupStep.NUMBERS -> stored?.let { setup.saveNumbers(it, numbers, imperial) }
            SetupStep.PRIVACY -> setup.savePrivacy(audience, trimM, suggested)
            SetupStep.LOOK -> Unit // theme and map colours apply as they are tapped
        }
    }

    fun act(then: suspend () -> Unit) {
        if (busy) return
        busy = true
        ui.launch { try { then() } finally { busy = false } }
    }

    val last = step == SetupStep.entries.last()
    FirstStartPage(
        actions = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { act { container.finishSetup() } }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(daftString("setup.later"), color = DaftThemeTokens.colors.muted)
                }
                Spacer(Modifier.weight(1f))
                if (stepIndex > 0) {
                    OutlinedButton(
                        onClick = { act { save(); stepIndex-- } },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    ) { Text(daftString("setup.back"), color = DaftThemeTokens.colors.ink) }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                }
                PrimaryButton(
                    daftString(if (last) "setup.finish" else "setup.next"),
                    enabled = step != SetupStep.NUMBERS || numbers.isValid(sports, imperial),
                ) { act { save(); if (last) container.finishSetup() else stepIndex++ } }
            }
        },
    ) {
        Note(daftString("setup.step", mapOf("n" to (stepIndex + 1).toString(), "of" to SetupStep.entries.size.toString())))
        Title(daftString("setup.title.${step.id}"))
        Text(daftString("setup.lead.${step.id}"), style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink)
        when (step) {
            SetupStep.YOU -> {
                OutlinedTextField(
                    name, { name = it.take(RiderRegistry.NAME_MAX) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(daftString("setup.name")) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                val pick = {
                    ui.launch {
                        container.services.pickRiderPhoto()
                            ?.onSuccess { container.riders.setAvatar(rider.riderId, it); photoNote = "setup.photoSet" }
                            ?.onFailure { photoNote = "photo.failed" }
                    }
                    Unit
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                    PhotoButton(entry.copy(name = name.ifBlank { entry.name }), size = 64, onClick = pick)
                    Column {
                        TextButton(onClick = pick, modifier = Modifier.heightIn(min = 48.dp)) { Text(daftString("setup.photo"), color = DaftThemeTokens.colors.accent) }
                        Note(daftString(photoNote ?: "kmp.setup.photoHint"))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                    Text(daftString("settings.language"), color = DaftThemeTokens.colors.ink)
                    DaftChipSelect(
                        options = DaftLocale.entries,
                        selected = settings.locale,
                        onSelect = { rider.settings.dispatch(SettingsIntent.SelectLocale(it), ui) },
                        labelOf = { it.label },
                        contentDescription = daftString("settings.language"),
                    )
                }
                Choices(
                    daftString("setup.units"),
                    listOf("metric" to daftString("setup.metric"), "imperial" to daftString("setup.imperial")),
                    if (imperial) "imperial" else "metric",
                ) { rider.settings.dispatch(SettingsIntent.UpdateRideBehaviour(settings.rideBehaviour.copy(units = it)), ui) }
            }
            SetupStep.SPORT -> {
                Choices(daftString("setup.sportQ"), SportsChoice.entries.map { it to daftString(it.labelKey) }, sports) { sports = it }
                Note(daftString("kmp.setup.sportHint"))
            }
            SetupStep.NUMBERS -> NumbersStep(numbers, sports, imperial) { numbers = it }
            SetupStep.PRIVACY -> {
                Choices(
                    daftString("setup.audienceQ"),
                    listOf("private", "mutual", "circle", "public").map { it to daftString("setup.audience.$it") },
                    audience,
                ) { audience = it }
                val none = daftString("setup.trimNone")
                val trims = (listOf(0, 200, 300, 500, 1000) + share.trimM).distinct().sorted()
                val labels = trims.associateWith { if (it == 0) none else daftString("setup.trimM", mapOf("m" to it.toString())) }
                Text(daftString("setup.trim"), color = DaftThemeTokens.colors.ink)
                DaftChipSelect(trims, trimM, { trimM = it }, { labels.getValue(it) }, contentDescription = daftString("setup.trim"))
                Note(daftString("setup.trimHint"))
                DaftSwitchRow(daftString("setup.suggested"), suggested, { suggested = it }, supportingText = daftString("setup.suggestedHint"))
            }
            SetupStep.LOOK -> {
                Choices(
                    daftString("settings.theme"),
                    listOf(
                        DaftThemeMode.DARK to daftString("setup.theme.dark"),
                        DaftThemeMode.LIGHT to daftString("setup.theme.light"),
                        DaftThemeMode.OUTDOOR to daftString("setup.theme.outdoor"),
                        DaftThemeMode.SYSTEM to daftString("setup.theme.auto"),
                    ),
                    settings.themeMode,
                ) { rider.settings.dispatch(SettingsIntent.SelectThemeMode(it), ui) }
                Choices(
                    daftString("settings.mapTone"),
                    MapTone.entries.map { it to daftString("settings.mapTone.${it.id}") },
                    settings.mapBasemap.tone,
                ) { rider.settings.dispatch(SettingsIntent.UpdateMapBasemap(settings.mapBasemap.copy(tone = it)), ui) }
                Note(daftString("setup.connectHint"))
            }
        }
    }
}

private fun SetupNumbers.isValid(sports: SportsChoice, imperial: Boolean): Boolean {
    val ride = sports == SportsChoice.RUNNING || (ftp.isBlank() || ftpW() != null) && (hrCycling.isBlank() || ThresholdInput.hr(hrCycling) != null)
    val run = sports == SportsChoice.CYCLING || (pace.isBlank() || paceSecPerKm(imperial) != null) && (hrRunning.isBlank() || ThresholdInput.hr(hrRunning) != null)
    return (weight.isBlank() || weightKg(imperial) != null) && ride && run
}

@Composable
private fun NumbersStep(n: SetupNumbers, sports: SportsChoice, imperial: Boolean, onChange: (SetupNumbers) -> Unit) {
    NumberField(n.weight, "setup.weight", "setup.weightHint", if (imperial) "lb" else "kg", n.weightKg(imperial) != null, KeyboardType.Decimal) { onChange(n.copy(weight = it)) }
    if (sports != SportsChoice.RUNNING) {
        NumberField(n.ftp, "setup.ftp", "setup.ftpHint", "W", n.ftpW() != null) { onChange(n.copy(ftp = it)) }
    }
    if (sports != SportsChoice.CYCLING) {
        // Text keyboard: number pads have no colon.
        NumberField(n.pace, "setup.pace", "setup.paceHint", if (imperial) "/mi" else "/km", n.paceSecPerKm(imperial) != null, KeyboardType.Text) { onChange(n.copy(pace = it)) }
    }
    if (sports != SportsChoice.RUNNING) {
        NumberField(n.hrCycling, "setup.hrCycling", "setup.hrHint", "bpm", ThresholdInput.hr(n.hrCycling) != null) { onChange(n.copy(hrCycling = it)) }
    }
    if (sports != SportsChoice.CYCLING) {
        NumberField(n.hrRunning, "setup.hrRunning", "setup.hrHint", "bpm", ThresholdInput.hr(n.hrRunning) != null) { onChange(n.copy(hrRunning = it)) }
    }
    Note(daftString("setup.numbersLater"))
}

@Composable
private fun NumberField(
    value: String,
    labelKey: String,
    hintKey: String,
    unit: String,
    valid: Boolean,
    keyboard: KeyboardType = KeyboardType.Number,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), singleLine = true,
    label = { Text(daftString(labelKey)) },
    suffix = { Text(unit) },
    supportingText = { Text(daftString(hintKey)) },
    isError = value.isNotBlank() && !valid,
    keyboardOptions = KeyboardOptions(keyboardType = keyboard),
)

/** One question with a radio row per answer. */
@Composable
private fun <T> Choices(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.selectableGroup()) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.ink)
        options.forEach { (value, label) ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = value == selected, role = Role.RadioButton) { onSelect(value) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                RadioButton(selected = value == selected, onClick = null)
                Text(label, color = colors.ink)
            }
        }
    }
}
