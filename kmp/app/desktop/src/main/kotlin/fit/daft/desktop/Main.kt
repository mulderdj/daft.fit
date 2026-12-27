package fit.daft.desktop

import fit.daft.ui.designsystem.i18n.DaftStrings
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.room.Room
import fit.daft.app.shared.AppContainer
import fit.daft.app.shared.DaftApp
import fit.daft.app.shared.DaftTabs
import fit.daft.protocol.crypto.CryptoSmokeBackend
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.StorageSmokeCheck
import fit.daft.ui.designsystem.FontSmokeCheck
import fit.daft.ui.designsystem.SmokeCheckItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Image
import java.awt.Font
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import javax.swing.UIManager
import kotlin.system.exitProcess

suspend fun runDesktopSmokeChecks(): List<SmokeCheckItem> {
    val results = mutableListOf<SmokeCheckItem>()

    val tempDir = Files.createTempDirectory("daft-kmp-smoke-")
    val dbFile = tempDir.resolve("smoke.db").toFile()
    try {
        val dbResult = StorageSmokeCheck.run(
            Room.databaseBuilder<DaftDatabase>(name = dbFile.absolutePath),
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

    results += runAppContainerSmoke()
    return results
}

/**
 * Boots the full AppContainer in a throwaway data directory: Room, vault, sealer probe, every
 * feature controller, a rider switch and a background run. Never touches the rider's real data.
 */
suspend fun runAppContainerSmoke(): SmokeCheckItem {
    val dir = Files.createTempDirectory("daft-kmp-app-smoke-").toFile()
    val services = DesktopPlatformServices(dataDir = dir)
    val container = AppContainer(services)
    return try {
        withContext(Dispatchers.Default) { withTimeout(60_000) {
            val first = container.boot()
            val sealers = services.sealers().map { it.kind }
            first.feed.refresh()
            val second = container.switchRider("smoke-2")
            val back = container.switchRider(first.riderId)
            val bg = container.runBackgroundJobs("timer")
            val ok = second.riderId == "smoke-2" && back.riderId == "default" && File(dir, "db/store.db").exists()
            SmokeCheckItem(
                name = "AppContainer Boot",
                passed = ok,
                detail = "riders default→smoke-2→default, sealers=${sealers.ifEmpty { listOf("none (headless)") }}, " +
                    "identity=${if (back.identity.publicKey() != null) "sealed" else "absent (no sealer)"}, bg=${bg.skipped ?: "ran"}",
            )
        } }
    } catch (t: Throwable) {
        SmokeCheckItem("AppContainer Boot", false, "${t::class.simpleName}: ${t.message}")
    } finally {
        container.close()
        dir.deleteRecursively()
    }
}



/** Links only open a preview; files are imported into the current rider. */
private suspend fun open(container: AppContainer, launch: DesktopLaunch) {
    for (link in launch.deepLinks) container.handleDeepLink(link)
    for (file in launch.files) container.openFile(file.name, withContext(Dispatchers.IO) { file.readBytes() })
}

fun main(args: Array<String>) {
    val launch = DesktopCli.parse(args)
    if (launch.smoke) {
        val results = runBlocking { runDesktopSmokeChecks() }
        results.forEach { item ->
            val tag = if (item.passed) "PASS" else "FAIL"
            println("[$tag] ${item.name} — ${item.detail}")
        }
        val allPassed = results.all { it.passed }
        println("Desktop smoke summary: ${results.count { it.passed }}/${results.size} passed")
        exitProcess(if (allPassed) 0 else 1)
    }

    val instance = SingleInstance(DesktopPlatformServices.defaultDataDir())
    // Already open: that window shows what this launch was asked to open.
    if (!instance.claim()) {
        instance.handOver(launch)
        return
    }
    DesktopLinks.register()
    // Swing's own look in the folder picker is not Windows'.
    if (System.getProperty("os.name").orEmpty().startsWith("Windows")) runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }

    val services = DesktopPlatformServices()
    val container = AppContainer(services)
    services.notificationOpened = container::openTarget
    services.text = { DaftStrings.t(it, locale = container.localeController.locale) }
    val timer = DesktopBackgroundTimer(container)
    val aiBridge = DesktopAiBridge.create(container, services)

    val appIcon = DesktopLinks::class.java.getResourceAsStream("/daft-icon.png")!!.use { BitmapPainter(Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap()) }

    application {
        LaunchedEffect(Unit) {
            container.boot()
            open(container, launch)
            timer.start(container.appScope)
            runCatching { aiBridge.start() }
        }
        Window(
            onCloseRequest = {
                timer.stop()
                runCatching { aiBridge.stop() }
                services.notifications.close()
                container.close()
                exitApplication()
            },
            title = "DAFT.fit",
            state = services.windowState,
            icon = appIcon,
        ) {
            LaunchedEffect(Unit) {
                instance.launches().collect { later ->
                    services.windowState.isMinimized = false
                    // Windows only lets a window that is briefly "always on top" pass the active one.
                    window.isAlwaysOnTop = true
                    window.toFront()
                    window.isAlwaysOnTop = false
                    window.requestFocus()
                    open(container, later)
                }
            }
            DaftApp(container = container, initialTab = if (launch.deepLinks.isEmpty()) DaftTabs.FEED else DaftTabs.YOU)
        }
    }
}
