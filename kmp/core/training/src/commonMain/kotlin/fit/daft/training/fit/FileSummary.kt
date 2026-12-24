package fit.daft.training.fit

import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.history.Merge
import fit.daft.training.history.Summary
import fit.daft.training.model.RideSummary
import kotlin.math.abs

/**
 * An activity's row with what its .fit says (`summaryWithFit` in `src/connectors/garmin-files.js`).
 *
 * Once its file is here, an activity's numbers are DAFT.fit's own, read with the rider's FTP of the
 * day it was ridden, never the one in the file or the service's; the service's own load, power and
 * zones are dropped. Power counts for cycling only: a watch's running power says nothing against
 * the rider's cycling FTP. A run gets the figures its Progress cards use.
 */
object FileSummary {
    /** How a row was read from its file; 1: with the rider's FTP of the day, the service's figures dropped. */
    const val FILE_VERSION: Int = 1
    private const val DAY_MS: Long = 86_400_000L

    /** The rider's FTP and weight on a day; null when not known. */
    data class Profile(val ftp: Double? = null, val weight: Double? = null)

    private fun pos(v: Double?): Double? = v?.takeIf { it.isFinite() && it > 0.0 }

    /** A row from outside or an imported file, as opposed to a ride recorded here (which keeps the FTP it was ridden with). */
    fun isFromFile(row: RideSummary): Boolean = !row.source.isNullOrEmpty() || row.id.startsWith("imp_")

    /** Whether a row whose file is here was read with older maths or another FTP than the rider's of that day. */
    fun isStale(row: RideSummary, profileOn: (String) -> Profile): Boolean {
        if (RunAnalysis.isRunSport(row.sport) && row.runVersion != RunAnalysis.RUN_VERSION) return true
        if (!isFromFile(row)) return false
        if (row.fileVersion != FILE_VERSION) return true
        if (Merge.isCycling(row) && row.avgPower != null) {
            val ftp = pos(profileOn(row.day).ftp)
            if (ftp != null && ftp != row.ftp) return true
        }
        return false
    }

    fun read(row: RideSummary, bytes: ByteArray, profileOn: (String) -> Profile = { Profile() }): RideSummary =
        read(row, FitRecords.readRide(bytes), profileOn)

    fun read(row: RideSummary, ride: FitRecords.DecodedRideRecords, profileOn: (String) -> Profile = { Profile() }): RideSummary {
        if (!isFromFile(row)) return withRun(row, ride)
        val cleared = row.copy(
            hasFit = true, fitStatus = null, fileVersion = FILE_VERSION, loadFrom = null,
            tss = null, intensity = null, np = null, avgPower = null, maxPower = null, vi = null, ef = null, kj = null,
            zoneSeconds = emptyList(), decoupling = null, durability = emptyMap(),
        )
        val read = FitRecords.fitToSamples(ride)
        if (read.samples.isEmpty()) return cleared
        val fileStart = read.start
        // a device clock gone wrong by more than a day: the service's start
        val start = if (fileStart == null || (row.start > 0L && abs(fileStart - row.start) > DAY_MS)) row.start else fileStart
        val profile = profileOn(row.day)
        val s = Summary.rideSummary(
            samples = read.samples,
            id = row.id,
            start = start,
            name = row.name,
            workoutId = row.workoutId,
            ftp = pos(profile.ftp) ?: pos(read.ftp) ?: pos(row.ftp) ?: 200.0,
            weight = pos(row.weight) ?: pos(profile.weight) ?: 75.0,
            distance = read.distance,
            sport = row.sport,
            subSport = row.subSport,
        )
        val base = cleared.copy(
            start = start,
            distance = s.distance ?: row.distance,
            avgHr = s.avgHr ?: row.avgHr,
            maxHr = s.maxHr ?: row.maxHr,
            avgCadence = s.avgCadence ?: row.avgCadence,
        )
        if (!Merge.isCycling(row)) return withRun(base.copy(ftp = null, best = emptyMap()), ride)
        return base.copy(
            version = s.version, duration = s.duration,
            tss = s.tss, intensity = s.intensity, np = s.np, avgPower = s.avgPower, maxPower = s.maxPower, vi = s.vi, ef = s.ef,
            kj = s.kj, zoneSeconds = s.zoneSeconds, best = s.best, decoupling = s.decoupling, durability = s.durability,
            ftp = s.ftp, weight = s.weight,
        )
    }

    /** A run's own figures from its file; also marked as read when there was nothing to read. */
    private fun withRun(row: RideSummary, ride: FitRecords.DecodedRideRecords): RideSummary {
        if (!RunAnalysis.isRunSport(row.sport)) return row
        val marked = row.copy(runVersion = RunAnalysis.RUN_VERSION)
        if (ride.samples.isEmpty()) return marked
        val run = RunAnalysis.analyseRun(ride.samples, ride.pauses)
        return marked.copy(
            gapSpeed = run.gapSpeed,
            ngp = run.ngp,
            avgSpeed = run.avgSpeed ?: row.avgSpeed,
            bestGap = run.bestGap,
            bestPace = run.bestPace,
            bestRunPower = run.bestRunPower,
            runPowerDevice = if (run.bestRunPower.isNotEmpty()) ride.device else null,
            bestEfforts = RunAnalysis.bestEfforts(ride.samples, ride.pauses),
            runDecoupling = run.decoupling,
            movingSeconds = run.movingSeconds,
            dynamics = run.dynamics,
        )
    }
}
