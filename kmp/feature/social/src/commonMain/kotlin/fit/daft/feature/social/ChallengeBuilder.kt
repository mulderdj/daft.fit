package fit.daft.feature.social

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.SportsChoice
import fit.daft.protocol.ChallengeEmblem
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.sync.social.ChallengesManager
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSlimSwitch
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A goal of the one-ride builder with the numbers its slider runs over. */
internal enum class Goal(val key: String, val min: Int, val max: Int, val step: Int) {
    DISTANCE("minDistanceM", 10_000, 300_000, 5_000),
    CLIMB("minClimbM", 0, 5_000, 100),
    DURATION("minDurationS", 1_200, 14_400, 300),
    COMPLIANCE("minCompliancePct", 60, 100, 1),
    DRIFT("maxDriftTenths", 20, 100, 5),
    SESSIONS("minSessions", 2, 30, 1),
    WINDOW("windowDays", 7, 84, 7),
}

private val TEMPLATES: Map<String, Map<Goal, Int>> = mapOf(
    "distance" to mapOf(Goal.DISTANCE to 60_000, Goal.CLIMB to 800),
    "pacing" to mapOf(Goal.DURATION to 5400, Goal.COMPLIANCE to 85, Goal.DRIFT to 50),
    "block" to mapOf(Goal.SESSIONS to 4, Goal.WINDOW to 28, Goal.DURATION to 3600),
)

internal data class BuilderDraft(
    val goals: Map<Goal, Int>,
    val id: String = ChallengesManager.newId(),
    val title: String = "",
    val description: String = "",
    val tier: String = "bronze",
    val sport: String = "cycling",
    val emblem: ChallengeEmblem = StudioState.PLAIN,
) {
    // a run's compliance isn't graded, so it isn't asked either
    val shown: Map<Goal, Int> get() = if (sport == "running") goals - Goal.COMPLIANCE else goals

    val rules: ChallengeRules
        get() {
            val g = shown
            return ChallengeRules(
                id = id, title = title.trim(), description = description.trim().ifEmpty { null }, tier = tier, sport = sport, emblem = emblem,
                minDistanceM = g[Goal.DISTANCE], minClimbM = g[Goal.CLIMB]?.takeIf { it > 0 }, minDurationS = g[Goal.DURATION],
                minCompliancePct = g[Goal.COMPLIANCE], maxDriftTenths = g[Goal.DRIFT], minSessions = g[Goal.SESSIONS], windowDays = g[Goal.WINDOW],
            )
        }

    val problem: StudioProblem?
        get() = when {
            title.isBlank() -> StudioProblem("ch.build.needName")
            StudioState.tooLong(title.trim()) -> StudioProblem("ch.build.nameTooLong", mapOf("n" to Challenges.TITLE_MAX_CHARS))
            description.trim().encodeToByteArray().size > Challenges.DESCRIPTION_MAX_BYTES -> StudioProblem("ch.build.descTooLong")
            runCatching { Challenges.checkRules(rules) }.isFailure -> StudioProblem("ch.build.checkGoals")
            else -> null
        }
}

@Composable
private fun goalText(g: Goal, v: Int): String = when (g) {
    Goal.DISTANCE -> daftString("ch.unit.km", mapOf("n" to (v / 1000)))
    Goal.CLIMB -> if (v == 0) daftString("ch.none") else daftString("ch.unit.m", mapOf("n" to v))
    Goal.DURATION -> daftString("ch.unit.min", mapOf("n" to v / 60))
    Goal.COMPLIANCE -> daftString("ch.unit.pct", mapOf("n" to v))
    Goal.DRIFT -> daftString("ch.unit.pct", mapOf("n" to decimals(v / 10.0, 1)))
    Goal.WINDOW -> daftString("ch.unit.days", mapOf("n" to v))
    Goal.SESSIONS -> "$v"
}

/** The sports a challenge can be for, those the rider does. */
internal fun SportsChoice.offered(): List<String> = listOfNotNull("cycling".takeIf { cycling }, "running".takeIf { running })

/** The one-ride builder: a template, its goals and patch, then the invite to share. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChallengeBuilder(controller: ChallengesController, actions: ChallengeActions, onClose: () -> Unit) {
    val sports = LocalSportsChoice.current.offered()
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<BuilderDraft?>(null) }
    var made by remember { mutableStateOf<Made?>(null) }
    var busy by remember { mutableStateOf(false) }
    val step = if (made != null) 3 else if (draft != null) 2 else 1
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DaftSectionHeader(daftString("ch.build.title"))
            Steps(listOf("ch.build.step1", "ch.build.step2", "ch.build.step3"), step)
            val d = draft
            val done = made
            when {
                done != null -> MadeResult(controller, actions, done, onClose)
                d == null -> {
                    TEMPLATES.forEach { (k, goals) ->
                        Choice(daftString("ch.tpl.$k"), daftString("ch.tpl.${k}Note")) { draft = BuilderDraft(goals, sport = sports.first()) }
                    }
                    QuietAction(daftString("ch.build.cancel"), onClick = onClose)
                }
                else -> {
                    PatchPreview(d.tier, d.emblem, d.title, challengeTexts().goals(d.rules))
                    PatchFields(
                        d.title, { draft = d.copy(title = it) }, d.description, { draft = d.copy(description = it) }, d.tier, d.emblem, { draft = d.copy(emblem = it) },
                    ) {
                        if (sports.size > 1) {
                            Text(daftString("ch.build.sport"), style = MaterialTheme.typography.labelMedium, color = DaftThemeTokens.colors.muted)
                            NamedSwitch(sports, d.sport, { daftString("ch.sport.$it") }, daftString("ch.build.sport")) { draft = d.copy(sport = it) }
                        }
                        Text(daftString("ch.build.rim"), style = MaterialTheme.typography.labelMedium, color = DaftThemeTokens.colors.muted)
                        NamedSwitch(MEDALS, d.tier, { daftString("ch.tier.$it") }, daftString("ch.build.rim")) { draft = d.copy(tier = it) }
                    }
                    d.shown.forEach { (g, v) ->
                        LabelledSlider(daftString("ch.slider.${g.key}"), goalText(g, v), v.toFloat(), g.min.toFloat()..g.max.toFloat(), (g.max - g.min) / g.step - 1) { x ->
                            draft = d.copy(goals = d.goals + (g to (g.min + ((x - g.min) / g.step).roundToInt() * g.step)))
                        }
                    }
                    d.problem?.let { Note(daftString(it.key, it.params)) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuietAction(daftString("ch.build.back")) { draft = null }
                        PrimaryAction(daftString("ch.build.publish"), enabled = d.problem == null && !busy) {
                            busy = true
                            scope.launch {
                                controller.create(d.rules).onSuccess { made = it }.onFailure { controller.ui.tell(it.message ?: it.toString()) }
                                busy = false
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A slim switch whose names are texts of the app. */
@Composable
internal fun <T> NamedSwitch(options: List<T>, selected: T, nameOf: @Composable (T) -> String, label: String, onSelect: (T) -> Unit) {
    val names = options.associateWith { nameOf(it) }
    DaftSlimSwitch(options, selected, onSelect, { names[it].orEmpty() }, label)
}

// --- shared with the Studio ---------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Steps(keys: List<String>, current: Int) {
    val colors = DaftThemeTokens.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        keys.forEachIndexed { i, k ->
            Text(
                "${i + 1}. ${daftString(k)}", style = MaterialTheme.typography.labelLarge,
                color = if (i + 1 == current) colors.accent else colors.muted, fontWeight = if (i + 1 == current) FontWeight.Bold else null,
            )
        }
    }
}

/** A choice with a line about it. */
@Composable
internal fun Choice(title: String, note: String, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth().daftFocusRing(), color = colors.surface2,
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium), border = BorderStroke(1.dp, colors.borderControl),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = colors.ink, fontWeight = FontWeight.SemiBold)
            Note(note)
        }
    }
}

@Composable
internal fun PatchPreview(tier: String, emblem: ChallengeEmblem, title: String, goals: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EmblemBadge(tier, emblem, 96.dp)
        Text(title.trim().ifEmpty { daftString("ch.build.untitled") }, color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.Bold)
        Note(goals)
    }
}

/** Name, description, [between], then the emblem's shape and colour. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.PatchFields(
    title: String,
    onTitle: (String) -> Unit,
    description: String,
    onDescription: (String) -> Unit,
    tier: String,
    emblem: ChallengeEmblem,
    onEmblem: (ChallengeEmblem) -> Unit,
    between: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    Field(title, onTitle, daftString("ch.build.name"))
    Field(description, onDescription, daftString("ch.build.description"), singleLine = false)
    between()
    Text(daftString("ch.build.emblem"), style = MaterialTheme.typography.labelMedium, color = colors.muted)
    FlowRow {
        Challenges.EMBLEMS.forEach { sh ->
            Pick(sh == emblem.shape, daftString("ch.shape.$sh"), { onEmblem(emblem.copy(shape = sh)) }) { EmblemBadge(tier, emblem.copy(shape = sh), 36.dp) }
        }
    }
    Text(daftString("ch.build.color"), style = MaterialTheme.typography.labelMedium, color = colors.muted)
    FlowRow {
        EMBLEM_COLORS.forEachIndexed { i, c ->
            Pick(c == emblem.color, daftString("ch.build.colorN", mapOf("n" to i + 1)), { onEmblem(emblem.copy(color = c)) }) {
                Canvas(Modifier.size(28.dp)) {
                    drawCircle(hexColor(c))
                    drawCircle(colors.borderControl, style = Stroke(1.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun Pick(selected: Boolean, label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    Box(
        Modifier.size(48.dp).daftFocusRing().selectable(selected, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Canvas(Modifier.size(46.dp)) { drawCircle(colors.accent, style = Stroke(2.dp.toPx())) }
        content()
    }
}

@Composable
internal fun LabelledSlider(
    label: String,
    value: String,
    at: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onDone: () -> Unit = {},
    onChange: (Float) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = colors.ink, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = at.coerceIn(range), onValueChange = onChange, onValueChangeFinished = onDone, valueRange = range, steps = maxOf(0, steps),
            modifier = Modifier.semantics { contentDescription = label },
            colors = SliderDefaults.colors(
                thumbColor = colors.accent, activeTrackColor = colors.accent, inactiveTrackColor = colors.line,
                activeTickColor = colors.accent.copy(alpha = 0f), inactiveTickColor = colors.line.copy(alpha = 0f),
            ),
        )
    }
}

/** What publishing did, with the invite to share. */
@Composable
internal fun MadeResult(controller: ChallengesController, actions: ChallengeActions, made: Made, onClose: () -> Unit, askedKey: String = "ch.build.askedPhone", studio: Boolean = false) {
    val status = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (made) {
        Made.AskedPhone -> Note(daftString(askedKey), status)
        is Made.Edited -> Note(daftString("ch.edit.saved", mapOf("n" to made.circlePosts)), status)
        is Made.Published -> {
            val link = remember(made) { Challenges.inviteLink(made.challenge.event) }
            Note(daftString("ch.build.published"), status)
            if (studio) Note(daftString(if (link.startsWith(Challenges.CHALLENGE_POINTER_LINK)) "ch.studio.qrPointer" else "ch.studio.qrOffline"))
            InviteQr(link, made.challenge.rules.title, controller.ui, actions)
        }
    }
    PrimaryAction(daftString("ch.build.done"), onClick = onClose)
}
