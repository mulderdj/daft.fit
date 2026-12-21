package fit.daft.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** Tone keys 1..5 (Cheerleader .. Roast), matching `VoiceCoachPhrases.TONE_KEYS`. */
internal val VOICE_TONES: List<Int> = (1..5).toList()

/** Chattiness keys 0..3 (Off, Intervals, Plus recap, Plus during). */
internal val VOICE_CHATTINESS: List<Int> = (0..3).toList()

/**
 * Voice Coach settings, matching the Capacitor app's Settings > Ride voice block:
 * chattiness (4-way segmented), tone (dropdown of the 5 named tones + Preview),
 * engine (Device / Gemini), voice (dropdown + preview icon) and auto-pause (dropdown).
 * Every change goes out as one [RideBehaviourState] through [onChange].
 */
@Composable
fun VoiceCoachSettings(
    behaviour: RideBehaviourState,
    voices: List<CoachVoiceOption>,
    onChange: (RideBehaviourState) -> Unit,
    onPreview: (text: String, voiceId: String, tone: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val locale = LocalDaftLocale.current
    val phrases = LocalizedPhraseProvider(locale)
    val tone = behaviour.voiceCoachTone.coerceIn(1, 5)
    val previewText = phrases.variants(tone, CoachMoment.MOTIVATION).firstOrNull() ?: phrases.toneLabel(tone)
    val preview = { onPreview(previewText, behaviour.voiceId, tone) }
    val voiceOptions = listOf(CoachVoiceOption("", daftString("kmp.voice.defaultVoice"))) + voices
    val toneLabelOf: (Int) -> String = { phrases.toneLabel(it) }
    val chatLabelOf: (Int) -> String = { phrases.chattinessLabel(it) }
    val deviceEngine = daftString("kmp.voice.engineDevice")
    val autoPauseLabels = mapOf(
        "off" to daftString("common.off"),
        "auto" to daftString("settings.autoPauseBy.auto"),
        "power" to daftString("settings.autoPauseBy.power"),
        "cadence" to daftString("settings.autoPauseBy.cadence"),
        "speed" to daftString("settings.autoPauseBy.speed"),
    )

    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.voiceCoach"))

            SettingLabel(daftString("kmp.voice.chattiness"))
            DaftSegmentedControl(
                options = VOICE_CHATTINESS,
                selected = behaviour.voiceCoachChattiness.coerceIn(0, 3),
                onSelect = { onChange(behaviour.copy(voiceCoachChattiness = it)) },
                labelOf = chatLabelOf,
                modifier = Modifier.fillMaxWidth(),
            )

            SettingRow(daftString("settings.coachTone")) {
                DaftChipSelect(
                    options = VOICE_TONES,
                    selected = tone,
                    onSelect = { onChange(behaviour.copy(voiceCoachTone = it)) },
                    labelOf = toneLabelOf,
                    contentDescription = daftString("settings.coachTone"),
                )
                OutlinedButton(onClick = preview) {
                    Text(daftString("settings.coachPreview"), color = colors.ink)
                }
            }

            SettingLabel(daftString("settings.coachEngine"))
            DaftSegmentedControl(
                options = SettingsController.VOICE_ENGINES,
                selected = behaviour.voiceEngine,
                onSelect = { onChange(behaviour.copy(voiceEngine = it)) },
                labelOf = { if (it == "gemini") "Gemini" else deviceEngine },
                modifier = Modifier.fillMaxWidth(),
            )
            if (behaviour.voiceEngine == "gemini") {
                Text(daftString("kmp.voice.geminiUnavailable"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }

            SettingRow(daftString("settings.coachVoice")) {
                DaftChipSelect(
                    options = voiceOptions,
                    selected = voiceOptions.firstOrNull { it.id == behaviour.voiceId } ?: voiceOptions.first(),
                    onSelect = { onChange(behaviour.copy(voiceId = it.id)) },
                    labelOf = { it.name },
                    contentDescription = daftString("settings.coachVoice"),
                    modifier = Modifier.widthIn(max = 200.dp),
                )
                IconButton(onClick = preview) {
                    Icon(DaftIcons.PlayArrow, contentDescription = daftString("kmp.voice.previewVoice"), tint = colors.ink, modifier = Modifier.size(20.dp))
                }
            }

            SettingRow(daftString("settings.autoPause")) {
                DaftChipSelect(
                    options = SettingsController.AUTO_PAUSE_MODES,
                    selected = behaviour.autoPauseMode.takeIf { it in SettingsController.AUTO_PAUSE_MODES } ?: "auto",
                    onSelect = { onChange(behaviour.copy(autoPauseMode = it)) },
                    labelOf = { autoPauseLabels.getValue(it) },
                    contentDescription = daftString("settings.autoPause"),
                )
            }
            if (behaviour.autoPauseMode != "off") {
                Text(
                    daftString("settings.autoPauseHint.${behaviour.autoPauseMode}"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            }
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = DaftThemeTokens.colors.ink)
}

/** A 48dp row: label on the left, controls on the right. */
@Composable
internal fun SettingRow(label: String, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = DaftThemeTokens.colors.ink, modifier = Modifier.weight(1f))
        content()
    }
}
