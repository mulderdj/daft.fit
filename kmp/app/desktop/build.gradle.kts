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
        // Startup: JDK 21 dynamic AppCDS. The archive is created on first exit and reused after.
        // Compose 1.10.3 has no CDS/AOT DSL; where the install dir is read-only the JVM just
        // skips the archive (logging muted so it never prints on exit).
        jvmArgs(
            "-XX:+AutoCreateSharedArchive",
            "-XX:SharedArchiveFile=\$APPDIR/daft-fit.jsa",
            "-Xlog:cds=off",
            "-Xlog:cds+dynamic=off",
        )
        nativeDistributions {
            // jpackage can't cross-build: each OS packages its own formats.
            // Linux: .deb/.rpm (wrap createDistributable externally for an AppImage).
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Msi, TargetFormat.Exe)
            packageName = "DAFT.fit"
            packageVersion = "0.2.3"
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

// The AppCDS archive path uses jpackage's $APPDIR, which only exists in packaged apps. A dev
// `run` would try to dump the archive to a missing directory and exit with 1, so drop it there.
tasks.withType<JavaExec>().configureEach {
    doFirst {
        jvmArgs = jvmArgs.orEmpty().filterNot { it.startsWith("-XX:SharedArchiveFile") || it == "-XX:+AutoCreateSharedArchive" }
    }
}
