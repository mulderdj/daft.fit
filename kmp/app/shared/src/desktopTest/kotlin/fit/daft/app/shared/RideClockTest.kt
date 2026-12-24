package fit.daft.app.shared

import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideIntent
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The whole app, no ticks by hand: a started ride counts by itself, stands still when paused, and is saved. */
class RideClockTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-ride-clock-").toFile()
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

    @Test
    fun aStartedRideCountsPausesAndIsSaved() = runBlocking {
        val rider = container.boot()
        val ride = rider.ride
        ride.dispatch(RideIntent.Start)
        until("three seconds on the clock") { ride.state.value.elapsedSec >= 3 }
        ride.dispatch(RideIntent.Pause)
        until("paused") { ride.state.value.watchStatus == TimerStatus.PAUSED }
        val at = ride.state.value.elapsedSec
        delay(1_500)
        assertEquals(at, ride.state.value.elapsedSec)
        ride.dispatch(RideIntent.Resume)
        until("counting again") { ride.state.value.elapsedSec > at }
        ride.dispatch(RideIntent.FinishAndSave("Clock"))
        until("saved") { rider.repo.ownSummaries().isNotEmpty() }
        assertTrue(rider.repo.ownSummaries().single().duration >= 3.0)
    }
}
