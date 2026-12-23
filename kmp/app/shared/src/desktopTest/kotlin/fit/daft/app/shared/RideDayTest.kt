package fit.daft.app.shared

import fit.daft.feature.ride.RideIntent
import fit.daft.storage.db.DaftStore
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Today's planned workout on Ride, and the readiness note before a hard one. */
class RideDayTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-ride-day-").toFile()
        container = AppContainer(TestPlatformServices(dir))
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private suspend fun until(what: String, check: suspend () -> Boolean) = runCatching {
        withTimeout(10_000) { while (!check()) delay(20) }
    }.getOrElse { error("never: $what") }

    private val hard = SimpleWorkout(
        id = "hard",
        meta = SimpleWorkoutMeta(name = "Threshold"),
        intervals = listOf(SimpleWorkoutInterval(duration = 1200.0, steps = listOf(SimpleWorkoutStep(duration = 1200.0, power = 1.0)))),
    )

    private suspend fun boot(): RiderScope {
        val rider = container.boot()
        val today = rider.todayIso()
        rider.repo.savePlanEntry(PlanEntry(id = "today", day = today, workout = hard))
        rider.store.put(DaftStore.STORE_WELLNESS, buildJsonObject {
            put("id", JsonPrimitive("default:$today"))
            put("rider", JsonPrimitive("default"))
            put("day", JsonPrimitive(today))
            put("sleepSeconds", JsonPrimitive(4 * 3600))
        })
        rider.feed.refresh()
        until("planned workout selected") { rider.ride.state.value.workout?.id == "hard" }
        until("note") { rider.rideDay.note.value is RideDayNote.Hard }
        return rider
    }

    @Test
    fun easierVersionReplacesTheWorkoutAndUndoBringsItBack() = runBlocking {
        val rider = boot()
        rider.rideDay.rideEasier()
        until("easier selected") { rider.ride.state.value.workout?.id == "hard-easier" }
        assertEquals("Threshold (easier)", assertIs<RideDayNote.Changed>(rider.rideDay.note.value).name)
        until("plan holds it") { rider.repo.planEntries().single().workout?.id == "hard-easier" }
        rider.rideDay.undo()
        until("first one back") { rider.ride.state.value.workout?.id == "hard" && rider.repo.planEntries().single().workout?.id == "hard" }
        until("note back") { rider.rideDay.note.value is RideDayNote.Hard }
    }

    @Test
    fun handPickedWorkoutStaysAndNotNowHidesTheNoteForToday() = runBlocking {
        val rider = boot()
        rider.rideDay.notNow()
        rider.feed.refresh()
        delay(200)
        assertNull(rider.rideDay.note.value)
        rider.rideDay.pickedByHand()
        rider.ride.dispatch(RideIntent.SelectWorkout(null))
        until("free ride") { rider.ride.state.value.workout == null }
        rider.feed.refresh()
        delay(200)
        assertNull(rider.ride.state.value.workout)
    }
}
