package fit.daft.feature.devices

import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.spindown.SpinDown
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Full sensor pairing, role assignment, dropout recovery, Power Match,
 * and FTMS spin-down management screen. Zero emojis; flat-shade aesthetic.
 */
@Composable
fun DevicesScreen(
    state: DevicesUiState,
    onIntent: (DevicesIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .verticalScroll(rememberScrollState())
            .padding(spacing.s3)
            // Desktop: forms and buttons stop at the max content width instead of spanning the window.
            .wrapContentWidth(Alignment.Start)
            .widthIn(max = DaftThemeTokens.sizes.formMax),
        verticalArrangement = Arrangement.spacedBy(spacing.s3),
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Icon(
                    imageVector = DaftIcons.Bluetooth,
                    contentDescription = null,
                    tint = if (state.bleAvailable) colors.accent else colors.danger,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = daftString("settings.sensors"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
        }
        DaftSwitchRow(
            label = daftString("kmp.devices.autoReconnect"),
            checked = state.autoReconnectEnabled,
            onCheckedChange = { onIntent(DevicesIntent.SetAutoReconnect(it)) },
        )

        // Dropout recovery banner
        if (state.dropoutRoles.isNotEmpty()) {
            DaftCard(accentStripeColor = colors.danger) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = daftString("kmp.devices.sensorDropout"),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.danger,
                        )
                        Text(
                            text = state.dropoutRoles.map { roleDisplayName(it) }.joinToString(", "),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.ink,
                        )
                    }
                    Button(
                        onClick = { onIntent(DevicesIntent.ReconnectSaved) },
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.dangerFill,
                            contentColor = colors.onDanger,
                        ),
                    ) {
                        Text(daftString("kmp.devices.reconnect"))
                    }
                }
            }
        }

        // Error banner
        val err = state.errorMessage
        if (err != null) {
            DaftCard(accentStripeColor = colors.warn) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(err, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
                    Text(
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        modifier = Modifier.clickable { onIntent(DevicesIntent.DismissError) }.padding(spacing.s1),
                    )
                }
            }
        }

        // Active scan results panel
        if (state.scanning && state.scanRole != null) {
            DaftCard(accentStripeColor = colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = daftString("kmp.devices.scanningFor", mapOf("role" to roleDisplayName(state.scanRole))),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent,
                    )
                    OutlinedButton(
                        onClick = { onIntent(DevicesIntent.StopScan) },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text(daftString("kmp.devices.stop"), color = colors.ink)
                    }
                }
                if (state.discoveredDevices.isEmpty()) {
                    Text(
                        text = daftString("kmp.devices.wakeYourSensorAnd"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.padding(top = spacing.s2),
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(top = spacing.s2),
                        verticalArrangement = Arrangement.spacedBy(spacing.s1),
                    ) {
                        for (ad in state.discoveredDevices) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DaftThemeTokens.radii.small))
                                    .background(colors.surface2)
                                    .border(1.dp, colors.line, RoundedCornerShape(DaftThemeTokens.radii.small))
                                    .clickable {
                                        onIntent(DevicesIntent.ConnectDevice(state.scanRole, ad.id, ad.name))
                                    }
                                    .padding(spacing.s2),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ad.name ?: daftString("kmp.devices.unnamedSensor"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = ad.id,
                                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                        color = colors.muted,
                                    )
                                }
                                Text(
                                    text = "${ad.rssi} dBm",
                                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                    color = colors.muted,
                                )
                            }
                        }
                    }
                }
            }
        }

        // All 8 sensor role cards
        DaftSectionHeader(title = daftString("kmp.devices.sensorRoles"))
        for (role in SensorRole.entries) {
            val rs = state.roles[role] ?: SensorRoleUiState(role = role)
            SensorRoleCard(
                roleState = rs,
                onScan = { onIntent(DevicesIntent.StartScan(role)) },
                onConnectSaved = {
                    rs.savedDeviceId?.let { id ->
                        onIntent(DevicesIntent.ConnectDevice(role, id, rs.savedDeviceName))
                    }
                },
                onDisconnect = { onIntent(DevicesIntent.DisconnectRole(role)) },
                onForget = { onIntent(DevicesIntent.ForgetRole(role)) },
            )
        }

        DataSourcesCard(state, onIntent)

        // Power Match settings card
        DaftSectionHeader(title = daftString("kmp.devices.trainerCalibrationPowerMatch"))
        // The one Power Match switch in the app (Settings links here).
        DaftCard(accentStripeColor = if (state.powerMatchEnabled && state.powerMatchEligible) colors.good else null) {
            DaftSwitchRow(
                label = daftString("kmp.devices.powerMatch"),
                checked = state.powerMatchEnabled,
                onCheckedChange = { onIntent(DevicesIntent.SetPowerMatchEnabled(it)) },
                supportingText = state.powerMatchStatusText.ifBlank { null },
            )
        }

        // FTMS Spin-Down card
        val trainer = state.roles[SensorRole.CONTROLLABLE]
        val reminderEntry = state.spinDown.reminderEntry
        DaftCard(accentStripeColor = if (state.spinDown.reminderDue) colors.warn else null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = daftString("kmp.devices.spinDownCalibration"),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.ink,
                    )
                    val subtitle = buildString {
                        if (state.spinDown.reminderDue) append(daftString("kmp.devices.dueNow") + " · ")
                        val rides = reminderEntry?.rides ?: 0
                        val count = if (rides == 1) daftString("spin.rideOne") else daftString("spin.rides", mapOf("n" to rides))
                        val at = reminderEntry?.at
                        if (at != null) append(daftString("spin.since", mapOf("count" to count, "date" to at)))
                        else append(daftString("spin.notMarked") + if (rides > 0) " · $count" else "")
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.spinDown.reminderDue) colors.warn else colors.muted,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val offLabel = daftString("common.off")
                    val everyTpl = daftString("kmp.devices.everyRides")
                    DaftChipSelect(
                        options = SpinDown.STEPS,
                        selected = (reminderEntry?.every ?: 0).let { e -> SpinDown.STEPS.firstOrNull { it == e } ?: 0 },
                        onSelect = { onIntent(DevicesIntent.SetSpinDownReminder(it)) },
                        labelOf = { if (it > 0) everyTpl.replace("{n}", it.toString()) else offLabel },
                        contentDescription = daftString("kmp.devices.spinDownReminder"),
                    )
                    Button(
                        onClick = { onIntent(DevicesIntent.OpenSpinDown) },
                        enabled = trainer?.supportsSpinDown == true,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentFill,
                            contentColor = colors.onAccentFill,
                        ),
                    ) {
                        Text(daftString("kmp.devices.calibrate"))
                    }
                }
            }
            if (reminderEntry != null) {
                TextButton(onClick = { onIntent(DevicesIntent.MarkSpinDownDone) }) { Text(daftString("dv.spinDone"), color = colors.accent) }
            }
        }
    }

    if (state.showSpinDownDialog) {
        SpinDownDialog(
            state = state.spinDown,
            onStart = { onIntent(DevicesIntent.StartSpinDown) },
            onCancel = { onIntent(DevicesIntent.CancelSpinDown) },
            onDismiss = { onIntent(DevicesIntent.CloseSpinDown) },
        )
    }
}

@Composable
private fun SensorRoleCard(
    roleState: SensorRoleUiState,
    onScan: () -> Unit,
    onConnectSaved: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val accent = when {
        roleState.isDroppedOut -> colors.danger
        roleState.status == ConnectionStatus.CONNECTED -> colors.good
        roleState.status == ConnectionStatus.CONNECTING -> colors.warn
        else -> null
    }

    DaftCard(accentStripeColor = accent) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Icon(
                    imageVector = roleIcon(roleState.role),
                    contentDescription = null,
                    tint = accent ?: colors.muted,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = roleDisplayName(roleState.role),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = roleState.deviceName ?: roleState.savedDeviceName ?: roleState.status.wireName
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                roleState.liveValueText?.let { live ->
                    Text(
                        text = live,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                }
                roleState.batteryPercent?.let { pct ->
                    Text(
                        text = "$pct% BAT",
                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                        color = if (pct < 20) colors.warn else colors.muted,
                    )
                }
            }
        }

        // Connect / Disconnect is the row action; Rescan and Forget (with confirm) sit in the overflow menu.
        val connected = roleState.status == ConnectionStatus.CONNECTED || roleState.status == ConnectionStatus.CONNECTING
        val saved = roleState.savedDeviceId != null
        val name = roleDisplayName(roleState.role)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = spacing.s2),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                connected -> OutlinedButton(
                    onClick = onDisconnect,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text(daftString("sensor.disconnect"), color = colors.ink)
                }
                saved -> Button(
                    onClick = onConnectSaved,
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentFill,
                        contentColor = colors.onAccentFill,
                    ),
                ) {
                    Text(daftString("sensor.connect"))
                }
                else -> OutlinedButton(
                    onClick = onScan,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text(daftString("kmp.devices.scan"), color = colors.ink)
                }
            }
            Spacer(Modifier.weight(1f))
            if (connected || saved) {
                val rescan = daftString("kmp.devices.rescan")
                val forget = daftString("kmp.devices.forget")
                val items = buildList {
                    add(DaftMenuItem(label = rescan, onClick = onScan))
                    if (saved) {
                        add(
                            DaftMenuItem(
                                label = forget,
                                destructive = true,
                                confirm = DaftConfirm(
                                    title = daftString("kmp.devices.forgetTitle", mapOf("name" to (roleState.savedDeviceName ?: name))),
                                    message = daftString("kmp.devices.forgetMessage"),
                                    confirmLabel = forget,
                                    dismissLabel = daftString("common.cancel"),
                                ),
                                onClick = onForget,
                            ),
                        )
                    }
                }
                DaftOverflowMenu(items = items, contentDescription = daftString("kmp.devices.more", mapOf("role" to name)))
            }
        }
    }
}
