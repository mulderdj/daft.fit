package fit.daft.sync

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
        SyncRoomSuites.liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd()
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
