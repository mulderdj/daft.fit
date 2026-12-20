package fit.daft.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.room.Room
import fit.daft.protocol.crypto.CryptoSmokeBackend
import fit.daft.storage.smoke.SmokeDatabase
import fit.daft.storage.smoke.SmokeStorageCheck
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.FontSmokeCheck
import fit.daft.ui.designsystem.SmokeCheckItem
import fit.daft.ui.designsystem.SmokeCheckScreen

suspend fun runAndroidSmokeChecks(
    context: Context,
    driver: androidx.sqlite.SQLiteDriver = androidx.sqlite.driver.bundled.BundledSQLiteDriver(),
    driverLabel: String = "BundledSQLiteDriver",
): List<SmokeCheckItem> {
    val results = mutableListOf<SmokeCheckItem>()
    val dbFile = context.getDatabasePath("daft_smoke.db")
    dbFile.parentFile?.mkdirs()

    val dbResult = SmokeStorageCheck.run(
        builder = Room.databaseBuilder<SmokeDatabase>(
            context = context.applicationContext,
            name = dbFile.absolutePath,
        ),
        driver = driver,
        driverLabel = driverLabel,
    )
    results += SmokeCheckItem(dbResult.name, dbResult.passed, dbResult.detail)

    val secpResult = CryptoSmokeBackend.verifySecp256k1Schnorr()
    results += SmokeCheckItem(secpResult.name, secpResult.passed, secpResult.detail)

    val bcResult = CryptoSmokeBackend.verifyBouncyCastleLightweight()
    results += SmokeCheckItem(bcResult.name, bcResult.passed, bcResult.detail)

    results += FontSmokeCheck.run()
    return results
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var results by remember { mutableStateOf<List<SmokeCheckItem>>(emptyList()) }
            LaunchedEffect(Unit) {
                results = runAndroidSmokeChecks(this@MainActivity)
            }
            DaftTheme(darkTheme = true) {
                SmokeCheckScreen(platformLabel = "Android", items = results)
            }
        }
    }
}
