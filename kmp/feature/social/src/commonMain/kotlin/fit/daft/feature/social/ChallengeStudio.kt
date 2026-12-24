package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import fit.daft.ui.designsystem.DaftFold
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.SportsChoice
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.Challenges
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.DryRun
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDateField
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.maps.RouteMapPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlin.math.roundToInt

private val KINDS = listOf("totals", "segment", "best_effort", "workout", "quest")
private val NUMBER = KeyboardOptions(keyboardType = KeyboardType.Decimal)
private const val OUT_ARGB = 0xFFE5484D

/** The rider's rides along the segment, tried on its worm. */
private class Tries(val rides: List<SegmentRide>?, val shown: Int? = null)

/**
 * The Challenge Studio: a type, its rules and medals, a test on the rider's own rides with the
 * patch, then publishing. Ported from `views/challenge-studio.js`.
 *
 * @param edit the rider's own challenge to change, by its coordinate
 * @param circle where it is made: that circle is chosen to post to
 */
@Composable
internal fun ChallengeStudio(controller: ChallengesController, actions: ChallengeActions, edit: String?, onClassic: () -> Unit, onClose: () -> Unit, circle: String? = null, from: StudioState? = null) {
    val sports = LocalSportsChoice.current.offered()
    var state by remember(edit, from) { mutableStateOf<StudioState?>(if (edit == null) from ?: StudioState.new(controller.today(), sports.first()) else null) }
    var missing by remember(edit) { mutableStateOf(false) }
    if (edit != null) {
        LaunchedEffect(edit) {
            val c = controller.challenges.definition(edit)
            val file = c?.blob?.let { controller.challenges.getAsset(it.sha256) }
            val read = c?.takeIf { it.blob == null || file != null }?.let { runCatching { StudioState.of(it, file, controller.today()) }.getOrNull() }
            if (read == null) missing = true else state = read
        }
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DaftSectionHeader(daftString(if (edit != null) "ch.edit.title" else "ch.studio.title"))
            if (missing) {
                Note(daftString("ch.edit.missing"))
                QuietAction(daftString("ch.build.cancel"), onClick = onClose)
            }
            val s = state ?: return@Column
            Steps(listOf("ch.studio.step1", "ch.studio.step2", "ch.studio.step3", "ch.studio.step4"), s.step)
            // a file or a ride read meanwhile must not undo what the rider typed
            val change: ((StudioState) -> StudioState) -> Unit = { f -> state = state?.let(f) }
            when (s.step) {
                1 -> {
                    KINDS.forEach { k -> Choice(daftString("ch.studio.block.$k"), daftString("ch.studio.block.${k}Note")) { change { it.pick(k) } } }
                    Choice(daftString("ch.studio.block.classic"), daftString("ch.studio.block.classicNote"), onClassic)
                    QuietAction(daftString("ch.build.cancel"), onClick = onClose)
                }
                2 -> RulesStep(controller, actions, s, change)
                3 -> TestStep(controller, actions, s, change)
                else -> PublishStep(controller, actions, s, change, circle, onClose)
            }
        }
    }
}

@Composable
private fun Label(key: String) = Text(daftString(key), style = MaterialTheme.typography.labelMedium, color = DaftThemeTokens.colors.muted)

@Composable
private fun Select(label: String, options: List<String>, selected: String, labelOf: @Composable (String) -> String, onSelect: (String) -> Unit) {
    val names = options.associateWith { labelOf(it) }
    Column {
        Label(label)
        DaftChipSelect(options, selected, onSelect, { names[it].orEmpty() }, daftString(label))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NextButtons(back: Int, problem: StudioProblem?, change: ((StudioState) -> StudioState) -> Unit) {
    problem?.let { Note(daftString(it.key, it.params), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietAction(daftString("ch.build.back")) { change { it.copy(step = back) } }
        PrimaryAction(daftString("ch.studio.next"), enabled = problem == null) { change { it.copy(step = back + 2) } }
    }
}

// --- rules and medals ----------------------------------------------------------------------------

@Composable
private fun RulesStep(controller: ChallengesController, actions: ChallengeActions, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    val quest = s.kind == "quest"
    val choice = LocalSportsChoice.current
    val sports = (choice.offered() + listOfNotNull("multisport".takeIf { choice == SportsChoice.BOTH }, s.sport)).distinct()
    if (sports.size > 1) Select("ch.build.sport", sports, s.sport, { daftString("ch.sport.$it") }) { v -> change { it.ofSport(v) } }
    if (!quest) Select("ch.studio.env", listOf("any", "outdoor", "indoor"), s.env, { daftString("ch.studio.env.$it") }) { v -> change { it.copy(env = v) } }
    when (s.kind) {
        "segment" -> SegmentFields(controller, actions, s, change)
        "best_effort" -> {
            Select("ch.studio.metric", s.efforts, s.effortMetric, { daftString("ch.studio.effort.$it") }) { v -> change { it.ofEffort(v) } }
            Field(
                s.effortWindow, { v -> change { it.copy(effortWindow = v) } },
                daftString(if (s.effortMetric == "run_distance_s") "ch.studio.effortKm" else "ch.studio.effortMin"), keyboard = NUMBER,
            )
        }
        "workout" -> WorkoutFields(controller, actions, s, change)
        "quest" -> QuestFields(controller, s, change)
        else -> {
            Select("ch.studio.metric", Challenges.TOTAL_METRICS, s.metric, { daftString("ch.studio.metric.$it") }) { v -> change { it.copy(metric = v) } }
            Field(s.minSessionMin, { v -> change { it.copy(minSessionMin = v) } }, daftString("ch.studio.minSessionMin"), keyboard = NUMBER)
        }
    }
    if (!quest) {
        Label("ch.studio.medalsTitle")
        Note(daftString(if (s.timed) "ch.studio.medalsHintLower" else if (s.kind == "workout") "ch.studio.medalsHintWorkout" else "ch.studio.medalsHintHigher"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MEDALS.forEach { m ->
                Field(
                    s.medals[m].orEmpty(), { v -> change { it.copy(medals = it.medals + (m to v)) } }, daftString("ch.tier.$m"), Modifier.weight(1f),
                    // a colon is not on a number pad
                    placeholder = if (s.timed) "12:30" else null, keyboard = if (s.timed) KeyboardOptions.Default else NUMBER,
                )
            }
        }
        WindowFields(controller, s, change)
        DaftFold(daftString("ch.studio.limitsTitle")) {
            Field(s.minDurationMin, { v -> change { it.copy(minDurationMin = v) } }, daftString("ch.studio.limitDuration"), keyboard = NUMBER)
            Field(s.maxAvgHrBpm, { v -> change { it.copy(maxAvgHrBpm = v) } }, daftString("ch.studio.limitHrBpm"), keyboard = NUMBER)
            Field(s.maxAvgHrPctLthr, { v -> change { it.copy(maxAvgHrPctLthr = v) } }, daftString("ch.studio.limitHrPct"), keyboard = NUMBER)
            Field(s.maxDriftPct, { v -> change { it.copy(maxDriftPct = v) } }, daftString("ch.studio.limitDrift"), keyboard = NUMBER)
            if (s.sport != "running") Field(s.minWbalPct, { v -> change { it.copy(minWbalPct = v) } }, daftString("ch.studio.limitWbal"), keyboard = NUMBER)
        }
    }
    if (s.paceGoal) Note(daftString("ch.studio.paceNote"))
    NextButtons(1, remember(s) { s.build().problem }, change)
}

@Composable
private fun WindowFields(controller: ChallengesController, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    Select("ch.studio.window", listOf("none", "dates", "rolling"), s.windowMode, { daftString("ch.studio.window.$it") }) { v -> change { it.copy(windowMode = v) } }
    when (s.windowMode) {
        "dates" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun shown(day: String) = controller.ui.dates.startOf(day)?.let(controller.ui.dates::date) ?: day
            fun epoch(day: String) = LocalDate.parse(day).toEpochDays()
            fun iso(day: Long) = LocalDate.fromEpochDays(day).toString()
            DaftDateField(daftString("ch.studio.windowFrom"), shown(s.windowFrom), epoch(s.windowFrom), { d -> change { it.copy(windowFrom = iso(d)) } }, Modifier.weight(1f))
            DaftDateField(daftString("ch.studio.windowTo"), shown(s.windowTo), epoch(s.windowTo), { d -> change { it.copy(windowTo = iso(d)) } }, Modifier.weight(1f))
        }
        "rolling" -> Field(s.windowDays, { v -> change { it.copy(windowDays = v) } }, daftString("ch.studio.windowDays"), keyboard = NUMBER)
    }
    if (s.windowMode != "none") DaftSwitchRow(daftString("ch.studio.countEarlier"), s.countEarlier, { v -> change { it.copy(countEarlier = v) } })
}

/** Lets the rider pick a file and reads it into the draft. */
private fun CoroutineScope.readFile(
    controller: ChallengesController,
    actions: ChallengeActions,
    change: ((StudioState) -> StudioState) -> Unit,
    read: (StudioState, String, ByteArray) -> StudioState,
) = launch {
    val (name, bytes) = actions.pickFile() ?: return@launch
    change { s ->
        try {
            read(s, name, bytes)
        } catch (e: StudioFileException) {
            controller.ui.say(e.problem.key)
            s
        }
    }
}

@Composable
private fun SegmentFields(controller: ChallengesController, actions: ChallengeActions, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    val scope = rememberCoroutineScope()
    var tries by remember { mutableStateOf<Tries?>(null) }
    SecondaryAction(daftString("ch.studio.segmentFile")) {
        tries = null
        scope.readFile(controller, actions, change, ::segmentFromFile)
    }
    val rides by produceState(emptyList<CropCandidate>()) { value = runCatching { controller.cropCandidates() }.getOrDefault(emptyList()) }
    if (rides.isNotEmpty()) {
        val none = CropCandidate("", daftString("ch.studio.cropPick"), "", 0.0)
        Column {
            Label("ch.studio.cropFrom")
            DaftChipSelect(
                listOf(none) + rides, rides.firstOrNull { it.id == s.crop?.id } ?: none,
                { r ->
                    tries = null
                    if (r.id.isEmpty()) {
                        change { it.withCrop(null) }
                    } else {
                        scope.launch {
                            val track = runCatching { controller.trackOf(r.id) }.getOrDefault(emptyList())
                            // a first stretch to move from: the first 2 km, or all of a shorter one
                            change { it.ofActivity(r.sport).withCrop(StudioCrop(r.id, r.name, track, 0.0, minOf(track.lastOrNull()?.d ?: 0.0, 2000.0))) }
                        }
                    }
                },
                { if (it.id.isEmpty()) it.name else listOf(it.day, it.name, "${decimals(it.km, 1)} km").filter { p -> p.isNotBlank() }.joinToString(" · ") },
                daftString("ch.studio.cropFrom"),
            )
        }
    }
    s.crop?.let { c ->
        if (c.total < CROP_MIN_M) {
            Note(daftString("ch.studio.cropNoGps"))
        } else {
            val range = 0f..c.total.toFloat()
            @Composable
            fun at(m: Double) = daftString("ch.studio.cropAt", mapOf("km" to decimals(m / 1000, 2, fixed = true)))
            LabelledSlider(daftString("ch.studio.cropStart"), at(c.from), c.from.toFloat(), range) { v ->
                tries = null
                change { it.cropTo(from = v.toDouble()) }
            }
            LabelledSlider(daftString("ch.studio.cropFinish"), at(c.to), c.to.toFloat(), range) { v ->
                tries = null
                change { it.cropTo(to = v.toDouble()) }
            }
        }
    }
    val seg = s.segment ?: return
    val shown = tries?.let { t -> t.shown?.let { t.rides?.getOrNull(it) } }
    val ink = DaftThemeTokens.colors.accent.toArgb().toLong() and 0xFFFFFFFF
    val ridden = remember(shown, s.line, s.wormM) {
        shown?.let {
            val part = stretchNear(it.samples, s.line)
            val out = outOfWorm(part, s.line, s.wormM.toDouble())
            part.mapIndexed { i, p -> RouteMapPoint(p.lat!!, p.lon!!, if (out[i]) OUT_ARGB else ink) }
        }.orEmpty()
    }
    SegmentMap(s.line, s.wormM, actions.preferNativeMap, ridden)
    seg.elevation?.let { SegmentProfile(s.line, it, seg.lengthM) }
    val cut = s.crop?.cut
    fun km(m: Int) = decimals(m / 1000.0, 2, fixed = true)
    Note(
        if (cut != null) {
            daftString("ch.studio.cropInfo", mapOf("km" to km(cut.lengthM), "climb" to cut.climbM, "time" to (cut.elapsedS?.let { formatElapsedS(it.toDouble()) } ?: "–")))
        } else {
            daftString("ch.studio.segmentSummary", mapOf("km" to km(seg.lengthM), "start" to seg.startBearingDeg, "finish" to seg.finishBearingDeg))
        },
    )
    LabelledSlider(
        daftString("ch.studio.worm"), daftString("ch.studio.wormM", mapOf("n" to s.wormM)), s.wormM.toFloat(), WORM_MIN_M.toFloat()..WORM_MAX_M.toFloat(),
    ) { v -> change { it.copy(wormM = v.roundToInt()) } }
    Note(daftString("ch.studio.wormNote"))
    val t = tries
    when {
        t == null -> QuietAction(daftString("ch.studio.triesBtn")) {
            tries = Tries(null)
            scope.launch { tries = runCatching { controller.segmentRides(s.line) }.getOrDefault(emptyList()).let { Tries(it, if (it.isEmpty()) null else 0) } }
        }
        t.rides == null -> Note(daftString("ch.studio.triesLoading"))
        t.rides.isEmpty() -> Note(daftString("ch.studio.triesNone"))
        else -> TryList(s, t, t.rides) { i -> tries = Tries(t.rides, if (t.shown == i) null else i) }
    }
}

@Composable
private fun TryList(s: StudioState, t: Tries, rides: List<SegmentRide>, onShow: (Int) -> Unit) {
    val colors = DaftThemeTokens.colors
    val results = remember(rides, s.segment, s.wormM) { rides.map { s.match(it.samples) } }
    Note(daftString("ch.studio.triesSum", mapOf("n" to results.count { it?.matched == true }, "of" to rides.size)), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    rides.forEachIndexed { i, r ->
        val m = results[i] ?: return@forEachIndexed
        val best = m.best
        val left = m.leftAtM
        val said = when {
            m.matched && best != null -> daftString("ch.studio.tryPass", mapOf("time" to formatElapsedS(best.elapsedS), "pct" to best.coveragePct))
            m.reason == "missed-start" -> daftString("ch.studio.tryNoStart")
            m.reason == "off-course" && left != null ->
                daftString("ch.studio.tryLeft", mapOf("km" to decimals(left / 1000.0, 2, fixed = true), "pct" to (m.coveragePct ?: 0)))
            else -> daftString("ch.studio.tryNoFinish")
        }
        val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).daftFocusRing()
                .clip(shape).background(colors.surface2)
                .then(if (t.shown == i) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                .toggleable(t.shown == i, role = Role.Button) { onShow(i) }.padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(listOf(r.day, r.name).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            Text(said, style = MaterialTheme.typography.bodySmall, color = if (m.matched) colors.good else colors.danger, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun WorkoutFields(controller: ChallengesController, actions: ChallengeActions, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    val scope = rememberCoroutineScope()
    SecondaryAction(daftString("ch.studio.workoutFile")) { scope.readFile(controller, actions, change, ::workoutFromFile) }
    s.workout?.let { w ->
        StepsProfile(w.steps, w.name.ifBlank { daftString("ch.studio.block.workout") })
        val summary = daftString("ch.studio.workoutSummary", mapOf("n" to w.steps.size, "min" to (w.steps.sumOf { it.d } / 60.0).roundToInt()))
        Note("$summary · ${daftString(if (w.pace) "ch.studio.workoutPace" else if (w.scale == "personal") "ch.studio.workoutPersonal" else "ch.studio.workoutWatts")}")
    }
    Field(s.minCompletedPct, { v -> change { it.copy(minCompletedPct = v) } }, daftString("ch.studio.minCompleted"), keyboard = NUMBER)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestFields(controller: ChallengesController, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    val all = controller.reading { challenges.definitions().filter { it.spec?.block !is BlockSpec.Quest } }
    fun titleOf(coordinate: String) = all.firstOrNull { it.coordinate == coordinate }?.rules?.title
    Select("ch.studio.questMode", listOf("all", "ordered", "any"), s.questMode, { daftString("ch.studio.questMode.$it") }) { v -> change { it.copy(questMode = v) } }
    if (s.questMode == "any") Field(s.questMinParts, { v -> change { it.copy(questMinParts = v) } }, daftString("ch.studio.questMinParts"), keyboard = NUMBER)
    if (s.questMode == "all") DaftSwitchRow(daftString("ch.studio.questSameRide"), s.questSameRide, { v -> change { it.copy(questSameRide = v) } })
    Label("ch.studio.questParts")
    s.questParts.forEachIndexed { i, p ->
        fun move(to: Int) = change { it.copy(questParts = it.questParts.toMutableList().apply { add(to, removeAt(i)) }) }
        Text("${i + 1}. ${titleOf(p) ?: daftString("ch.unknownChallenge")}", color = DaftThemeTokens.colors.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            QuietAction(daftString("ch.studio.questUp"), enabled = i > 0) { move(i - 1) }
            QuietAction(daftString("ch.studio.questDown"), enabled = i < s.questParts.lastIndex) { move(i + 1) }
            QuietAction(daftString("ch.studio.questRemove")) { change { it.copy(questParts = it.questParts - p) } }
        }
    }
    val rest = all.map { it.coordinate }.filter { it !in s.questParts }
    if (rest.isNotEmpty() && s.questParts.size < QUEST_PARTS_MAX) {
        Select("ch.studio.questAdd", listOf("") + rest, "", { if (it.isEmpty()) daftString("ch.studio.questPick") else titleOf(it).orEmpty() }) { v ->
            if (v.isNotEmpty()) change { it.copy(questParts = it.questParts + v) }
        }
    } else if (all.isEmpty()) {
        Note(daftString("ch.studio.questNone"))
    }
    Select(
        "ch.studio.questRule", listOf("") + MEDALS, s.questFixed.orEmpty(),
        { if (it.isEmpty()) daftString("ch.studio.questRule.lowest") else daftString("ch.studio.questRule.fixed", mapOf("medal" to daftString("ch.tier.$it"))) },
    ) { v -> change { it.copy(questFixed = v.ifEmpty { null }) } }
}

// --- test and patch ------------------------------------------------------------------------------

@Composable
private fun TestStep(controller: ChallengesController, actions: ChallengeActions, s: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    // the name and the patch change nothing about the rules
    val spec = remember(s.copy(title = "", description = "", emblem = StudioState.PLAIN)) { s.build().spec }
    val medals = spec?.block?.let(ChallengesManager::medalsOf)
    val rim = when {
        medals?.gold != null -> "gold"
        medals?.silver != null -> "silver"
        else -> (spec?.block as? BlockSpec.Quest)?.fixedTier ?: "bronze"
    }
    PatchPreview(rim, s.emblem, s.title, spec?.let { challengeTexts().goals(it) }.orEmpty())
    if (s.kind == "segment" && s.line.size >= 2) SegmentMap(s.line, s.wormM, actions.preferNativeMap)
    spec?.let { DryRunBox(controller, s, it) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PatchFields(
            s.title, { v -> change { it.copy(title = v) } }, s.description, { v -> change { it.copy(description = v) } }, rim, s.emblem, { v -> change { it.copy(emblem = v) } },
        )
    }
    NextButtons(2, s.problem(), change)
}

@Composable
private fun DryRunBox(controller: ChallengesController, s: StudioState, spec: ChallengeSpecV2) {
    val scope = rememberCoroutineScope()
    val texts = challengeTexts()
    var result by remember(spec, s.sport) { mutableStateOf<DryRun?>(null) }
    var running by remember { mutableStateOf(false) }
    Text(daftString("ch.studio.dryRunTitle"), color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
    val said = if (running) daftString("ch.studio.dryRunRunning") else when (val r = result) {
        null -> null
        is DryRun.Quest -> {
            val medal = r.medal
            if (medal != null) daftString("ch.studio.dryRunQuestPass", mapOf("medal" to texts.tier(medal))) else daftString("ch.studio.dryRunQuestMiss", mapOf("done" to r.done, "of" to r.of))
        }
        is DryRun.Totals -> {
            val value = texts.value(spec, r.value ?: 0.0)
            val medal = r.medal
            when {
                r.totalChecked == 0 -> daftString("ch.studio.dryRunEmpty")
                medal != null -> daftString("ch.studio.dryRunTotalsPass", mapOf("medal" to texts.tier(medal), "value" to value, "n" to r.sessions))
                else -> daftString("ch.studio.dryRunTotalsMiss", mapOf("value" to value, "n" to r.sessions))
            }
        }
        is DryRun.PerRide -> {
            val best = r.hits.firstOrNull()
            when {
                r.totalChecked == 0 -> daftString("ch.studio.dryRunEmpty")
                best != null -> daftString(
                    "ch.studio.dryRunRidePass",
                    mapOf("medal" to texts.tier(best.medal), "day" to best.day, "value" to texts.value(spec, best.value), "passed" to r.hits.size, "total" to r.totalChecked),
                )
                else -> daftString("ch.studio.dryRunRideMiss", mapOf("total" to r.totalChecked))
            }
        }
    }
    said?.let { Note(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    SecondaryAction(daftString("ch.studio.dryRunBtn"), enabled = !running) {
        running = true
        scope.launch {
            try {
                runCatching { controller.dryRun(s.sport, spec, s.assets()) }.onSuccess { result = it }.onFailure { controller.ui.tell(it.message ?: it.toString()) }
            } finally {
                running = false
            }
        }
    }
}

// --- publish -------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PublishStep(controller: ChallengesController, actions: ChallengeActions, s: StudioState, change: ((StudioState) -> StudioState) -> Unit, circle: String?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var made by remember { mutableStateOf<Made?>(null) }
    var busy by remember { mutableStateOf(false) }
    made?.let { return MadeResult(controller, actions, it, onClose, askedKey = "ch.studio.askedPhone", studio = true) }
    var picked by remember { mutableStateOf(setOfNotNull(circle)) }
    var note by remember { mutableStateOf("") }
    val editing = s.editing != null
    val circles by produceState<List<Pair<String, String>>?>(null) { value = runCatching { controller.postableCircles() }.getOrDefault(emptyList()) }
    if (editing) {
        Note(daftString("ch.edit.note"))
    } else {
        Label("ch.studio.circlesTitle")
        circles?.let { list ->
            if (list.isEmpty()) Note(daftString("ch.studio.circlesNone"))
            list.forEach { (id, name) -> DaftSwitchRow(name, id in picked, { picked = if (it) picked + id else picked - id }) }
            if (list.isNotEmpty()) Field(note, { note = it.take(1000) }, daftString("ch.studio.circleNote"), singleLine = false)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietAction(daftString("ch.build.back"), enabled = !busy) { change { it.copy(step = 3) } }
        PrimaryAction(daftString(if (editing) "ch.edit.save" else "ch.build.publish"), enabled = !busy) {
            val built = s.build()
            val spec = built.spec ?: return@PrimaryAction
            busy = true
            scope.launch {
                val done = if (editing) controller.saveEdit(s.input(spec), built.asset) else controller.publishStudio(s.input(spec), built.asset, circles.orEmpty().map { it.first }.filter { it in picked }, note.trim())
                done.onSuccess { made = it }.onFailure { controller.ui.tell(it.message ?: it.toString()) }
                busy = false
            }
        }
    }
}
