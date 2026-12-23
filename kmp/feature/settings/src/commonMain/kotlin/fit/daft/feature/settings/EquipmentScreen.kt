package fit.daft.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fit.daft.training.history.Gear
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDateField
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/** You > Equipment: Bikes, then Shoes (`src/views/bikes-panel.js`, `shoes-panel.js`). */
@Composable
fun EquipmentScreen(controller: GearController, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    fun act(block: suspend GearController.() -> Unit) { scope.launch { controller.block() } }
    LaunchedEffect(controller) { controller.load() }
    LaunchedEffect(state.serviceLogged) {
        if (state.serviceLogged != null) {
            delay(UNDO_MS)
            controller.dismissServiceLogged()
        }
    }
    EquipmentContent(state, ::act, modifier)
}

@Composable
internal fun EquipmentContent(
    state: GearUiState,
    act: (suspend GearController.() -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    editing: String? = null,
) {
    val colors = DaftThemeTokens.colors
    // null: no form; "bike" or "shoe": a new one; else the id being edited
    var form by rememberSaveable { mutableStateOf(editing) }
    val close = { form = null }
    OnBack(form != null, close)
    var retiring by remember { mutableStateOf<Retiring?>(null) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        GearSection(
            title = daftString("bikes.title"),
            lead = daftString("bikes.lead"),
            empty = daftString("bikes.empty"),
            rows = state.bikes,
            isRetired = { it.bike.retiredAt != null },
            retiredCount = { daftString("bikes.retiredCount", mapOf("n" to it.toString())) },
            addLabel = daftString("bikes.addBike"),
            onAdd = { form = NEW_BIKE },
            newForm = if (form != NEW_BIKE) null else {
                {
                    BikeForm(null, state.today, close) { f, default, older ->
                        close()
                        act { addBike(f, default, older) }
                    }
                }
            },
        ) { r ->
            BikeRow(r, state.serviceLogged?.bikeId == r.bike.id, onUndo = { act { undoService() } }) {
                if (form == r.bike.id) {
                    BikeForm(r, state.today, close) { f, _, _ ->
                        close()
                        act { editBike(r.bike.id, f) }
                    }
                } else {
                    Actions {
                        GearButton(daftString("bikes.edit")) { form = r.bike.id }
                        if (r.bike.retiredAt == null) {
                            if (!r.bike.isDefault) GearButton(daftString("bikes.makeDefaultShort")) { act { makeDefaultBike(r.bike.id) } }
                            if (r.serviceKm != null) GearButton(daftString("bikes.logService")) { act { logService(r.bike.id) } }
                            GearButton(daftString("bikes.retire")) { retiring = Retiring("bikes", r.bike.id, r.bike.name) }
                        }
                    }
                }
            }
        }
        GearSection(
            title = daftString("shoes.title"),
            lead = daftString("shoes.lead"),
            empty = daftString("shoes.empty"),
            rows = state.shoes,
            isRetired = { it.shoe.retiredAt != null },
            retiredCount = { daftString("shoes.retiredCount", mapOf("n" to it.toString())) },
            addLabel = daftString("shoes.addShoe"),
            onAdd = { form = NEW_SHOE },
            newForm = if (form != NEW_SHOE) null else {
                {
                    ShoeForm(null, close) { f, default, older ->
                        close()
                        act { addShoe(f, default, older) }
                    }
                }
            },
        ) { r ->
            ShoeRow(r) {
                if (form == r.shoe.id) {
                    ShoeForm(r, close) { f, _, _ ->
                        close()
                        act { editShoe(r.shoe.id, f) }
                    }
                } else {
                    Actions {
                        GearButton(daftString("shoes.edit")) { form = r.shoe.id }
                        if (r.shoe.retiredAt == null) {
                            if (!r.shoe.isDefault) GearButton(daftString("shoes.makeDefaultShort")) { act { makeDefaultShoe(r.shoe.id) } }
                            GearButton(daftString("shoes.retire")) { retiring = Retiring("shoes", r.shoe.id, r.shoe.name) }
                        }
                    }
                }
            }
        }
    }
    retiring?.let { g ->
        DaftDialog(
            title = daftString("${g.kind}.retireTitle", mapOf("name" to g.name)),
            onDismissRequest = { retiring = null },
            confirmLabel = daftString("${g.kind}.retire"),
            onConfirm = {
                retiring = null
                act { if (g.kind == "bikes") retireBike(g.id) else retireShoe(g.id) }
            },
            dismissLabel = daftString("common.cancel"),
        ) { Text(daftString("${g.kind}.retireBody"), color = colors.ink) }
    }
}

private data class Retiring(val kind: String, val id: String, val name: String)

@Composable
private fun <T> GearSection(
    title: String,
    lead: String,
    empty: String,
    rows: List<T>,
    isRetired: (T) -> Boolean,
    retiredCount: @Composable (Int) -> String,
    addLabel: String,
    onAdd: () -> Unit,
    newForm: (@Composable () -> Unit)?,
    row: @Composable (T) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val (retired, active) = rows.partition(isRetired)
    var showRetired by rememberSaveable { mutableStateOf(false) }
    DaftCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(title)
            Text(if (active.isEmpty()) empty else lead, style = MaterialTheme.typography.bodyMedium, color = colors.muted)
            active.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider(color = colors.line)
                row(r)
            }
            if (newForm != null) {
                if (active.isNotEmpty()) HorizontalDivider(color = colors.line)
                newForm()
            } else {
                Button(
                    onClick = onAdd,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) { Text(addLabel) }
            }
            if (retired.isNotEmpty()) {
                GearButton(retiredCount(retired.size)) { showRetired = !showRetired }
                if (showRetired) retired.forEach { row(it) }
            }
        }
    }
}

@Composable
private fun BikeRow(r: Gear.BikeTotal, justServiced: Boolean, onUndo: () -> Unit, actions: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val b = r.bike
    GearRow(b.name, bikeTypeText(b.type), daftString("bikes.default").takeIf { b.isDefault }, daftString("bikes.retired").takeIf { b.retiredAt != null }) {
        Note(daftString("bikes.totals", mapOf("km" to units.whole(r.km), "h" to r.hours.roundToInt().toString(), "n" to r.rides.toString())))
        val share = r.share
        if (share != null && b.retiredAt == null) {
            val service = serviceText(r, units)
            WearBar(share, r.warning != null, service)
            Note(service, strong = r.warning == "service")
        }
        if (justServiced) {
            FlowRow(verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                Text(daftString("bikes.serviceLogged"), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                GearButton(daftString("bikes.undo"), onUndo)
            }
        }
        actions()
    }
}

@Composable
private fun ShoeRow(r: Gear.ShoeTotal, actions: @Composable () -> Unit) {
    val units = LocalDaftUnits.current
    val s = r.shoe
    GearRow(s.name, s.brand, daftString("shoes.default").takeIf { s.isDefault }, daftString("shoes.retired").takeIf { s.retiredAt != null }) {
        val pct = (r.share * 100).roundToInt().coerceAtMost(100)
        WearBar(r.share, r.warning != null, daftString("shoes.used", mapOf("pct" to pct.toString())))
        Note("${units.ofMeters(r.metres.toDouble()).roundToInt()} / ${units.whole(r.retireMeters / 1000.0)} · ${daftString("shoes.runs", mapOf("n" to r.runs.toString()))}")
        when (r.warning) {
            "retire" -> Note(daftString("shoes.warnRetire"), strong = true)
            "near" -> Note(daftString("shoes.warnNear"), strong = true)
        }
        actions()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GearRow(name: String, kind: String?, default: String?, retired: String?, content: @Composable ColumnScope.() -> Unit) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.ink)
            if (kind != null) Text(kind, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            listOfNotNull(default, retired).forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.ink,
                    modifier = Modifier.clip(RoundedCornerShape(DaftThemeTokens.radii.small)).background(colors.surface2).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        content()
    }
}

@Composable
private fun Note(text: String, strong: Boolean = false) {
    val colors = DaftThemeTokens.colors
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = if (strong) FontWeight.Bold else null,
        color = if (strong) colors.warn else colors.muted,
    )
}

@Composable
private fun WearBar(share: Double, warning: Boolean, label: String) {
    val colors = DaftThemeTokens.colors
    val part = share.toFloat().coerceIn(0f, 1f)
    val shape = RoundedCornerShape(3.dp)
    Box(
        Modifier.fillMaxWidth().height(6.dp).clip(shape).background(colors.surface2)
            .semantics { contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(part, 0f..1f) },
    ) {
        Box(Modifier.fillMaxWidth(part).fillMaxHeight().clip(shape).background(if (warning) colors.warn else colors.accent))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) { content() }
}

@Composable
private fun GearButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(label) }
}

// --- Forms ------------------------------------------------------------------

@Composable
private fun BikeForm(row: Gear.BikeTotal?, today: String, onCancel: () -> Unit, onSave: (BikeFields, isDefault: Boolean, olderRides: Boolean) -> Unit) {
    val b = row?.bike
    val units = LocalDaftUnits.current
    var name by rememberSaveable { mutableStateOf(b?.name.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(b?.type ?: "road") }
    var start by rememberSaveable { mutableStateOf(b?.startDate ?: today) }
    val initial0 = units.ofKm(b?.initialKm ?: 0.0).roundToInt().toString()
    var initial by rememberSaveable { mutableStateOf(initial0) }
    val service0 = b?.serviceKm?.let { units.ofKm(it).roundToInt().toString() }.orEmpty()
    var service by rememberSaveable { mutableStateOf(service0) }
    var default by rememberSaveable { mutableStateOf(true) }
    var older by rememberSaveable { mutableStateOf(false) }
    val types = Gear.BIKE_TYPES.associateWith { bikeTypeText(it) }
    val serviceValue = km(service, units)
    val serviceOk = service.isBlank() || (serviceValue != null && serviceValue >= MIN_SERVICE_KM - 0.05 && serviceValue <= MAX_SERVICE_KM)
    val initialOk = initial.isBlank() || (km(initial, units) ?: -1.0) in 0.0..MAX_INITIAL_KM

    GearForm(
        saveLabel = daftString(if (row == null) "bikes.add" else "bikes.save"),
        cancelLabel = daftString("bikes.cancel"),
        enabled = name.isNotBlank() && serviceOk && initialOk,
        onCancel = onCancel,
        onSave = {
            onSave(
                BikeFields(
                    name = name.trim(),
                    type = type,
                    startDate = start,
                    // Untouched, a distance stays exactly as stored, whatever unit it is shown in.
                    initialKm = if (b != null && initial == initial0) b.initialKm else km(initial, units) ?: 0.0,
                    serviceKm = if (b != null && service == service0) b.serviceKm else serviceValue,
                ),
                default,
                default && older,
            )
        },
    ) {
        NameField(daftString("bikes.name"), name) { name = it }
        Column {
            Text(daftString("bikes.type"), style = MaterialTheme.typography.labelSmall, color = DaftThemeTokens.colors.muted)
            DaftChipSelect(Gear.BIKE_TYPES, type, { type = it }, { types[it].orEmpty() }, daftString("bikes.type"))
        }
        DaftDateField(
            label = daftString("bikes.startDate"),
            shown = dayText(start),
            epochDay = epochDay(start),
            onPick = { start = LocalDate.fromEpochDays(it.toInt()).toString() },
            lastEpochDay = epochDay(today),
        )
        NumberField("${daftString("bikes.initial")} (${units.distance})", initial, !initialOk) { initial = it }
        NumberField(
            "${daftString("bikes.serviceEvery")} (${units.distance}, ${daftString("bikes.optional")})",
            service,
            !serviceOk,
            hint = "${ceil(units.ofKm(MIN_SERVICE_KM)).toInt()} – ${floor(units.ofKm(MAX_SERVICE_KM)).toInt()} ${units.distance}",
        ) { service = it }
        if (row == null) {
            DaftSwitchRow(daftString("bikes.makeDefault"), default, { default = it })
            DaftSwitchRow(daftString("bikes.olderRides"), default && older, { older = it }, enabled = default)
        }
    }
}

@Composable
private fun ShoeForm(row: Gear.ShoeTotal?, onCancel: () -> Unit, onSave: (ShoeFields, isDefault: Boolean, olderRuns: Boolean) -> Unit) {
    val s = row?.shoe
    val units = LocalDaftUnits.current
    var name by rememberSaveable { mutableStateOf(s?.name.orEmpty()) }
    var brand by rememberSaveable { mutableStateOf(s?.brand.orEmpty()) }
    val start0 = units.ofMeters(s?.startMeters ?: 0.0).roundToInt().toString()
    var start by rememberSaveable { mutableStateOf(start0) }
    val retire0 = units.ofMeters(s?.retireMeters ?: Gear.SHOE_RETIRE_METERS).roundToInt().toString()
    var retire by rememberSaveable { mutableStateOf(retire0) }
    var default by rememberSaveable { mutableStateOf(true) }
    var older by rememberSaveable { mutableStateOf(false) }
    val startOk = start.isBlank() || (start.toIntOrNull() ?: -1) in 0..MAX_SHOE_DISTANCE
    val retireOk = (retire.toIntOrNull() ?: 0) in 1..MAX_SHOE_DISTANCE

    GearForm(
        saveLabel = daftString(if (row == null) "shoes.add" else "shoes.save"),
        cancelLabel = daftString("shoes.cancel"),
        enabled = name.isNotBlank() && startOk && retireOk,
        onCancel = onCancel,
        onSave = {
            onSave(
                ShoeFields(
                    name = name.trim(),
                    brand = brand.trim().ifEmpty { null },
                    startMeters = if (s != null && start == start0) s.startMeters else (km(start, units) ?: 0.0) * 1000.0,
                    retireMeters = if (s != null && retire == retire0) s.retireMeters else max(1000.0, (km(retire, units) ?: 700.0) * 1000.0),
                ),
                default,
                default && older,
            )
        },
    ) {
        NameField(daftString("shoes.name"), name) { name = it }
        NameField(daftString("shoes.brand"), brand) { brand = it }
        NumberField("${daftString("shoes.startDistance")} (${units.distance})", start, !startOk) { start = it }
        NumberField("${daftString("shoes.retireAt")} (${units.distance})", retire, !retireOk) { retire = it }
        if (row == null) {
            DaftSwitchRow(daftString("shoes.makeDefault"), default, { default = it })
            DaftSwitchRow(daftString("shoes.olderRuns"), default && older, { older = it }, enabled = default)
        }
    }
}

@Composable
private fun GearForm(
    saveLabel: String,
    cancelLabel: String,
    enabled: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    fields: @Composable ColumnScope.() -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        fields()
        Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Button(
                onClick = onSave,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) { Text(saveLabel) }
            GearButton(cancelLabel, onCancel)
        }
    }
}

@Composable
private fun NameField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, { onChange(it.take(MAX_NAME)) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) })
}

@Composable
private fun NumberField(label: String, value: String, isError: Boolean, hint: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(6)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        isError = isError,
        label = { Text(label) },
        supportingText = if (isError && hint != null) ({ Text(hint) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

// --- The bike for the next ride ---------------------------------------------

/**
 * On Ride, before a ride (`src/views/ride-bike.js`): the bike it counts for, and from 90 % of its service
 * interval how long the service still has. Nothing without a bike in use.
 */
@Composable
fun RideBikePicker(controller: GearController, indoor: Boolean, onOpenEquipment: () -> Unit, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    LaunchedEffect(controller) { controller.load() }
    RideBikeContent(state, indoor, controller::pickNextBike, onOpenEquipment, modifier)
}

@Composable
internal fun RideBikeContent(state: GearUiState, indoor: Boolean, onPick: (String?) -> Unit, onOpenEquipment: () -> Unit, modifier: Modifier = Modifier) {
    val active = state.bikes.filter { it.bike.retiredAt == null }
    if (active.isEmpty()) return
    val colors = DaftThemeTokens.colors
    val slot = if (indoor) "indoor" else "outdoor"
    val auto = active.firstOrNull { it.bike.isDefault && Gear.slotOf(it.bike) == slot }
    val current = if (state.nextBike == null) auto else active.firstOrNull { it.bike.id == state.nextBike }
    val names = active.associate { it.bike.id to it.bike.name }
    val autoText = auto?.let { daftString("bikes.auto", mapOf("name" to it.bike.name)) } ?: daftString("bikes.autoNone")
    val noneText = daftString("bikes.none")
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
        DaftChipSelect(
            options = listOf<String?>(null) + names.keys + NO_BIKE,
            selected = state.nextBike,
            onSelect = onPick,
            labelOf = { if (it == null) autoText else if (it == NO_BIKE) noneText else names[it].orEmpty() },
            contentDescription = daftString("bikes.bike"),
            modifier = Modifier.weight(1f, fill = false).widthIn(max = 260.dp),
        )
        if (current?.warning != null) {
            Box(Modifier.heightIn(min = 48.dp).clickable(onClick = onOpenEquipment), contentAlignment = Alignment.Center) {
                Text(
                    serviceText(current, LocalDaftUnits.current),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (current.warning == "service") colors.warn else colors.ink,
                    modifier = Modifier.clip(RoundedCornerShape(11.dp)).background(colors.surface2).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

// --- Text -------------------------------------------------------------------

@Composable
private fun serviceText(r: Gear.BikeTotal, units: DaftUnits): String =
    if (r.warning == "service") {
        daftString("bikes.serviceDue")
    } else {
        daftString("bikes.serviceIn", mapOf("d" to units.whole(max(0.0, (r.serviceKm ?: 0.0) - r.sinceService))))
    }

@Composable
private fun bikeTypeText(type: String): String = daftString(
    when (type) {
        "gravel" -> "bikes.typeGravel"
        "mtb" -> "bikes.typeMtb"
        "indoor" -> "bikes.typeIndoor"
        else -> "bikes.typeRoad"
    },
)

@Composable
private fun dayText(day: String): String {
    val d = LocalDate.parse(day)
    return "${d.dayOfMonth} ${daftString("kmp.month.${d.monthNumber}")} ${d.year}"
}

private fun epochDay(day: String): Long = LocalDate.parse(day).toEpochDays().toLong()

private fun DaftUnits.whole(km: Double): String = "${ofKm(km).roundToInt()} $distance"

/** A typed distance in km, to 0.1 km. */
private fun km(text: String, units: DaftUnits): Double? = text.trim().toDoubleOrNull()?.let { round(units.toKm(it) * 10.0) / 10.0 }

private const val NEW_BIKE = "bike"
private const val NEW_SHOE = "shoe"
private const val NO_BIKE = "none"
private const val MIN_SERVICE_KM = 50.0
private const val MAX_SERVICE_KM = 20_000.0
private const val MAX_INITIAL_KM = 100_000.0
private const val MAX_SHOE_DISTANCE = 10_000
private const val MAX_NAME = 100
private const val UNDO_MS = 10_000L
