import java.nio.file.Files

import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jna.platform)

    implementation(project(":core:domain"))
    implementation(project(":core:fit"))
    implementation(project(":core:protocol"))
    implementation(project(":core:training"))
    implementation(project(":core:storage"))
    implementation(project(":core:hardware"))
    implementation(project(":core:sync"))
    implementation(project(":core:connectors"))
    implementation(project(":core:ai"))
    implementation(project(":ui:designsystem"))
    implementation(project(":ui:charts"))
    implementation(project(":ui:maps"))
    implementation(project(":app:shared"))
    implementation(project(":feature:ride"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:training"))
    implementation(project(":feature:analysis"))
    implementation(project(":feature:social"))
    implementation(project(":feature:settings"))
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "fit.daft.desktop.MainKt"
        nativeDistributions {
            // jpackage can't cross-build: each OS packages its own formats.
            // Linux: .deb/.rpm (wrap createDistributable externally for an AppImage).
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Msi, TargetFormat.Exe)
            packageName = "DAFT.fit"
            packageVersion = "0.3.0"
            description = "Local-first endurance training"
            vendor = "DAFT.fit"
            // Custom jlink runtime: only the JDK modules the app reaches (see suggestRuntimeModules).
            modules(
                "java.base",
                "java.desktop",
                "java.instrument",
                "java.logging",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.prefs",
                "java.security.jgss",
                "java.sql",
                "jdk.crypto.ec",
                "jdk.net",
                "jdk.security.auth",
                "jdk.unsupported",
                "jdk.zipfs",
            )
            linux {
                packageName = "daft-fit"
                debMaintainer = "DAFT.fit"
                menuGroup = "Sports"
                appCategory = "Sports"
                // daftfit:// links reach the app through the desktop entry's MimeType.
                fileAssociation("x-scheme-handler/daftfit", "daftfit", "DAFT.fit link")
                fileAssociation("application/vnd.ant.fit", "fit", "FIT activity")
                fileAssociation("application/gpx+xml", "gpx", "GPX track")
                fileAssociation("application/vnd.garmin.tcx+xml", "tcx", "TCX activity")
                fileAssociation("application/x-zwift-workout", "zwo", "Zwift workout")
            }
            windows {
                menuGroup = "DAFT.fit"
                upgradeUuid = "6f1d1c52-6d0b-4f7e-9a51-7d6a3c2b9e10"
                perUserInstall = true
                iconFile.set(layout.projectDirectory.file("packaging/windows/DAFT.fit.ico"))
                menu = true
                shortcut = true
                dirChooser = true
                // daftfit:// links: registered by the app itself when it starts (DesktopLinks).
                fileAssociation("application/vnd.ant.fit", "fit", "FIT activity")
                fileAssociation("application/gpx+xml", "gpx", "GPX track")
                fileAssociation("application/vnd.garmin.tcx+xml", "tcx", "TCX activity")
                fileAssociation("application/x-zwift-workout", "zwo", "Zwift workout")
            }
            macOS {
                bundleID = "fit.daft.app"
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleURLTypes</key>
                        <array><dict>
                            <key>CFBundleURLName</key><string>fit.daft.link</string>
                            <key>CFBundleURLSchemes</key><array><string>daftfit</string></array>
                        </dict></array>
                    """.trimIndent()
                }
            }
        }
    }
}


// jpackage's default .desktop entry has `Exec=<launcher>` with no field code, so the desktop never
// hands an opened daftfit:// link or file to the app. packaging/linux/DAFT.fit.desktop overrides
// jpackage's template (same tokens, plus %U; the name is jpackage's `<launcher name>.desktop`).
// Compose empties its own --resource-dir inside the task and jpackage keeps the last
// --resource-dir it is given, so the Deb/Rpm tasks run jpackage through a thin wrapper JDK that
// appends ours. Everything else in the wrapper links to the real JDK.
// Registered after evaluation so it runs after Compose's own javaHome setup.
afterEvaluate {
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    if (name.endsWith("Deb") || name.endsWith("Rpm")) {
        val linuxResources = layout.projectDirectory.dir("packaging/linux").asFile
        val wrapperHome = layout.buildDirectory.dir("compose/jpackage-wrapper-jdk").get().asFile
        inputs.dir(linuxResources)
        val realHome = File(javaHome.get())
        check(realHome != wrapperHome)
        javaHome.set(wrapperHome.absolutePath)
        doFirst {
            // Remove only the links themselves: never walk into them (they point into the real JDK).
            wrapperHome.resolve("bin").listFiles().orEmpty().forEach { Files.deleteIfExists(it.toPath()) }
            wrapperHome.listFiles().orEmpty().forEach { Files.deleteIfExists(it.toPath()) }
            val bin = wrapperHome.resolve("bin").apply { mkdirs() }
            realHome.listFiles().orEmpty().filter { it.name != "bin" }.forEach {
                Files.createSymbolicLink(wrapperHome.resolve(it.name).toPath(), it.toPath())
            }
            realHome.resolve("bin").listFiles().orEmpty().filter { it.name != "jpackage" }.forEach {
                Files.createSymbolicLink(bin.resolve(it.name).toPath(), it.toPath())
            }
            bin.resolve("jpackage").apply {
                writeText(
                    "#!/bin/sh\nexec \"${realHome.resolve("bin/jpackage").absolutePath}\" \"\$@\" " +
                        "--resource-dir \"${linuxResources.absolutePath}\"\n",
                )
                setExecutable(true)
            }
        }
    }
}
}

// Startup: the jlinked runtime gets a default CDS archive (lib/server/classes.jsa), which the JVM
// maps automatically, so JDK classes load from the archive in installed builds. jlink's own
// --generate-cds-archive needs bin/java, which Compose strips (--strip-native-commands), so the
// archive is dumped here with the matching launcher borrowed from the JDK for the duration. The old
// dynamic AppCDS flags (`-XX:SharedArchiveFile=$APPDIR/...`) are gone: /opt and Program Files are
// read-only and jpackage's config can't point at the user's data dir. App classes: JDK 25 AOT cache.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask>().configureEach {
    doLast {
        val image = destinationDir.get().asFile
        val windows = org.gradle.internal.os.OperatingSystem.current().isWindows
        val java = if (windows) "bin/java.exe" else "bin/java"
        val archive = if (windows) "bin/server/classes.jsa" else "lib/server/classes.jsa"
        val launcher = image.resolve(java)
        val borrowed = !launcher.exists()
        if (borrowed) {
            File(javaHome.get()).resolve(java).copyTo(launcher)
            launcher.setExecutable(true)
        }
        try {
            val dump = ProcessBuilder(launcher.absolutePath, "-Xshare:dump", "-Xlog:cds=warning")
                .redirectErrorStream(true)
                .start()
            val output = dump.inputStream.bufferedReader().readText()
            check(dump.waitFor() == 0 && image.resolve(archive).isFile) {
                "CDS archive dump failed:\n$output"
            }
        } finally {
            if (borrowed) launcher.delete()
        }
    }
}
