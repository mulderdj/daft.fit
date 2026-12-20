package fit.daft.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.room.Room
import fit.daft.protocol.crypto.CryptoSmokeBackend
import fit.daft.storage.smoke.SmokeDatabase
import fit.daft.storage.smoke.SmokeStorageCheck
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.FontSmokeCheck
import fit.daft.ui.designsystem.SmokeCheckItem
import fit.daft.ui.designsystem.SmokeCheckScreen
import kotlinx.coroutines.runBlocking
import java.awt.Font
import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.system.exitProcess

suspend fun runDesktopSmokeChecks(): List<SmokeCheckItem> {
    val results = mutableListOf<SmokeCheckItem>()

    val tempDir = Files.createTempDirectory("daft-kmp-smoke-")
    val dbFile = tempDir.resolve("smoke.db").toFile()
    try {
        val dbResult = SmokeStorageCheck.run(
            Room.databaseBuilder<SmokeDatabase>(name = dbFile.absolutePath),
        )
        results += SmokeCheckItem(dbResult.name, dbResult.passed, dbResult.detail)
    } finally {
        tempDir.toFile().deleteRecursively()
    }

    val secpResult = CryptoSmokeBackend.verifySecp256k1Schnorr()
    results += SmokeCheckItem(secpResult.name, secpResult.passed, secpResult.detail)

    val bcResult = CryptoSmokeBackend.verifyBouncyCastleLightweight()
    results += SmokeCheckItem(bcResult.name, bcResult.passed, bcResult.detail)

    results += FontSmokeCheck.run()

    val awtFontResult = runCatching {
        val fonts = FontSmokeCheck.readAllFonts()
        for ((_, bytes) in fonts) {
            Font.createFont(Font.TRUETYPE_FONT, ByteArrayInputStream(bytes))
        }
        SmokeCheckItem(
            name = "AWT/Skia TTF Parse Check",
            passed = true,
            detail = "${fonts.size} fonts parsed by java.awt.Font",
        )
    }.getOrElse { err ->
        SmokeCheckItem(
            name = "AWT/Skia TTF Parse Check",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }
    results += awtFontResult

    return results
}

fun main(args: Array<String>) {
    if ("--smoke" in args) {
        val results = runBlocking { runDesktopSmokeChecks() }
        results.forEach { item ->
            val tag = if (item.passed) "PASS" else "FAIL"
            println("[$tag] ${item.name} — ${item.detail}")
        }
        val allPassed = results.all { it.passed }
        println("Desktop smoke summary: ${results.count { it.passed }}/${results.size} passed")
        exitProcess(if (allPassed) 0 else 1)
    }

    application {
        var results by remember { mutableStateOf<List<SmokeCheckItem>>(emptyList()) }
        LaunchedEffect(Unit) {
            results = runDesktopSmokeChecks()
        }
        Window(
            onCloseRequest = ::exitApplication,
            title = "DAFT.fit KMP (Slice 0 Smoke)",
            state = rememberWindowState(width = 720.dp, height = 640.dp),
        ) {
            DaftTheme(darkTheme = true) {
                SmokeCheckScreen(platformLabel = "Desktop JVM", items = results)
            }
        }
    }
}
