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

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "fit.daft.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.AppImage, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "DAFT.fit"
            packageVersion = "0.2.3"
        }
    }
}
