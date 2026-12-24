package fit.daft.app

import android.content.Context
import androidx.room.Room
import fit.daft.protocol.crypto.CryptoSmokeBackend
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.StorageSmokeCheck
import fit.daft.ui.designsystem.FontSmokeCheck
import fit.daft.ui.designsystem.SmokeCheckItem

/** Slice 0 platform checks, kept for the host unit test and release diagnostics. */
suspend fun runAndroidSmokeChecks(
    context: Context,
    driver: androidx.sqlite.SQLiteDriver = androidx.sqlite.driver.bundled.BundledSQLiteDriver(),
    driverLabel: String = "BundledSQLiteDriver",
): List<SmokeCheckItem> {
    val results = mutableListOf<SmokeCheckItem>()
    val dbFile = context.getDatabasePath("daft_smoke.db")
    dbFile.parentFile?.mkdirs()

    val dbResult = StorageSmokeCheck.run(
        builder = Room.databaseBuilder<DaftDatabase>(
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
