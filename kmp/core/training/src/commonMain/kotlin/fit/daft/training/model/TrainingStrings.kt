package fit.daft.training.model

/**
 * English string templates mirroring the subset of `src/i18n/locales/en.js`
 * referenced by pure `:core:training` and `analysis` logic.
 */
object TrainingStrings {
    private val EN: Map<String, String> = mapOf(
        // load-sources
        "load.tagPace" to "pace",
        "load.tagHr" to "HR",
        "load.tagRpe" to "RPE",
        "load.tagEstimate" to "est.",
        "load.pace" to "Load from pace against your threshold pace (rTSS)",
        "load.hr" to "Load from heart rate",
        "load.rpe" to "Load from how hard you said it was",
        "load.estimate" to "Estimated load: rate the workout in its day to improve it",
        "load.tagGarmin" to "Garmin",
        "load.tagIntervals" to "intervals.icu",
        "load.garmin" to "Load from Garmin\u2019s summary, until the activity\u2019s file is here",
        "load.intervals" to "Load from intervals.icu\u2019s summary, until the activity\u2019s file is here",
        // form / load
        "form.veryFresh" to "Very fresh",
        "form.fresh" to "Fresh",
        "form.neutral" to "Neutral",
        "form.building" to "Building",
        "form.overreaching" to "Overreaching",
        "form.rampRapid" to "Rapid ramp (+{r}/wk) \u2014 high overreaching risk",
        "form.rampFast" to "Fast ramp (+{r}/wk)",
        "form.ramp" to "Ramp {r}/wk",
        "form.residual" to "Projected form {tsb} carries residual fatigue \u2014 keep any pre-race spin very easy.",
        "form.fatigued" to "Projected form {tsb} is fatigued (< \u22125) \u2014 trim load in the {window} so fatigue clears before race day{lift}.",
        "form.windowA" to "final 10\u201314 days",
        "form.windowB" to "final 4\u20135 days",
        "form.lift" to " (a ~45% taper would lift form to about {tsb})",
        "form.flat" to "Projected form {tsb} is very high (> +25) and risks feeling flat \u2014 keep light aerobic rides and a short race-pace opener so form stays near +5 to +20.",
        "form.onTrack" to "On track for fresh legs on race day (sweet spot +5 to +20).",
        "form.balanced" to "Balanced form ({tsb}) for race day \u2014 rest or spin easy beforehand.",
        "form.close" to "Close to ideal race freshness \u2014 easing the final 3\u20135 days slightly lifts form into +5 to +15.",
        // readiness
        "rd.tired" to "Very fatigued from training: form {form}",
        "rd.form" to "Form {form}",
        "rd.noNight" to "No health data from last night: this is from your training load only.",
        "rd.hrvNights" to "HRV {hrv} ms, below your range ({span}) for the {nth} night",
        "rd.hrvBelow" to "HRV {hrv} ms, below your range ({span})",
        "rd.hrvAbove" to "HRV {hrv} ms, above your range ({span})",
        "rd.hrvIn" to "HRV {hrv} ms in your range ({span})",
        "rd.hrvBelowShort" to "HRV below your range",
        "rd.rhrUp" to "Resting heart rate {diff} bpm against your 30-day average",
        "rd.rhrUsual" to "Resting heart rate {bpm} bpm, as usual",
        "rd.shortHard" to "Short night after a hard day: slept {slept} after {tss} TSS",
        "rd.short" to "Short night: slept {slept}",
        "rd.slept" to "Slept {slept}",
        "rd.batteryLow" to "Body Battery {n} this morning",
        "rd.battery" to "Body Battery {n}",
        "rd.plannedToday" to "Planned today:",
        "rd.hard" to "hard",
        "rd.easierOffer" to "the Ride page offers an easier option before you start.",
        "rd.loadOnly" to "Judging by your training load only.",
        "rd.noGarmin" to "No health data from Garmin yet.",
        "rd.notShared" to "Health data isn\u2019t shared with you.",
        // season
        "season.type.road-race" to "Road race",
        "season.type.gran-fondo" to "Gran fondo",
        "season.type.tt" to "Time trial",
        "season.type.crit" to "Criterium",
        "season.type.sportive" to "Sportive",
        "season.type.gravel" to "Gravel",
        "season.type.mtb" to "MTB",
        "season.type.stage-race" to "Stage race",
        "season.type.group-ride" to "Group ride",
        "season.type.other" to "Event",
        // sports
        "sport.sub.cycling.road" to "Road ride",
        "sport.sub.cycling.gravel" to "Gravel ride",
        "sport.sub.cycling.mtb" to "Mountain bike ride",
        "sport.sub.cycling.cx" to "Cyclo-cross",
        "sport.sub.cycling.track" to "Track ride",
        "sport.sub.cycling.virtual" to "Virtual ride",
        "sport.sub.cycling.indoor" to "Indoor ride",
        "sport.sub.cycling.ebike" to "E-bike ride",
        "sport.sub.running.road" to "Road run",
        "sport.sub.running.trail" to "Trail run",
        "sport.sub.running.track" to "Track run",
        "sport.sub.running.treadmill" to "Treadmill run",
        "sport.sub.running.virtual" to "Virtual run",
        // rider-model
        "rm.noPower" to "No power data between 2 and 20 minutes in the last 90 days.",
        "rm.needShort" to "A hard effort of 2\u20135 minutes in the last 90 days.",
        "rm.needLong" to "A hard effort of 12\u201320 minutes in the last 90 days.",
        "rm.needMore" to "More efforts between 2 and 20 minutes (three durations at least).",
        "rm.noFit" to "The efforts don\u2019t fit the model yet (W\u2032 would be {wp} kJ): ride all-out efforts of about 3 and 12 minutes.",
        "rm.even" to "An even profile: around {cat} at every duration.",
        "rm.strongest" to "Strongest at {top} ({topCat}); {low} is relatively your limiter ({lowCat}).",
        "rm.cat.untrained" to "Untrained",
        "rm.cat.fair" to "Fair",
        "rm.cat.moderate" to "Moderate",
        "rm.cat.good" to "Good",
        "rm.cat.veryGood" to "Very good",
        "rm.cat.excellent" to "Excellent",
        "rm.cat.exceptional" to "Exceptional",
        "rm.cat.worldClass" to "World class",
        // run-progress
        "rp.csMiss.none" to "No hard runs between 3 and 20 minutes yet.",
        "rp.csMiss.short" to "A hard effort of 3 to 5 minutes.",
        "rp.csMiss.long" to "A hard effort of 10 to 20 minutes.",
        "rp.csMiss.more" to "Hard efforts at three durations between 3 and 20 minutes at least.",
        // import
        "imp.none" to "No .fit files chosen.",
        "imp.addedOne" to "Imported 1 ride.",
        "imp.addedMany" to "Imported {n} rides.",
        "imp.thereOne" to "1 was already there.",
        "imp.thereMany" to "{n} were already there.",
        "imp.noNewOne" to "No new rides: 1 was already there.",
        "imp.noNewMany" to "No new rides: {n} were already there.",
        "imp.unreadable" to "Could not read: {files}.",
        // weekly insights
        "wk.onPace" to "on your 4-week pace",
        "wk.vsPace" to "{diff} % vs your 4-week pace",
        "wk.soFar" to "So far: {dir} (usual by today: {h}, {tss} TSS).",
        "wk.onAvg" to ", right on your 4-week average",
        "wk.vsAvg" to " ({diff} % vs 4-week avg)",
        "wk.lastWeek" to "Last week: {h} \u00b7 {tss} TSS{note}.",
        "wk.steady" to "steady vs last week",
        "wk.ctlVs" to "{delta} vs last week",
        "wk.fitness" to "Fitness (CTL): {ctl} ({move}).",
        "wk.missedOne" to ", {n} missed",
        "wk.missedMany" to ", {n} missed",
        "wk.load4" to " \u00b7 4-wk load {pct} %",
        "wk.plan" to "Plan: {done} of {total} done this week{missed}{load}.",
        "wk.plannedLoad" to " \u00b7 {pct} % of planned load",
        "wk.plan4" to "Plan (4 weeks): {done} of {due} completed ({pct} %){load}.",
        "wk.standoutLast" to "Last week\u2019s standout",
        "wk.standout" to "Standout",
        "wk.allTime" to "{prefix}: new all-time {label} best at {w} W{where}.",
        "wk.best90" to "{prefix}: 90-day {label} best at {w} W{where}.",
        "wk.strong" to "{prefix}: {label} at {w} W ({pct} % of 90-day best){where}.",
        "wk.plain" to "{prefix}: {label} at {w} W{where}.",
    )

    private val PLACEHOLDER = Regex("""\{(\w+)\}(\.?)""")

    fun get(key: String, params: Map<String, Any?> = emptyMap()): String {
        val template = EN[key] ?: return key
        if (params.isEmpty()) return template
        return PLACEHOLDER.replace(template) { m ->
            val name = m.groupValues[1]
            val stop = m.groupValues[2]
            if (!params.containsKey(name)) return@replace m.value
            val value = params[name].toString()
            if (stop.isNotEmpty() && value.endsWith(".")) value else value + stop
        }
    }
}
