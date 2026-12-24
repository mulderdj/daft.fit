package fit.daft.sync

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class DesktopSyncRoomTest {
    @Test
    fun shareOutboxEnqueuesBacksOffRestsAndClearsOnSuccess() = runTest {
        SyncRoomSuites.shareOutboxEnqueuesBacksOffRestsAndClearsOnSuccess()
    }

    @Test
    fun sharePostsAndCirclesRedactBeforePublish() = runTest {
        SyncRoomSuites.sharePostsAndCirclesRedactBeforePublish()
    }

    @Test
    fun liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd() = runTest {
        // the relay client reads on its own threads: real time, or its answer always comes "too late"
        withContext(Dispatchers.Default) { SyncRoomSuites.liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd() }
    }

    @Test
    fun replicaConflictDetectionAndForgetLeaveRiderDbIntact() = runTest {
        SyncRoomSuites.replicaConflictDetectionAndForgetLeaveRiderDbIntact()
    }

    @Test
    fun scheduledBackupCoordinatorWritesDecryptableDaftbackup() = runTest {
        SyncRoomSuites.scheduledBackupCoordinatorWritesDecryptableDaftbackup()
    }
}
