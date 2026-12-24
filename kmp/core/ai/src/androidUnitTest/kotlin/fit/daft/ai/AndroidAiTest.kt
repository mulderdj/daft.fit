package fit.daft.ai

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.DaftDatabase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidAiTest {

    private fun openTempDb(): DaftDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = ctx.getDatabasePath("ai_${UUID.randomUUID()}.db")
        dbFile.parentFile?.mkdirs()
        return Room.databaseBuilder<DaftDatabase>(ctx, dbFile.absolutePath)
            .setDriver(AndroidSQLiteDriver())
            .build()
    }

    @Test
    fun contractAllowlistAndSecrets() = CoachCoreSuites.runContractAllowlistAndSecrets()

    @Test
    fun readWriteAndNotesSuites() = CoachCoreSuites.runReadWriteAndNotesSuites(::openTempDb)
}
