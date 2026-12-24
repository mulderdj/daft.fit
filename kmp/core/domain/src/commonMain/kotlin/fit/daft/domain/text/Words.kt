package fit.daft.domain.text

/** A text of the locale files by its key, with its `{name}` parts filled in. */
typealias Words = (key: String, params: Map<String, Any?>) -> String

/** The English texts the domain itself uses, for where no language is chosen (tests, the AI coach). */
val EnglishWords: Words = { key, params ->
    params.entries.fold(ENGLISH[key] ?: key) { text, (name, value) -> text.replace("{$name}", value.toString()) }
}

private val ENGLISH = mapOf(
    "cue.above" to "Above target by {w} W — ease off",
    "cue.below" to "Below target by {w} W — push a little",
    "cue.on" to "On target — hold it steady",
    "cue.wNegative" to "W′ went below zero: {what} or W′ is probably set too low",
    "cue.wEmpty" to "At this power W′ is empty in {time}",
    "cue.wRecover" to "W′ at {pct}% — recover before the next effort",
    "cue.cadence" to "Cadence {n} rpm under load — spin a bit faster",
    "cue.drift" to "HR drift {pct}% — drink and cool down",
    "test.allOut" to "All out for {d}!",
    "test.emptyTank" to "10 s left: empty the tank",
    "test.easy" to "{d} easy",
    "test.warmup" to "Warm up: {d} easy",
    "test.warmupEnds" to "Warm-up ends in 10 s",
    "test.primer" to "Primer {n} of 3: 1 min at threshold",
    "test.opener" to "Opener {n} of 2: 10 s sprint",
    "test.next" to "Next: {what}",
    "test.steady3" to "3 min steady",
    "test.allOut3" to "3 min all out",
    "test.opener2" to "opener 2",
    "test.recover30" to "30 min easy: recover fully",
    "test.allOut12" to "12 min all out",
    "test.cooldown" to "Cool down: {d} easy",
    "test.rampStep" to "Step {n}: {pct} % FTP — keep going",
    "test.rampStarts" to "The ramp starts in 10 s",
    "test.hard5" to "5 min hard",
    "test.allOut20" to "20 min all out",
    "test.allOut8" to "8 min all out",
    "test.effort" to "Effort {n} of 2: 8 min all out",
    "test.effort2" to "effort 2",
    "test.tenLeft" to "10 s left",
    "test.tenLeftAll" to "10 s left: everything",
    "test.sprint" to "Sprint {n} of 3: go!",
    "test.sprintNext" to "sprint {n}",
    "ride.speedEasy" to "Easy",
    "testr.p3" to "the 3 min effort",
    "testr.p12" to "the 12 min effort",
    "testr.p20" to "the 20 min effort",
    "testr.p8a" to "the first 8 min effort",
    "testr.p8b" to "the second 8 min effort",
    "testr.sprint" to "the first sprint",
    "testr.stoppedBefore" to "The test was stopped before {effort}.",
    "testr.stoppedDuring" to "The test was stopped during {effort}.",
    "testr.noPower" to "Not enough power data in the effort.",
    "testr.notAllOut" to "The 12 min was as hard as the 3 min: the 3 min wasn’t all-out. Next time start the 3 min hard and hold on.",
    "testr.uneven" to "The 12 min was much lower than the 3 min: the 12 min wasn’t paced evenly. Next time start the 12 min steadier.",
    "testr.wLow" to "W′ came out at {w}: the 3 min wasn’t hard enough, or the 12 min started too hard. Next time go harder in the 3 min and start the 12 min a little easier.",
    "testr.wHigh" to "W′ came out at {w}: the 12 min was paced too easily. Next time ride the 12 min closer to your limit.",
    "testr.beforeRamp" to "The test was stopped before the ramp.",
    "testr.rampShort" to "The ramp lasted less than a minute: not enough for a result.",
    "testr.beforeStart" to "The test was stopped before it began.",
    "testr.notTest" to "Not a test.",
)
