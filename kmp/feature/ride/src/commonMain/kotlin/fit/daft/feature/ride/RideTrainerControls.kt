package fit.daft.feature.ride

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.ControlMode
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftTargetStepper
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** The trainer's mode (ERG, Resistance, Slope), its lock and its target, for the trainer's sensor panel. */
@Composable
fun RideTrainerControls(state: RideUiState, onIntent: (RideIntent) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        TrainerModeRow(state, onIntent)
        TrainerTargetStepper(state, onIntent, Modifier.fillMaxWidth())
    }
}

/** The optional trainer tile: the mode and target with - and +; two rows high it also switches the mode. */
@Composable
internal fun RideTrainerTile(state: RideUiState, onIntent: (RideIntent) -> Unit, tall: Boolean, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Column(
        modifier = modifier
            .background(colors.surface, shape)
            .border(1.dp, colors.line, shape)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = if (tall) Arrangement.SpaceEvenly else Arrangement.SpaceBetween,
    ) {
        Text(
            text = "${daftString("sensor.trainer")} · ${modeLabel(state.controlMode)}".uppercase(),
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tall) TrainerModeRow(state, onIntent)
        TrainerTargetStepper(state, onIntent, Modifier.fillMaxWidth())
    }
}

@Composable
private fun TrainerModeRow(state: RideUiState, onIntent: (RideIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // The trainer's panel and a half-width tile have no room for the full words.
    val short = maxWidth < 320.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val labels = ControlMode.entries.associateWith { modeLabel(it, short) }
        DaftSegmentedControl(
            options = listOf(ControlMode.ERG, ControlMode.RESISTANCE, ControlMode.SIM),
            selected = state.controlMode,
            onSelect = { onIntent(RideIntent.SetControlMode(it)) },
            labelOf = { labels.getValue(it) },
            enabled = !state.trainerModeLocked,
            modifier = Modifier.weight(1f),
        )
        // Mode lock (Capacitor `mode-lock-toggle`): a guard against changing mode by accident.
        IconToggleButton(checked = state.trainerModeLocked, onCheckedChange = { onIntent(RideIntent.SetTrainerModeLock(it)) }) {
            Icon(
                imageVector = if (state.trainerModeLocked) DaftIcons.Lock else DaftIcons.LockOpen,
                contentDescription = daftString(if (state.trainerModeLocked) "kmp.ride.unlockTrainerMode" else "kmp.ride.lockTrainerMode"),
                tint = if (state.trainerModeLocked) colors.accent else colors.muted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
    }
}

@Composable
private fun TrainerTargetStepper(state: RideUiState, onIntent: (RideIntent) -> Unit, modifier: Modifier = Modifier) {
    when (state.controlMode) {
        ControlMode.ERG -> DaftTargetStepper(
            value = state.powerTarget,
            unit = "W",
            stepLabel = "5 W",
            label = daftString("kmp.ride.powerTarget"),
            onStep = { dir -> onIntent(RideIntent.AdjustPowerTarget(5 * dir)) },
            onSet = { onIntent(RideIntent.SetPowerTarget(it.coerceAtLeast(0.0))) },
            modifier = modifier,
        )
        ControlMode.RESISTANCE -> DaftTargetStepper(
            value = state.resistanceTarget,
            unit = "%",
            stepLabel = "5 %",
            label = daftString("ride.resistance"),
            onStep = { dir -> onIntent(RideIntent.SetResistanceTarget(state.resistanceTarget + 5.0 * dir)) },
            onSet = { onIntent(RideIntent.SetResistanceTarget(it)) },
            modifier = modifier,
        )
        ControlMode.SIM -> DaftTargetStepper(
            value = state.slopeTarget,
            unit = "%",
            stepLabel = "0.5 %",
            label = daftString("ride.slope"),
            decimals = 1,
            onStep = { dir -> onIntent(RideIntent.SetSlopeTarget(state.slopeTarget + 0.5 * dir)) },
            onSet = { onIntent(RideIntent.SetSlopeTarget(it)) },
            modifier = modifier,
        )
    }
}

@Composable
private fun modeLabel(mode: ControlMode, short: Boolean = false): String = when (mode) {
    ControlMode.ERG -> "ERG"
    ControlMode.RESISTANCE -> daftString(if (short) "kmp.ride.modeRes" else "kmp.ride.modeResistance")
    ControlMode.SIM -> daftString("kmp.ride.modeSlope")
}
